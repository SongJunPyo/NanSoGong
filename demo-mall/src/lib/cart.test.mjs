import { test } from 'node:test';
import assert from 'node:assert/strict';
import { applyCartOp, isValidQuantity, mergeLines, subtractLines } from './cart.js';

const max10 = () => 10;

test('같은 상품을 합치면 최대 수량에서 자른다', () => {
  const merged = mergeLines([{ dealNo: 'A', quantity: 10, selected: true }], [{ dealNo: 'A', quantity: 10, selected: true }], max10);
  assert.equal(merged[0].quantity, 10);
});

test('합칠 때 원래 배열의 줄 객체를 바꾸지 않는다', () => {
  const base = [{ dealNo: 'A', quantity: 2, selected: true }];
  const before = base[0];
  const merged = mergeLines(base, [{ dealNo: 'A', quantity: 3, selected: true }], max10);
  assert.equal(before.quantity, 2);
  assert.notEqual(merged[0], before);
  assert.equal(merged[0].quantity, 5);
});

test('새 상품은 뒤에 붙고 최대 수량에서 자른다', () => {
  const merged = mergeLines([{ dealNo: 'A', quantity: 1, selected: true }], [{ dealNo: 'B', quantity: 15, selected: true }], max10);
  assert.deepEqual(merged.map((l) => [l.dealNo, l.quantity]), [['A', 1], ['B', 10]]);
});

test('결제한 수량만큼만 빼고 남은 수량은 둔다', () => {
  const left = subtractLines([{ dealNo: 'A', quantity: 3, selected: true }], [{ dealNo: 'A', quantity: 1 }]);
  assert.equal(left[0].quantity, 2);
});

test('0 이하가 되면 줄을 지우고 다른 상품은 그대로 둔다', () => {
  const left = subtractLines(
    [{ dealNo: 'A', quantity: 2, selected: true }, { dealNo: 'B', quantity: 1, selected: false }],
    [{ dealNo: 'A', quantity: 2 }],
  );
  assert.deepEqual(left.map((l) => l.dealNo), ['B']);
});

test('바로 주문 수량은 1 이상 최대 수량 이하 정수만', () => {
  assert.equal(isValidQuantity(1, 10), true);
  assert.equal(isValidQuantity(10, 10), true);
  assert.equal(isValidQuantity(0, 10), false);
  assert.equal(isValidQuantity(11, 10), false);
  assert.equal(isValidQuantity(1.5, 10), false);
});

test('장바구니 조작: 담기는 합치고 최대 수량에서 자른다', () => {
  const max = () => 5;
  assert.deepEqual(applyCartOp([{ dealNo: 'A', quantity: 4, selected: false }], { type: 'add', dealNo: 'A', quantity: 3 }, max), [{ dealNo: 'A', quantity: 5, selected: false }]);
  assert.deepEqual(applyCartOp([], { type: 'add', dealNo: 'B', quantity: 2 }, max), [{ dealNo: 'B', quantity: 2, selected: true }]);
});

test('장바구니 조작: 담기 두 번은 순서가 바뀌어도 결과가 같다', () => {
  const max = () => 999;
  const a = { type: 'add', dealNo: 'A', quantity: 1 };
  const b = { type: 'add', dealNo: 'B', quantity: 2 };
  const ab = applyCartOp(applyCartOp([], a, max), b, max);
  const ba = applyCartOp(applyCartOp([], b, max), a, max);
  assert.deepEqual([...ab].sort((x, y) => x.dealNo.localeCompare(y.dealNo)), [...ba].sort((x, y) => x.dealNo.localeCompare(y.dealNo)));
});

test('장바구니 조작: 수량 · 선택 · 삭제, 모르는 조작은 null', () => {
  const max = () => 10;
  const cart = [{ dealNo: 'A', quantity: 1, selected: true }, { dealNo: 'B', quantity: 1, selected: true }];
  assert.equal(applyCartOp(cart, { type: 'quantity', dealNo: 'A', quantity: 30 }, max)[0].quantity, 10);
  assert.deepEqual(applyCartOp(cart, { type: 'select', dealNos: ['B'], selected: false }, max).map((l) => l.selected), [true, false]);
  assert.deepEqual(applyCartOp(cart, { type: 'remove', dealNos: ['A'] }, max), [{ dealNo: 'B', quantity: 1, selected: true }]);
  assert.equal(applyCartOp(cart, { type: 'clear' }, max), null);
  assert.equal(cart[0].quantity, 1);   // 원본은 그대로
});
