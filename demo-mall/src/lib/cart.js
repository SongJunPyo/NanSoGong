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

// 장바구니 조작 하나를 적용한다 (#482). 화면(먼저 보여 주기)과 서버(저장)가 같은 함수를 쓴다.
// 조작 하나씩 보내서, 담자마자 다른 화면으로 넘어가도(요청 keepalive) 담은 것이 사라지지 않는다.
// 담기(add)는 더하기라 도착 순서가 섞여도 모두 반영된다. 수량 · 선택 · 삭제는 값을 바꾸는 조작이라 화면이 앞 요청이 끝난 뒤 보낸다 (store.changeCart).
//   { type: 'add', dealNo, quantity } · { type: 'quantity', dealNo, quantity } · { type: 'select', dealNos, selected } · { type: 'remove', dealNos }
// 모르는 조작이면 null
export function applyCartOp(cart, op, maxOf) {
  switch (op?.type) {
    case 'add':
      return mergeLines(cart, [{ dealNo: op.dealNo, quantity: op.quantity, selected: true }], maxOf);
    case 'quantity':
      return cart.map((l) => (l.dealNo === op.dealNo ? { ...l, quantity: Math.min(maxOf(l.dealNo), op.quantity) } : { ...l }));
    case 'select':
      return cart.map((l) => (op.dealNos.includes(l.dealNo) ? { ...l, selected: op.selected } : { ...l }));
    case 'remove':
      return cart.filter((l) => !op.dealNos.includes(l.dealNo)).map((l) => ({ ...l }));
    default:
      return null;
  }
}
