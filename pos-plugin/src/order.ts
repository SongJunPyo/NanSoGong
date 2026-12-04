import { posPluginSdk } from "@tossplace/pos-plugin-sdk";
import type { CartLine } from "./server";

// 장바구니(draftOrder) → 서버로 보낼 줄 · 토스 주문(order.add) 값.
// 2026-12-03 테스트 가맹점 POS 시험(C안)으로 확인한 모양: 장바구니 내용 + 주문 할인 하나로 새 주문을 만들면 직원이 주문 목록에서 결제할 수 있다

export type Draft = Awaited<ReturnType<typeof posPluginSdk.draftOrder.get>>;
type DraftLine = Draft["lineItems"][number];
type OrderDto = Parameters<typeof posPluginSdk.order.add>[0];

/** 옵션 가격 합 (메뉴 1개) */
function optionSum(l: DraftLine): number {
  return (l.optionChoices ?? []).reduce((s, c) => {
    const v = (c as unknown as { priceValue?: number }).priceValue;
    return s + (typeof v === "number" ? v * (c.quantity ?? 1) : 0);
  }, 0);
}

/** 서버로 보낼 줄. unitPrice 는 옵션을 뺀 메뉴 1개 가격 (쿠폰은 옵션에 할인하지 않는다) */
export function cartLines(d: Draft): CartLine[] {
  return d.lineItems.map((l) => ({ itemId: String(l.item.id), title: l.item.title, quantity: l.quantity, unitPrice: l.itemPrice.priceValue }));
}

/** 장바구니 → 주문 만들기 값. 쿠폰 할인은 주문 전체 할인(discounts) 하나로만 넣는다 (줄 할인 없음) */
export function toOrderDto(d: Draft, discountValue: number, discountTitle: string): OrderDto {
  return {
    discounts: [{ amountMoney: { value: discountValue }, title: discountTitle }],
    lineItems: d.lineItems.map((l) => ({
      diningOption: l.diningOption,
      item: {
        id: l.item.id,
        title: l.item.title,
        // POS 는 titleI18n 에 null 을 준다 → SDK 검사(선택 칸)에 걸리지 않게 id · 이름만 넣는다
        category: { id: l.item.category.id, title: l.item.category.title },
        type: l.item.type,
      },
      quantity: { value: l.quantity },
      chargePrice: { value: (l.itemPrice.priceValue + optionSum(l)) * l.quantity },
      optionChoices: (l.optionChoices ?? []).map((c) => ({ id: c.id, quantity: c.quantity ?? 1 })),
      memo: l.memo || undefined,
    })),
    memo: d.memo || undefined,
    numGuests: d.numGuests,
  } as OrderDto;
}

/**
 * 장바구니에 이미 할인(주문 할인 · 메뉴 할인)이 있는지. 있으면 쿠폰을 적용하지 않는다:
 * 새 주문에는 쿠폰 할인 하나만 넣어서, 기존 할인을 옮기지 않으면 손님이 더 내게 된다 (메뉴 줄 할인은 결제 오류가 났던 방식이라 옮기지 않는다)
 */
export function hasDiscounts(d: Draft): boolean {
  return (d.discounts?.length ?? 0) > 0 || d.lineItems.some((l) => (l.discount?.length ?? 0) > 0);
}

/** 두 장바구니가 같은지 (줄 · 상품 · 수량 · 가격 · 옵션 · 메모). 주문을 만드는 사이 직원이 장바구니를 바꿨는지 볼 때 */
export function sameCart(a: Draft, b: Draft): boolean {
  const key = (d: Draft) =>
    d.lineItems
      .map((l) => [l.key, l.item.id, l.quantity, l.itemPrice?.priceValue, (l.optionChoices ?? []).map((c) => `${c.id}x${c.quantity ?? 1}`).sort().join("+"), l.memo ?? ""].join("|"))
      .sort()
      .join(",");
  return key(a) === key(b) && (a.discounts?.length ?? 0) === (b.discounts?.length ?? 0);
}

/** 장바구니 비교용 (같은 장바구니로 서버를 여러 번 부르지 않게) */
export function signature(d: { lineItems?: DraftLine[] } | undefined): string {
  const lines = Array.isArray(d?.lineItems) ? d!.lineItems : [];
  return lines.map((l) => `${l.item.id}x${l.quantity}@${l.itemPrice?.priceValue}`).sort().join(",");
}
