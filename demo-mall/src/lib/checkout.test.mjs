import { test } from 'node:test';
import assert from 'node:assert/strict';
import { expireUnpaidCheckouts } from './checkout.js';

const ck = (id, memberId, status, orderNo = null) => ({ id, memberId, status, orderNo });
const order = (orderNo, paymentStatus) => ({ orderNo, paymentStatus, orderStatus: paymentStatus === 'CANCELED' ? 'CANCELED' : 'ORDERED' });

test('같은 계정의 결제 전 주문서(OPEN)는 만료된다', () => {
  const { checkouts } = expireUnpaidCheckouts({ CK1: ck('CK1', 'cafe01', 'OPEN') }, [], 'cafe01');

  assert.equal(checkouts.CK1.status, 'EXPIRED');
});

test('결제 화면까지 간 주문서(PLACED · 결제 대기)도 만료되고 그 주문은 결제 취소된다', () => {
  const { checkouts, orders } = expireUnpaidCheckouts(
    { CK1: ck('CK1', 'cafe01', 'PLACED', 'O1') },
    [order('O1', 'PENDING')],
    'cafe01',
  );

  assert.equal(checkouts.CK1.status, 'EXPIRED');
  assert.deepEqual(orders[0], { orderNo: 'O1', paymentStatus: 'CANCELED', orderStatus: 'CANCELED' });
});

test('결제한 주문서 · 다른 계정 주문서 · 이미 만료된 주문서는 그대로 둔다', () => {
  const before = {
    PAID: ck('PAID', 'cafe01', 'PLACED', 'O1'),
    OTHER: ck('OTHER', 'cafe02', 'OPEN'),
    OLD: ck('OLD', 'cafe01', 'EXPIRED'),
  };
  const paidOrder = order('O1', 'PAID');

  const { checkouts, orders } = expireUnpaidCheckouts(before, [paidOrder], 'cafe01');

  assert.equal(checkouts.PAID.status, 'PLACED');
  assert.equal(checkouts.OTHER.status, 'OPEN');
  assert.equal(checkouts.OLD.status, 'EXPIRED');
  assert.equal(orders[0], paidOrder);
});

test('원본 주문서 · 주문은 바꾸지 않는다', () => {
  const before = { CK1: ck('CK1', 'cafe01', 'PLACED', 'O1') };
  const beforeOrders = [order('O1', 'PENDING')];

  expireUnpaidCheckouts(before, beforeOrders, 'cafe01');

  assert.equal(before.CK1.status, 'PLACED');
  assert.equal(beforeOrders[0].paymentStatus, 'PENDING');
});
