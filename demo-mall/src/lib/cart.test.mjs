import { test } from 'node:test';
import assert from 'node:assert/strict';
import { isValidQuantity, mergeLines, subtractLines } from './cart.js';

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
