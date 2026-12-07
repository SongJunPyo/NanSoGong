// 주문서 규칙. 외부 의존 없는 순수 함수로 둔다 (단위 테스트: checkout.test.mjs).

/**
 * 같은 계정이 새 주문서를 만들 때, 결제가 끝나지 않은 이전 주문서를 만료시킨다 (#516).
 * 실행기가 다시 떠서 같은 명령으로 주문서를 또 만들어도, 결제할 수 있는 링크는 하나만 남게 한다
 * (contracts/executor/README.md "같은 명령 재전송". 매장 · 쇼핑몰마다 열린 주문 대기가 하나라서 계정당 하나면 된다).
 *
 * - 결제 전 주문서(OPEN) → EXPIRED
 * - 결제 화면까지 간 주문서(PLACED)도 결제 대기(PENDING)면 → EXPIRED, 그 주문은 결제 취소(CANCELED).
 *   결제 화면을 열어 둔 채로 승인하지 못하게 한다
 * - 결제한 주문서 · 다른 계정 주문서 · 이미 만료된 주문서는 그대로
 *
 * 원본은 바꾸지 않고 새 객체를 돌려준다.
 */
export function expireUnpaidCheckouts(checkouts, orders, memberId) {
  const pendingOrderNos = new Set(orders.filter((o) => o.paymentStatus === 'PENDING').map((o) => o.orderNo));
  const canceled = new Set();
  const next = {};
  Object.entries(checkouts).forEach(([id, ck]) => {
    const unpaid = ck.status === 'OPEN' || (ck.status === 'PLACED' && pendingOrderNos.has(ck.orderNo));
    if (ck.memberId !== memberId || !unpaid) {
      next[id] = ck;
      return;
    }
    if (ck.status === 'PLACED') canceled.add(ck.orderNo);
    next[id] = { ...ck, status: 'EXPIRED' };
  });
  const nextOrders = orders.map((o) => (canceled.has(o.orderNo) ? { ...o, paymentStatus: 'CANCELED', orderStatus: 'CANCELED' } : o));
  return { checkouts: next, orders: nextOrders };
}
