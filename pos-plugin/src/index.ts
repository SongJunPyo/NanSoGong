import { posPluginSdk } from "@tossplace/pos-plugin-sdk";
import { PLUGIN_KEY_SETTING } from "./config";
import { cartLines, hasDiscounts, sameCart, signature, toOrderDto } from "./order";
import * as server from "./server";
import type { Coupon } from "./server";

// 난소공 쿠폰 플러그인 (#393). 사장님이 앱에서 승인한 쿠폰을 토스 POS 에서 적용한다.
//  0) 플러그인 설정 탭에 사장님이 난소공 앱에서 발급한 매장 키를 넣는다 (키가 없으면 서버를 부르지 않는다)
//  1) 시작할 때 · 장바구니가 바뀔 때 서버에 쓸 수 있는 쿠폰을 묻는다 (이때 서버는 쿠폰을 "POS 반영 완료"로 바꾼다)
//  2) 쓸 수 있는 쿠폰이 있으면 알림에 [쿠폰 적용] 버튼. 직원이 누를 때만 적용한다 (자동 적용 없음, 금액 · % 입력 없음)
//  3) 적용: 서버가 할인을 확정하고 한도 1회분을 잡음 → 장바구니 + 쿠폰 할인으로 새 주문(order.add) → 장바구니 비우기 → 서버에 사용 기록
//     주문을 못 만들면 잡은 한도를 푼다. 직원은 주문 목록에서 그 주문을 결제한다
//     (장바구니 줄에 할인을 붙이는 방식은 결제 오류가 나서 쓰지 않는다, 2026-12-03 POS 시험)

const won = (n: number) => `${n.toLocaleString("ko-KR")}원`;
const errMsg = (e: unknown) => (e instanceof Error ? e.message : String(e));

let applying = false;
let lastSignature = "";
let latest: Coupon[] = [];

// ---- 보내지 못한 사용 기록 ----
// 주문은 만들었는데 사용 기록을 못 보낸 것. POS 저장소에 두어 플러그인을 다시 켜도 남고, 다음에 서버를 부를 때 다시 보낸다.
// 같은 주문은 서버가 한 번만 남긴다. 서버가 확인한 뒤에만 지운다

type UnsentUse = { couponId: number; holdId: number; orderId: string; orderAmount: number };
const UNSENT_KEY = "nsg.unsentUses";
let unsent: UnsentUse[] | null = null;

async function loadUnsent(): Promise<UnsentUse[]> {
  if (unsent === null) {
    try {
      const raw = await posPluginSdk.storage.get(UNSENT_KEY);
      const parsed: unknown = raw ? JSON.parse(raw) : [];
      unsent = Array.isArray(parsed) ? (parsed as UnsentUse[]) : [];
    } catch {
      unsent = [];
    }
  }
  return unsent;
}

async function saveUnsent() {
  await posPluginSdk.storage.set(UNSENT_KEY, JSON.stringify(unsent ?? []));
}

async function queueUse(u: UnsentUse) {
  (await loadUnsent()).push(u);
  await saveUnsent();
}

/** 다시 보내도 같은 결과라 버리는 거절: 요청 모양이 틀림 · 쿠폰이나 적용 기록이 없음 · 이미 푼 · 다른 주문에 쓴 적용. 키 오류(401 · 403) · 5xx · 연결 오류는 계속 다시 보낸다 */
function permanent(e: unknown): boolean {
  if (!(e instanceof server.ServerError)) return false;
  if (e.status === 400) return true;
  return ["COUPON_NOT_FOUND", "HOLD_NOT_FOUND", "HOLD_RELEASED", "HOLD_ALREADY_USED", "COUPON_EVENT_CONFLICT"].includes(e.code ?? "");
}

