package com.nansogong.model;

/**
 * 예상 이익 계산에서 빠졌거나 확인되지 않은 항목 (구현-5-5, #174). 기준은 docs/rules/domain.md 예상 이익.
 */
public enum SalesProfitMissing {
    /** 기간 중 판매 자료를 받지 못한 날이 있음 (매출 집계 10) → 예상 이익 null */
    SALES_NOT_RECEIVED,
    /** 원가를 알 수 없는 판매가 있음 (원가율 · 비용 구성 3) → 예상 이익 null */
    MATERIAL_COST_UNCONFIRMED,
    /** 조회에 걸친 달 중 비용 입력을 확인하지 않은 분류가 있음 → 입력된 비용 기준 금액 */
    EXPENSE_UNCONFIRMED
}
