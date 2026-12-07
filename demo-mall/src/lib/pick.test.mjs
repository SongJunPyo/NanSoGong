import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadPick, pickShareHref, savePick } from './pick.js';

const RETURN = 'http://localhost:5173/inventory/items/7/edit?from=mall';
const product = { no: '5100102', name: '[새벽곳간] 무항생제 우유 1L', seller: { name: '새벽곳간' }, unit: { amount: 1000, label: 'mL' }, kind: 'carton', salesPrice: 2680 };

test('공유 주소: 돌아갈 주소의 쿼리는 두고 상품 칸을 붙인다', () => {
  const u = new URL(pickShareHref(RETURN, { mallKey: 'saebyeok', product, deal: { no: '51001021', optionName: null } }));
  assert.equal(u.origin + u.pathname, 'http://localhost:5173/inventory/items/7/edit');
  assert.equal(u.searchParams.get('from'), 'mall');
  assert.equal(u.searchParams.get('mallKey'), 'saebyeok');
  assert.equal(u.searchParams.get('productRef'), '5100102');
  assert.equal(u.searchParams.get('optionId'), '51001021');
  assert.equal(u.searchParams.get('productName'), '[새벽곳간] 무항생제 우유 1L');
  assert.equal(u.searchParams.get('sellerName'), '새벽곳간');
  assert.equal(u.searchParams.get('packAmount'), '1000');
  assert.equal(u.searchParams.get('packUnit'), 'mL');
  assert.equal(u.searchParams.get('packKind'), 'carton');
  assert.equal(u.searchParams.get('price'), '2680'); // 옵션 가격이 없으면 상품 판매가
});

test('공유 주소: 옵션을 고르면 그 옵션의 판매가를 보낸다', () => {
  const u = new URL(pickShareHref(RETURN, { mallKey: 'saebyeok', product, deal: { no: '51001022', optionName: '분쇄', salesPrice: 2900 } }));
  assert.equal(u.searchParams.get('price'), '2900');
});

test('공유 주소: 옵션 이름은 상품 이름 뒤에 붙인다', () => {
  const u = new URL(pickShareHref(RETURN, { mallKey: 'saebyeok', product, deal: { no: '51001022', optionName: '분쇄' } }));
  assert.equal(u.searchParams.get('productName'), '[새벽곳간] 무항생제 우유 1L · 분쇄');
});

test('고르기 기억: 1시간 안에만 쓴다', () => {
  const store = new Map();
  globalThis.sessionStorage = { getItem: (k) => store.get(k) ?? null, setItem: (k, v) => store.set(k, v), removeItem: (k) => store.delete(k) };
  savePick(RETURN, 1000);
  assert.deepEqual(loadPick(1000 + 59 * 60 * 1000), { returnUrl: RETURN });
  assert.equal(loadPick(1000 + 60 * 60 * 1000), null);
  delete globalThis.sessionStorage;
  assert.equal(loadPick(), null); // 저장소가 없으면 고르기 아님
});
