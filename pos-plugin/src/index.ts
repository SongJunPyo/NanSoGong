import { posPluginSdk } from "@tossplace/pos-plugin-sdk";
import { cartLines, signature, toOrderDto } from "./order";
import * as server from "./server";
import type { Coupon } from "./server";

// 난소공 쿠폰 플러그인 (#393). 사장님이 앱에서 승인한 쿠폰을 토스 POS 에서 적용한다.
//  1) 시작할 때 · 장바구니가 바뀔 때 서버에 쓸 수 있는 쿠폰을 묻는다 (이때 서버는 쿠폰을 "POS 반영 완료"로 바꾼다)
//  2) 쓸 수 있는 쿠폰이 있으면 알림에 [쿠폰 적용] 버튼. 직원이 누를 때만 적용한다 (자동 적용 없음, 금액 · % 입력 없음)
//  3) 적용: 서버가 할인을 확정 → 장바구니 + 쿠폰 할인으로 새 주문(order.add) → 장바구니 비우기 → 서버에 사용 기록
//     직원은 주문 목록에서 그 주문을 결제한다 (장바구니 줄에 할인을 붙이는 방식은 결제 오류가 나서 쓰지 않는다, 2026-12-03 POS 시험)

const won = (n: number) => `${n.toLocaleString("ko-KR")}원`;
const errMsg = (e: unknown) => (e instanceof Error ? e.message : String(e));

let applying = false;
let lastSignature = "";
let latest: Coupon[] = [];

/** 주문은 만들었는데 사용 기록을 못 보낸 것: 다음에 서버를 부를 때 다시 보낸다 (같은 주문은 서버가 한 번만 남긴다) */
const unsentUses: { couponId: number; orderId: string; discountAmount: number; orderAmount: number }[] = [];

async function flushUses() {
  while (unsentUses.length > 0) {
    const u = unsentUses[0];
    try {
      await server.use(u.couponId, u.orderId, u.discountAmount, u.orderAmount);
    } catch (e) {
      // 쿠폰이 사라졌거나(404) 요청이 잘못된 것(400)은 다시 보내도 같다 → 버린다. 그 밖(연결 · 5xx)은 다음에 다시
      if (e instanceof server.ServerError && e.status >= 400 && e.status < 500) {
        console.warn("[nansogong] 사용 기록 버림", u.orderId, e.code);
      } else {
        return;
      }
    }
    unsentUses.shift();
  }
}

/** 지금 장바구니에 쓸 수 있는 쿠폰을 받아 알림을 띄운다 */
async function refresh() {
  const draft = await posPluginSdk.draftOrder.get();
  await flushUses();
  latest = await server.applicable(cartLines(draft));
  const best = latest[0];
  if (!best || draft.lineItems.length === 0) return;
  posPluginSdk.toast.success({
    message: `${best.name} · ${won(best.discountAmount)} 할인${latest.length > 1 ? ` (쿠폰 ${latest.length}개)` : ""}`,
    button: { text: "쿠폰 적용", onClick: () => void applyCoupon(best.couponId) },
  });
}

async function applyCoupon(couponId: number) {
  if (applying) {
    posPluginSdk.toast.warn({ message: "쿠폰 적용 중이에요" });
    return;
  }
  applying = true;
  try {
    const draft = await posPluginSdk.draftOrder.get();
    if (draft.lineItems.length === 0) {
      posPluginSdk.toast.warn({ message: "장바구니가 비어 있어요" });
      return;
    }
    const coupon = await server.apply(couponId, cartLines(draft));   // 지금 장바구니로 다시 계산 (그사이 시간대가 지났으면 거절)

    const order = await posPluginSdk.order.add(toOrderDto(draft, coupon.discountAmount, coupon.discountTitle));

    // 주문이 만들어졌으면 장바구니를 비운다 (안 비우면 같은 메뉴가 두 번 결제될 수 있다)
    try {
      await posPluginSdk.draftOrder.clear();
    } catch {
      posPluginSdk.toast.warn({ message: "할인 주문은 만들었어요. 장바구니는 직접 비워 주세요" });
    }

    const total = draft.price.orderPriceValue;
    const charge = order.chargePrice?.chargePriceValue;
    const orderAmount = typeof charge === "number" ? charge : Math.max(total - coupon.discountAmount, 0);
    unsentUses.push({ couponId, orderId: String(order.id), discountAmount: coupon.discountAmount, orderAmount });
    await flushUses().catch(() => undefined);

    posPluginSdk.toast.success({ message: `쿠폰 ${won(coupon.discountAmount)} 할인 주문을 만들었어요 (${won(total)} → ${won(orderAmount)}). 주문 목록에서 결제해 주세요` });
  } catch (e) {
    posPluginSdk.toast.error({ message: `쿠폰 적용 실패: ${errMsg(e)}` });
  } finally {
    applying = false;
  }
}

/** 플러그인 "사용하기" 화면: 지금 쓸 수 있는 쿠폰 중 하나를 골라 적용 */
function registerUsage() {
  posPluginSdk.usage.on((modal) => {
    void (async () => {
      try {
        await refresh();
      } catch (e) {
        posPluginSdk.toast.error({ message: `쿠폰을 불러오지 못했어요: ${errMsg(e)}` });
        return;
      }
      if (latest.length === 0) {
        posPluginSdk.toast.warn({ message: "지금 장바구니에 쓸 수 있는 쿠폰이 없어요" });
        return;
      }
      const result = await modal.open<{ coupon?: string }>({
        title: "난소공 쿠폰",
        step: "1/1",
        description: "적용할 쿠폰을 골라 주세요. 할인 주문을 새로 만들고 장바구니를 비워요",
        cta: { cancel: { text: "닫기", type: "dark" }, submit: { text: "쿠폰 적용", type: "primary" } },
        elements: [
          {
            category: "input",
            type: "radio",
            id: "coupon",
            label: "쿠폰",
            required: true,
            default: String(latest[0].couponId),
            values: latest.map((c) => ({ id: String(c.couponId), title: `${c.name} · ${won(c.discountAmount)}`, description: c.itemTitle ?? undefined })),
          },
        ],
      } as Parameters<typeof modal.open<{ coupon?: string }>>[0]);
      if (result.event === "SUBMITTED") {
        const id = Number((result.form as { coupon?: unknown }).coupon);
        if (Number.isFinite(id)) await applyCoupon(id);
      }
    })().catch((e) => posPluginSdk.toast.error({ message: errMsg(e) }));
  });
}

function main() {
  // 시작할 때 한 번: 쿠폰을 받아 간다 (사장님 앱에서 "POS 반영 완료"가 된다)
  server.applicable([]).catch((e) => console.warn("[nansogong] 쿠폰 받아 가기 실패", errMsg(e)));

  posPluginSdk.draftOrder.on("update", (d) => {
    const sig = signature(d);
    if (sig === lastSignature) return;
    lastSignature = sig;
    if (!sig) return;
    refresh().catch((e) => console.warn("[nansogong] 쿠폰 확인 실패", errMsg(e)));
  });

  registerUsage();
}

main();
