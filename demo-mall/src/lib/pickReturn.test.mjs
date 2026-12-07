import { test } from 'node:test';
import assert from 'node:assert/strict';
import { pickReturnUrl } from './pickReturn.js';

const env = { NODE_ENV: 'development' }; // 로컬 기본 허용 주소: http://localhost:5173/…
const back = 'http://localhost:5173/inventory/items/7/edit';

test('허용 주소와 출처가 같으면 돌아갈 주소로 쓴다', () => {
  assert.equal(pickReturnUrl({ pick: '1', return_url: back }, env), back);
});

test('pick 이 아니거나 다른 출처 · 다른 scheme 이면 쓰지 않는다', () => {
  assert.equal(pickReturnUrl({ return_url: back }, env), null);
  assert.equal(pickReturnUrl({ pick: '1', return_url: 'https://evil.example.com/x' }, env), null);
  assert.equal(pickReturnUrl({ pick: '1', return_url: 'javascript:alert(1)' }, env), null);
  assert.equal(pickReturnUrl({ pick: '1', return_url: ['a', 'b'] }, env), null);
});

test('배포에서 허용 주소가 없으면 쓰지 않는다', () => {
  assert.equal(pickReturnUrl({ pick: '1', return_url: back }, { VERCEL: '1' }), null);
});
