import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  cardAttrs, checkoutAttrs, checkoutLineAttrs, expectedDeliveryDate, goodsAttrs, isReadableOrder, kstDate, optionAttrs, orderAttrs, orderLineAttrs, shippingTerms,
} from './facts.js';

// 2026-12-07 10:00 KST = 01:00 UTC
const MORNING = Date.parse('2026-12-07T01:00:00Z');
// 2026-12-07 23:30 KST
const LATE_NIGHT = Date.parse('2026-12-07T14:30:00Z');
// 2026-12-07 00:30 KST (UTC 로는 아직 12-06)
const AFTER_MIDNIGHT = Date.parse('2026-12-06T15:30:00Z');

const SAEBYEOK = { id: 'SB', name: '새벽곳간', fee: 3000, freeMin: 40000, arrival: null };
const product = (over = {}) => ({
  no: '5100102', seller: SAEBYEOK, delivery: 'DAWN', unit: { amount: 1000, label: 'mL' }, salesPrice: 2680, isSoldOut: false, ...over,
});

test('한국 날짜: UTC 로 전날이어도 한국 날짜를 쓴다', () => {
  assert.equal(kstDate(AFTER_MIDNIGHT), '2026-12-07');
});

test('새벽배송은 밤 11시 전이면 내일, 지나면 모레', () => {
  assert.equal(expectedDeliveryDate(product(), MORNING), '2026-12-08');
  assert.equal(expectedDeliveryDate(product(), LATE_NIGHT), '2026-12-09');
});

test('택배는 모레, 판매자배송(2~3일)은 늦은 쪽 3일', () => {
  assert.equal(expectedDeliveryDate(product({ delivery: 'PARCEL' }), MORNING), '2026-12-09');
  assert.equal(expectedDeliveryDate(product({ delivery: 'SELLER' }), MORNING), '2026-12-10');
});

test('한바구니는 판매자 도착 일수를 쓴다 (배송 방법보다 먼저)', () => {
  const seller = { id: 'HB04', name: '골목마트', fee: 2500, freeMin: null, arrivalDays: 2 };

  assert.equal(expectedDeliveryDate(product({ seller, delivery: 'DAWN' }), MORNING), '2026-12-09');
});

test('배송비: 늘 무료면 0 · 기준 없음, 무료 조건이 없으면 기준 없음', () => {
  assert.deepEqual(shippingTerms(SAEBYEOK), { fee: 3000, freeMin: 40000 });
  assert.deepEqual(shippingTerms({ fee: 0, freeMin: 0 }), { fee: 0, freeMin: null });
  assert.deepEqual(shippingTerms({ fee: 2500, freeMin: null }), { fee: 2500, freeMin: null });
});

test('상품 상세: 재고가 있으면 도착 예정일을 넣는다', () => {
  assert.deepEqual(goodsAttrs(product(), MORNING), {
    'data-product-id': '5100102',
    'data-seller-name': '새벽곳간',
    'data-pack-qty': '1000',
    'data-pack-unit': 'mL',
    'data-price': '2680',
    'data-shipping-fee': '3000',
    'data-free-shipping-min': '40000',
    'data-expected-delivery-date': '2026-12-08',
    'data-in-stock': 'true',
  });
});

test('상품 상세: 품절이거나 시각을 모르면(서버 렌더) 도착 예정일을 넣지 않는다', () => {
  const soldOut = goodsAttrs(product({ isSoldOut: true }), MORNING);

  assert.equal(soldOut['data-in-stock'], 'false');
  assert.equal('data-expected-delivery-date' in soldOut, false);
  assert.equal('data-expected-delivery-date' in goodsAttrs(product()), false);
});

test('옵션 없는 상품의 옵션 이름은 기본', () => {
  assert.deepEqual(optionAttrs({ no: '51001021', optionName: null }), { 'data-option-id': '51001021', 'data-option-name': '기본' });
  assert.deepEqual(optionAttrs({ no: '51002011', optionName: '홀빈' }), { 'data-option-id': '51002011', 'data-option-name': '홀빈' });
});

test('상품 카드: 무료 기준이 없으면 그 속성을 넣지 않는다', () => {
  const attrs = cardAttrs(product({ seller: { name: '골목마트', fee: 2500, freeMin: null } }));

  assert.equal(attrs['data-shipping-fee'], '2500');
  assert.equal('data-free-shipping-min' in attrs, false);
});

test('주문서 · 주문서 줄', () => {
  const checkout = { id: 'CKAB12CD34', expiresAt: '2026-12-07T01:30:00.000Z', amounts: { deliveryFee: 3000, total: 25680 } };
  const item = { productNo: '5100102', dealNo: '51001021', optionName: null, quantity: 3, expectedDeliveryDate: '2026-12-08' };

  assert.deepEqual(checkoutAttrs(checkout), {
    'data-checkout-id': 'CKAB12CD34',
    'data-checkout-expires-at': '2026-12-07T01:30:00.000Z',
    'data-shipping-fee': '3000',
    'data-total-amount': '25680',
  });
  assert.deepEqual(checkoutLineAttrs(item, '새벽곳간'), {
    'data-product-id': '5100102',
    'data-option-id': '51001021',
    'data-option-name': '기본',
    'data-qty': '3',
    'data-seller-name': '새벽곳간',
    'data-expected-delivery-date': '2026-12-08',
  });
});

test('주문 내역: 결제 금액 · 배송 상태는 결제 완료일 때만 넣는다', () => {
  const base = { orderNo: '2612070000001', checkoutId: 'CKAB12CD34', orderStatus: 'ORDERED', orderedAt: '2026-12-07T01:10:00.000Z', amounts: { total: 25680 } };

  const paid = orderAttrs({ ...base, paymentStatus: 'PAID' });
  const pending = orderAttrs({ ...base, paymentStatus: 'PENDING' });

  assert.equal(paid['data-paid-amount'], '25680');
  assert.equal(paid['data-delivery-status'], 'PREPARING');
  assert.equal('data-paid-amount' in pending, false);
  assert.equal('data-delivery-status' in pending, false);
  assert.equal(pending['data-ordered-at'], '2026-12-07T01:10:00.000Z');
  assert.deepEqual(orderLineAttrs({ productNo: '5100201', dealNo: '51002011', quantity: 2 }),
    { 'data-product-id': '5100201', 'data-option-id': '51002011', 'data-qty': '2' });
});

test('주문 내역: 결제 취소한 주문은 속성을 넣지 않는다 (계약에 없는 상태라 LIST_ORDERS 전체가 실패하지 않게)', () => {
  const canceled = { orderNo: '2612070000002', checkoutId: 'CKOLD', orderStatus: 'CANCELED', paymentStatus: 'CANCELED', orderedAt: '2026-12-07T01:00:00.000Z', amounts: { total: 1000 } };

  assert.equal(isReadableOrder(canceled), false);
  assert.deepEqual(orderAttrs(canceled), {});
  assert.equal(orderAttrs({ ...canceled, orderStatus: 'ORDERED', paymentStatus: 'PENDING' })['data-order'], 'true');
});
