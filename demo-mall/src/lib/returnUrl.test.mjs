import { test } from 'node:test';
import assert from 'node:assert/strict';
import { safeReturnUrl } from './returnUrl.js';

const REG = 'https://nansogong.example.com/purchase/return';

test('등록한 주소와 같거나 그 아래 경로면 쓴다', () => {
  assert.equal(safeReturnUrl(REG, REG), REG);
  assert.equal(safeReturnUrl(`${REG}/CK123?orderNo=1`, REG), `${REG}/CK123?orderNo=1`);
});

test('등록한 주소가 없으면 쓰지 않는다', () => {
  assert.equal(safeReturnUrl(REG, null), null);
  assert.equal(safeReturnUrl(REG, undefined), null);
});

test('javascript: · data: 주소는 막는다', () => {
  assert.equal(safeReturnUrl('javascript:alert(1)', REG), null);
  assert.equal(safeReturnUrl('data:text/html,hi', REG), null);
});

test('다른 도메인 · 비슷한 도메인 · 다른 포트는 막는다', () => {
  assert.equal(safeReturnUrl('https://evil.example.com/purchase/return', REG), null);
  assert.equal(safeReturnUrl('https://nansogong.example.com.evil.io/purchase/return', REG), null);
  assert.equal(safeReturnUrl('https://nansogong.example.com:8443/purchase/return', REG), null);
});

test('경로가 등록한 경로 밖이거나 접두어만 같으면 막는다', () => {
  assert.equal(safeReturnUrl('https://nansogong.example.com/admin', REG), null);
  assert.equal(safeReturnUrl('https://nansogong.example.com/purchase/returnx', REG), null);
});

test('http 는 로컬 주소만, 사용자 정보가 든 주소는 막는다', () => {
  assert.equal(safeReturnUrl('http://nansogong.example.com/purchase/return', 'http://nansogong.example.com/purchase/return'), null);
  assert.equal(safeReturnUrl('http://localhost:5173/purchase/return', 'http://localhost:5173/purchase/return'), 'http://localhost:5173/purchase/return');
  assert.equal(safeReturnUrl('https://user:pw@nansogong.example.com/purchase/return', REG), null);
});