async function drainUses() {
  const queue = await loadUnsent();
  while (queue.length > 0) {
    const u = queue[0];
    try {
      await server.use(u.couponId, u.holdId, u.orderId, u.orderAmount);
    } catch (e) {
      if (!permanent(e)) return;           // 다음에 다시
      console.warn("[nansogong] 사용 기록 버림", u.orderId, (e as server.ServerError).code);
    }
    queue.shift();
    await saveUnsent();
  }
}

let flushChain: Promise<void> = Promise.resolve();

/** 보내지 못한 사용 기록을 보낸다. 한 번에 하나만 돈다 (겹쳐 돌면 보내는 중인 기록을 잘못 지울 수 있다) */
function flushUses(): Promise<void> {
  const next = flushChain.then(drainUses);
  flushChain = next.catch(() => undefined);
  return next;
}

// ---- 쿠폰 조회 · 적용 ----

/** 지금 장바구니에 쓸 수 있는 쿠폰을 받아 알림을 띄운다 */
async function refresh() {
  const draft = await posPluginSdk.draftOrder.get();
  await flushUses().catch(() => undefined);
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
    if (hasDiscounts(draft)) {
      posPluginSdk.toast.warn({ message: "장바구니에 다른 할인이 있어 난소공 쿠폰을 같이 쓸 수 없어요" });
      return;
    }
    const coupon = await server.apply(couponId, cartLines(draft));   // 지금 장바구니로 다시 계산하고 한도 1회분을 잡는다
    const holdId = coupon.holdId as number;

    let order: Awaited<ReturnType<typeof posPluginSdk.order.add>>;
    try {
      order = await posPluginSdk.order.add(toOrderDto(draft, coupon.discountAmount, coupon.discountTitle));
    } catch (e) {
      await server.release(holdId).catch(() => undefined);           // 못 풀어도 5분 뒤 풀린다
      throw e;
    }

    const total = draft.price.orderPriceValue;
    const charge = order.chargePrice?.chargePriceValue;
    const orderAmount = typeof charge === "number" ? charge : Math.max(total - coupon.discountAmount, 0);
    await queueUse({ couponId, holdId, orderId: String(order.id), orderAmount });   // 먼저 저장하고 보낸다 (그사이 꺼져도 남는다)
    void flushUses().catch(() => undefined);

    // 주문이 만들어졌으면 장바구니를 비운다 (안 비우면 같은 메뉴가 두 번 결제될 수 있다).
    // 주문을 만드는 사이 직원이 장바구니를 바꿨으면 주문에 없는 메뉴까지 지우게 되므로 비우지 않고 알린다
    try {
      const now = await posPluginSdk.draftOrder.get();
      if (sameCart(draft, now)) {
        await posPluginSdk.draftOrder.clear();
      } else {
        posPluginSdk.toast.warn({ message: "할인 주문은 만들었어요. 그사이 장바구니가 바뀌어 비우지 않았어요. 주문에 넣은 메뉴는 직접 지워 주세요" });
      }
    } catch {
      posPluginSdk.toast.warn({ message: "할인 주문은 만들었어요. 장바구니는 직접 비워 주세요" });
    }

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

/** 시작할 때 · 키를 바꿨을 때: 보내지 못한 사용 기록을 보내고 쿠폰을 받아 간다 (사장님 앱에서 "POS 반영 완료"가 된다) */
function pickUp() {
  flushUses().catch(() => undefined);
  server.applicable([]).catch((e) => console.warn("[nansogong] 쿠폰 받아 가기 실패", errMsg(e)));
}

function registerSetting() {
  posPluginSdk.setting
    .setInputs([
      { id: PLUGIN_KEY_SETTING, type: "password", label: "난소공 플러그인 키 (난소공 앱 > 설정 > 연동 관리에서 발급)", required: true, default: "", placeholder: "nsg_..." },
    ])
    .catch((e) => console.warn("[nansogong] 설정 칸을 만들지 못함", errMsg(e)));
  posPluginSdk.setting.on("change", pickUp);
}

function main() {
  registerSetting();
  pickUp();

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
