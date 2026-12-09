// 상품 조회 API(/shop/v1) 응답 모양. 난소공 Spring 이 발주 제안 때 쇼핑몰 상품을 확인하는 곳이다 (SHOP_BASE_URL).
// 로컬 · dev 목업(mock/mappings/shop-demo.json)과 같은 모양으로 준다. 값은 화면 data-* 속성(facts.js)과 같은 규칙으로 만든다.
// 외부 의존 없는 순수 함수로 둔다 (단위 테스트: shopApi.test.mjs).
import { expectedDeliveryDate, optionNameOf, shippingTerms } from './facts.js';

// 검색 결과 수 한도. 난소공 AI 가 후보를 고를 때 보는 수(MAX_CANDIDATES_SHOWN)와 같다
export const SEARCH_LIMIT = 20;
// 검색어 길이 한도. 난소공 AI 검색어 한도(MAX_KEYWORD_LENGTH)와 같다
export const KEYWORD_MAX = 100;

/** 상품 하나. 품절이면 도착 예정일은 null (실행기 계약: 재고 있음 ⇔ 도착 예정일 있음) */
export function productView(product, nowMs) {
  const inStock = !product.isSoldOut;
  return {
    productId: product.no,
    name: product.name,
    sellerName: product.seller.name,
    options: product.dealProducts.map((deal) => ({ optionId: deal.no, optionName: optionNameOf(deal) })),
    packQty: product.unit.amount,
    packUnit: product.unit.label,
    price: product.salesPrice,
    shippingFee: shippingTerms(product.seller).fee,
    expectedDeliveryDate: inStock ? expectedDeliveryDate(product, nowMs) : null,
    inStock,
  };
}

/** 검색 결과 한 줄 */
export function summaryView(product) {
  return {
    productId: product.no,
    name: product.name,
    sellerName: product.seller.name,
    price: product.salesPrice,
    shippingFee: shippingTerms(product.seller).fee,
    inStock: !product.isSoldOut,
  };
}

/** 검색 응답. products 는 화면 검색(추천순)과 같은 순서로 받아 앞에서 SEARCH_LIMIT 개만 준다 */
export function searchView(keyword, products) {
  return { keyword, products: products.slice(0, SEARCH_LIMIT).map(summaryView) };
}

/** 검색어 확인. 앞뒤 공백을 뺀 1 ~ KEYWORD_MAX 자만 받는다. 아니면 null */
export function keywordOf(value) {
  const keyword = typeof value === 'string' ? value.trim() : '';
  return keyword.length > 0 && keyword.length <= KEYWORD_MAX ? keyword : null;
}
