package com.nansogong.model;

/**
 * 예상 이익을 어디까지 믿을 수 있는지 (구현-5-5, #174). 기준은 docs/rules/domain.md 예상 이익.
 */
public enum SalesProfitStatus {
    /** 판매 자료 · 재료 원가 · 운영 비용 입력을 모두 확인함 */
    CONFIRMED,
    /** 금액은 있지만 운영 비용에 미확인 달 · 분류가 있어 "입력된 비용 기준" 예상 이익 */
    EXPENSES_UNCONFIRMED,
    /** 판매 자료를 다 받지 못했거나 원가 미확인 판매가 있어 예상 이익을 알 수 없음 (null) */
    UNAVAILABLE
}
