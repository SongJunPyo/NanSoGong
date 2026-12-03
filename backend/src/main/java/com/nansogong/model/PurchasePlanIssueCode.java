package com.nansogong.model;

/**
 * 발주 계획 검증 실패 코드 (#305, contracts/purchase-suggest/README.md "Spring 검증"). Python 은 문자열로 받는다.
 * ITEM_NOT_IN_JOB 작업에 없는 품목 · 같은 품목 두 번 / SUPPLIER_MISMATCH 작업의 거래처가 아님
 * / PRODUCT_MISMATCH 이 작업에서 조회한 그 상품의 마지막 결과와 다름 (조회하지 않았거나 주문할 수 없는 상품 포함)
 * / PACK_UNIT_UNKNOWN 상품 포장 단위를 품목 관리 단위로 바꿀 수 없음 / NO_NEED 필요량이 없는(null · 0) 품목
 * / QTY_MISMATCH 주문 수량 ≠ ⌈필요량 ÷ 상품 1개의 양⌉ / PRICE_LIMIT_EXCEEDED 관리 단위당 최대 가격 · 허용 상승률 초과
 * / ARRIVAL_TOO_LATE 필요일보다 늦게 옴 / SUBSTITUTE_NOT_ALLOWED 대안이 대체 허용 조건에 맞지 않음
 * / ALTERNATIVE_UNCONFIRMED 지정 상품이 아닌데 확인된 사유가 없음 (또는 지정 상품 · 옵션과 다름)
 * / DUPLICATE_PRODUCT 다른 품목 줄이 이미 고른 상품 · 옵션 (한 주문에 같은 상품 · 옵션이 두 줄이면 실행기 PLACE_ORDER 가 거절한다)
 */
public enum PurchasePlanIssueCode {
    ITEM_NOT_IN_JOB, SUPPLIER_MISMATCH, PRODUCT_MISMATCH, PACK_UNIT_UNKNOWN, NO_NEED, QTY_MISMATCH,
    PRICE_LIMIT_EXCEEDED, ARRIVAL_TOO_LATE, SUBSTITUTE_NOT_ALLOWED, ALTERNATIVE_UNCONFIRMED,
    DUPLICATE_PRODUCT
}
