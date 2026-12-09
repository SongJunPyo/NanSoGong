// 주문서 · 결제 규칙 (#482). 외부 의존 없는 순수 함수로 둔다 (단위 테스트: checkoutRules.test.mjs).
// 서버(src/server/mall.js)가 DB 에서 행을 잠근 뒤 이 함수로 판단한다.
// 값이 null 이면 통과, 아니면 막힌 이유 코드.

export const CHECKOUT_TTL_MS = 30 * 60 * 1000;

const expired = (checkout, nowMs) => new Date(checkout.expiresAt).getTime() <= nowMs;

/** 주문서를 열어 볼 수 있는지: 만든 계정만 연다 */
export function viewError(checkout, loginId) {
  if (!checkout) return 'NOT_FOUND';
  if (checkout.memberId !== loginId) return 'OTHER_ACCOUNT';
  return null;
}

/** 주문서로 주문(결제 대기)을 만들 수 있는지: 만든 계정 · 결제 전(OPEN) · 30분 안 */
export function placeOrderError(checkout, loginId, nowMs) {
  const denied = viewError(checkout, loginId);
  if (denied) return denied;
  if (checkout.status !== 'OPEN') return checkout.status === 'EXPIRED' ? 'EXPIRED' : 'NOT_OPEN';
  if (expired(checkout, nowMs)) return 'EXPIRED';
  return null;
}

/**
 * 결제를 승인할 수 있는지: 주문한 계정 · 결제 대기 · 주문서가 아직 이 주문으로 결제 중 · 30분 안.
 * 주문서 만료 뒤에는 승인하지 않는다 (난소공이 만료 직후 마지막으로 결제를 확인하고 주문 대기로 되돌리기 때문)
 */
export function paymentError(order, checkout, loginId, nowMs) {
  if (!order) return 'NOT_FOUND';
  if (order.memberId !== loginId) return 'OTHER_ACCOUNT';
  if (order.paymentStatus !== 'PENDING') return 'NOT_PENDING';
  if (!checkout || checkout.status !== 'PLACED' || checkout.orderNo !== order.orderNo) return 'NOT_PENDING';
  if (expired(checkout, nowMs)) return 'EXPIRED';
  return null;
}

/** 결제 취소(주문서로 돌아가기)를 할 수 있는지 */
export function cancelError(order, loginId) {
  if (!order) return 'NOT_FOUND';
  if (order.memberId !== loginId) return 'OTHER_ACCOUNT';
  if (order.paymentStatus !== 'PENDING') return 'NOT_PENDING';
  return null;
}

/**
 * 결제 후 돌아갈 주소: 주문서의 returnUrl 에 ?checkoutId= 를 붙인다 (난소공 /orders/checkout/return 이 읽는다).
 * 주소가 틀리면 null. 등록 주소와 맞는지는 lib/returnUrl.js 의 safeReturnUrl 이 따로 확인한다
 */
export function withCheckoutId(returnUrl, checkoutId) {
  if (!returnUrl) return null;
  try {
    const u = new URL(returnUrl);
    u.searchParams.set('checkoutId', checkoutId);
    return u.toString();
  } catch {
    return null;
  }
}
