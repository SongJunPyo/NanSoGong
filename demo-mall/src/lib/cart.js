// 장바구니 줄 계산. 외부 의존 없이 순수 함수로 둔다 (단위 테스트: cart.test.mjs).
// 줄 모양: { dealNo, quantity, selected }. 원본 배열 · 객체는 바꾸지 않고 새로 만든다.

// 같은 상품이면 수량을 더하되 최대 수량(maxOf(dealNo))을 넘지 않게 한다.
export function mergeLines(base, incoming, maxOf) {
  const out = base.map((l) => ({ ...l }));
  incoming.forEach((g) => {
    const max = maxOf(g.dealNo);
    const i = out.findIndex((x) => x.dealNo === g.dealNo);
    if (i >= 0) out[i] = { ...out[i], quantity: Math.min(max, out[i].quantity + g.quantity) };
    else out.push({ ...g, quantity: Math.min(max, g.quantity) });
  });
  return out;
}

// 결제한 수량만큼 장바구니에서 뺀다. 0 이하가 된 줄은 지운다.
export function subtractLines(cart, ordered) {
  return cart
    .map((l) => {
      const bought = ordered.filter((o) => o.dealNo === l.dealNo).reduce((s, o) => s + o.quantity, 0);
      return bought ? { ...l, quantity: l.quantity - bought } : { ...l };
    })
    .filter((l) => l.quantity > 0);
}

// 바로 주문할 수량이 1 이상 최대 수량 이하의 정수인지
export function isValidQuantity(quantity, max) {
  return Number.isInteger(quantity) && quantity >= 1 && quantity <= max;
}
