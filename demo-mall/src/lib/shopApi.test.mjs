import { test } from 'node:test';
import assert from 'node:assert/strict';
import { keywordOf, KEYWORD_MAX, productView, SEARCH_LIMIT, searchView, summaryView } from './shopApi.js';

// 2026-12-07 10:00 KST = 01:00 UTC
const MORNING = Date.parse('2026-12-07T01:00:00Z');

const SAEBYEOK = { id: 'SB', name: '새벽곳간', fee: 3000, freeMin: 40000, arrival: null };
const product = (over = {}) => ({
  no: '5100501',
  name: '[시럽공방] 바닐라 시럽 1L',
  seller: SAEBYEOK,
  delivery: 'DAWN',
  unit: { amount: 1000, label: 'mL' },
  salesPrice: 15000,
  isSoldOut: false,
  dealProducts: [{ no: '51005011', optionName: null }],
  ...over,
});

test('상품 하나: 목업(shop-demo.json)과 같은 칸 · 값으로 준다', () => {
  assert.deepEqual(productView(product(), MORNING), {
    productId: '5100501',
    name: '[시럽공방] 바닐라 시럽 1L',
    sellerName: '새벽곳간',
    options: [{ optionId: '51005011', optionName: '기본' }],
    packQty: 1000,
    packUnit: 'mL',
    price: 15000,
    shippingFee: 3000,
    expectedDeliveryDate: '2026-12-08',
    inStock: true,
  });
});

test('상품 하나: 옵션이 여럿이면 옵션마다 번호 · 이름', () => {
  const view = productView(product({ dealProducts: [{ no: '51005011', optionName: '1L' }, { no: '51005012', optionName: '500mL' }] }), MORNING);

  assert.deepEqual(view.options, [{ optionId: '51005011', optionName: '1L' }, { optionId: '51005012', optionName: '500mL' }]);
});

test('상품 하나: 품절이면 재고 없음 · 도착 예정일 없음', () => {
  const view = productView(product({ isSoldOut: true }), MORNING);

  assert.equal(view.inStock, false);
  assert.equal(view.expectedDeliveryDate, null);
});

test('배송비: 늘 무료인 판매자는 0 (화면 data-shipping-fee 와 같다)', () => {
  const seller = { id: 'HB01', name: '한빛식자재', fee: 0, freeMin: null, arrivalDays: 1 };

  assert.equal(productView(product({ seller }), MORNING).shippingFee, 0);
  assert.equal(summaryView(product({ seller })).shippingFee, 0);
});

test('검색: 한 줄 모양, 앞에서 SEARCH_LIMIT 개만', () => {
  const many = Array.from({ length: SEARCH_LIMIT + 5 }, (_, i) => product({ no: String(6100000 + i) }));
  const view = searchView('바닐라', many);

  assert.equal(view.keyword, '바닐라');
  assert.equal(view.products.length, SEARCH_LIMIT);
  assert.deepEqual(view.products[0], {
    productId: '6100000', name: '[시럽공방] 바닐라 시럽 1L', sellerName: '새벽곳간', price: 15000, shippingFee: 3000, inStock: true,
  });
});

test('검색어: 앞뒤 공백을 빼고 1 ~ KEYWORD_MAX 자만', () => {
  assert.equal(keywordOf('  우유 '), '우유');
  assert.equal(keywordOf('   '), null);
  assert.equal(keywordOf(null), null);
  assert.equal(keywordOf('가'.repeat(KEYWORD_MAX)), '가'.repeat(KEYWORD_MAX));
  assert.equal(keywordOf('가'.repeat(KEYWORD_MAX + 1)), null);
});
