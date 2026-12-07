// 실행기(#462)가 화면에서 고정 코드로 읽는 값 (#516). 화면 문장 대신 data-* 속성으로 넣는다.
// 속성 이름은 실행기 계약(contracts/executor/README.md "data 모양")의 칸 이름을 kebab-case 로 쓴 것이다.
// 외부 의존 없는 순수 함수로 둔다 (단위 테스트: facts.test.mjs). 속성 목록은 README "실행기가 읽는 값".

const KST_OFFSET_MS = 9 * 60 * 60 * 1000;
const DAY_MS = 24 * 60 * 60 * 1000;
// 새벽배송: 이 시각(한국) 전에 주문하면 내일, 지나면 모레 도착 ("밤 11시 전 주문하면 내일 아침 7시 전 도착")
export const DAWN_CUTOFF_HOUR = 23;
// 옵션이 없는 상품(딜 하나, 이름 없음)의 옵션 이름. 계약은 옵션 이름이 1자 이상이다
export const DEFAULT_OPTION_NAME = '기본';

/** 그 시각의 한국 날짜 YYYY-MM-DD */
export function kstDate(ms) {
  return new Date(ms + KST_OFFSET_MS).toISOString().slice(0, 10);
}

function kstHour(ms) {
  return new Date(ms + KST_OFFSET_MS).getUTCHours();
}

/**
 * 지금 주문하면 도착하는 날까지 며칠인지.
 * 판매자에 도착 일수가 있으면(한바구니) 그 값, 없으면(새벽곳간) 배송 방법으로 정한다.
 * 화면 문장이 "2~3일"처럼 범위면 늦은 쪽을 쓴다 (도착 기한 대조에서 이른 날짜로 통과시키지 않게).
 */
export function arrivalDays(product, nowMs) {
  if (product.seller?.arrivalDays) return product.seller.arrivalDays;
  if (product.delivery === 'DAWN') return kstHour(nowMs) < DAWN_CUTOFF_HOUR ? 1 : 2;
  if (product.delivery === 'PARCEL') return 2;
  return 3;                                     // SELLER: 판매자배송 2~3일
}

/** 지금 주문하면 도착하는 한국 날짜 YYYY-MM-DD */
export function expectedDeliveryDate(product, nowMs) {
  return kstDate(nowMs + arrivalDays(product, nowMs) * DAY_MS);
}

/** 판매자 기본 배송비와 무료 기준 금액. 늘 무료면 배송비 0 · 기준 없음(null), 무료 조건이 없으면 기준 null */
export function shippingTerms(seller) {
  if (seller.fee === 0 || seller.freeMin === 0) return { fee: 0, freeMin: null };
  return { fee: seller.fee, freeMin: seller.freeMin };
}

export function optionNameOf(deal) {
  return deal.optionName ?? DEFAULT_OPTION_NAME;
}

// null · undefined 칸은 속성을 넣지 않는다 (실행기는 속성이 없으면 값이 없는 것으로 읽는다)
function attrs(entries) {
  return Object.fromEntries(Object.entries(entries).filter(([, v]) => v !== null && v !== undefined).map(([k, v]) => [k, String(v)]));
}

function shippingAttrs(seller) {
  const { fee, freeMin } = shippingTerms(seller);
  return { 'data-shipping-fee': fee, 'data-free-shipping-min': freeMin };
}

/** 검색 결과 · 메인 상품 카드 */
export function cardAttrs(product) {
  return attrs({
    'data-product-id': product.no,
    'data-seller-name': product.seller.name,
    'data-price': product.salesPrice,
    ...shippingAttrs(product.seller),
    'data-in-stock': !product.isSoldOut,
  });
}

/** 상품 상세. 도착 예정일은 재고가 있고 지금 시각(nowMs)을 알 때만 넣는다 */
export function goodsAttrs(product, nowMs) {
  const inStock = !product.isSoldOut;
  return attrs({
    'data-product-id': product.no,
    'data-seller-name': product.seller.name,
    'data-pack-qty': product.unit.amount,
    'data-pack-unit': product.unit.label,
    'data-price': product.salesPrice,
    ...shippingAttrs(product.seller),
    'data-expected-delivery-date': inStock && nowMs !== undefined ? expectedDeliveryDate(product, nowMs) : null,
    'data-in-stock': inStock,
  });
}

/** 상품 상세의 옵션 한 개 (딜) */
export function optionAttrs(deal) {
  return attrs({ 'data-option-id': deal.no, 'data-option-name': optionNameOf(deal) });
}

/** 주문서 전체 */
export function checkoutAttrs(checkout) {
  return attrs({
    'data-checkout-id': checkout.id,
    'data-checkout-expires-at': checkout.expiresAt,
    'data-shipping-fee': checkout.amounts.deliveryFee,
    'data-total-amount': checkout.amounts.total,
  });
}

/** 주문서 한 줄. sellerName 은 줄의 판매자 이름 */
export function checkoutLineAttrs(item, sellerName) {
  return attrs({
    'data-product-id': item.productNo,
    'data-option-id': item.dealNo,
    'data-option-name': item.optionName ?? DEFAULT_OPTION_NAME,
    'data-qty': item.quantity,
    'data-seller-name': sellerName,
    'data-expected-delivery-date': item.expectedDeliveryDate,
  });
}

// 실행기 계약의 결제 상태 (PAID · PENDING). 결제 취소(CANCELED)는 계약에 없다
const READABLE_PAYMENT_STATUSES = new Set(['PAID', 'PENDING']);

/** 실행기에 보여 줄 주문인지. 결제 취소한 주문은 빼서, 계약에 없는 값 때문에 주문 내역 전체를 못 읽는 일이 없게 한다 */
export function isReadableOrder(order) {
  return READABLE_PAYMENT_STATUSES.has(order.paymentStatus);
}

/**
 * 주문 내역 카드. 결제 취소한 주문(isReadableOrder 가 false)은 속성을 넣지 않는다.
 * 결제 금액은 결제 완료(PAID)일 때만 넣는다 (계약 paidAmount).
 * 배송은 흉내 내지 않아서, 결제 완료면 배송 준비(PREPARING)이고 그 밖은 넣지 않는다.
 */
export function orderAttrs(order) {
  if (!isReadableOrder(order)) return {};
  const paid = order.paymentStatus === 'PAID';
  return attrs({
    'data-order': true,
    'data-order-no': order.orderNo,
    'data-checkout-id': order.checkoutId,
    'data-order-status': order.orderStatus,
    'data-payment-status': order.paymentStatus,
    'data-delivery-status': paid ? 'PREPARING' : null,
    'data-ordered-at': order.orderedAt,
    'data-paid-amount': paid ? order.amounts.total : null,
  });
}

/** 주문 내역의 품목 한 줄 */
export function orderLineAttrs(item) {
  return attrs({ 'data-product-id': item.productNo, 'data-option-id': item.dealNo, 'data-qty': item.quantity });
}
