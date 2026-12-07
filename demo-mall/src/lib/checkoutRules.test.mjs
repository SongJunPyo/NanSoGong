import { test } from 'node:test';
import assert from 'node:assert/strict';
import { CHECKOUT_TTL_MS, cancelError, paymentError, placeOrderError, viewError, withCheckoutId } from './checkoutRules.js';

const NOW = Date.parse('2026-12-08T01:00:00Z');
const ck = (over = {}) => ({ id: 'CK1', memberId: 'cafe01', status: 'OPEN', orderNo: null, expiresAt: new Date(NOW + CHECKOUT_TTL_MS).toISOString(), ...over });
const order = (over = {}) => ({ orderNo: 'O1', checkoutId: 'CK1', memberId: 'cafe01', paymentStatus: 'PENDING', ...over });

test('주문서는 만든 계정만 연다', () => {
  assert.equal(viewError(ck(), 'cafe01'), null);
  assert.equal(viewError(ck(), 'cafe02'), 'OTHER_ACCOUNT');
  assert.equal(viewError(null, 'cafe01'), 'NOT_FOUND');
});

test('결제 전 · 30분 안의 주문서만 주문할 수 있다', () => {
  assert.equal(placeOrderError(ck(), 'cafe01', NOW), null);
  assert.equal(placeOrderError(ck(), 'cafe02', NOW), 'OTHER_ACCOUNT');
  assert.equal(placeOrderError(ck({ status: 'PLACED', orderNo: 'O1' }), 'cafe01', NOW), 'NOT_OPEN');
  assert.equal(placeOrderError(ck({ status: 'EXPIRED' }), 'cafe01', NOW), 'EXPIRED');
});

test('만료 시각 경계: 30분이 되는 순간부터 막힌다', () => {
  assert.equal(placeOrderError(ck(), 'cafe01', NOW + CHECKOUT_TTL_MS - 1), null);
  assert.equal(placeOrderError(ck(), 'cafe01', NOW + CHECKOUT_TTL_MS), 'EXPIRED');
});

test('결제 승인은 결제 대기 주문 하나에 한 번만', () => {
  const placed = ck({ status: 'PLACED', orderNo: 'O1' });
  assert.equal(paymentError(order(), placed, 'cafe01', NOW), null);
  assert.equal(paymentError(order({ paymentStatus: 'PAID' }), placed, 'cafe01', NOW), 'NOT_PENDING');
  assert.equal(paymentError(order(), placed, 'cafe02', NOW), 'OTHER_ACCOUNT');
  assert.equal(paymentError(null, placed, 'cafe01', NOW), 'NOT_FOUND');
});

test('주문서가 만료됐거나 다른 주문으로 넘어갔으면 결제 승인하지 않는다', () => {
  assert.equal(paymentError(order(), ck({ status: 'EXPIRED', orderNo: 'O1' }), 'cafe01', NOW), 'NOT_PENDING');
  assert.equal(paymentError(order(), ck({ status: 'PLACED', orderNo: 'O2' }), 'cafe01', NOW), 'NOT_PENDING');
  assert.equal(paymentError(order(), ck({ status: 'PLACED', orderNo: 'O1' }), 'cafe01', NOW + CHECKOUT_TTL_MS), 'EXPIRED');
});

test('결제 취소는 결제 대기 주문만', () => {
  assert.equal(cancelError(order(), 'cafe01'), null);
  assert.equal(cancelError(order({ paymentStatus: 'PAID' }), 'cafe01'), 'NOT_PENDING');
  assert.equal(cancelError(order(), 'cafe02'), 'OTHER_ACCOUNT');
});

test('돌아갈 주소에 checkoutId 를 붙인다', () => {
  assert.equal(withCheckoutId('https://app.example.com/orders/checkout/return', 'CK1'), 'https://app.example.com/orders/checkout/return?checkoutId=CK1');
  assert.equal(withCheckoutId('https://app.example.com/r?checkoutId=OLD&x=1', 'CK2'), 'https://app.example.com/r?checkoutId=CK2&x=1');
  assert.equal(withCheckoutId(null, 'CK1'), null);
  assert.equal(withCheckoutId('not a url', 'CK1'), null);
});
