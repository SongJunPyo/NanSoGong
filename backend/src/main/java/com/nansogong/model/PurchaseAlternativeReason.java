package com.nansogong.model;

/**
 * 지정 상품 대신 다른 상품을 고른 확인된 사유 (#305, docs/rules/domain.md 발주 · 구매 3). 로그인 만료 · 조회 오류는 사유가 아니다.
 * OUT_OF_STOCK 품절 / PRODUCT_NOT_FOUND 상품 없음 · 거래 중단 / PRICE_LIMIT_EXCEEDED 가격 기준 초과
 * / ARRIVAL_TOO_LATE 필요일까지 못 옴 / NO_DESIGNATED_PRODUCT 지정 상품을 정하지 않아 검색으로 고름
 */
public enum PurchaseAlternativeReason {
    OUT_OF_STOCK, PRODUCT_NOT_FOUND, PRICE_LIMIT_EXCEEDED, ARRIVAL_TOO_LATE, NO_DESIGNATED_PRODUCT
}
