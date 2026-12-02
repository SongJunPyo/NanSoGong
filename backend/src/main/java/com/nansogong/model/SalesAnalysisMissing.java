package com.nansogong.model;

/**
 * 매출 AI 분석 맥락의 부족한 자료 코드 (#247, SalesAnalysisContextService.context 의 missing).
 * Python 이 결과의 missing 에 그대로 옮긴다. 날짜 목록은 코드에 넣지 않고 맥락의 period.notReceivedDates 로 준다.
 * 예상 이익 누락 항목(SalesProfitMissing)과 같은 기준이고, 비교 기간 것은 COMPARE_ 를 붙인다.
 */
public enum SalesAnalysisMissing {
    /** 분석 기간 중 판매 자료를 받지 못한 날이 있음 (매출 집계 10) */
    SALES_NOT_RECEIVED,
    /** 분석 기간에 원가를 알 수 없는 판매가 있음 → 재료 원가 · 원가율 · 예상 이익 null */
    MATERIAL_COST_UNCONFIRMED,
    /** 분석 기간에 걸친 달 중 비용 입력을 확인하지 않은 분류가 있음 → 입력된 비용 기준 */
    EXPENSE_UNCONFIRMED,
    /** 비교 기간 중 판매 자료를 받지 못한 날이 있음 */
    COMPARE_SALES_NOT_RECEIVED,
    /** 비교 기간에 원가를 알 수 없는 판매가 있음 */
    COMPARE_MATERIAL_COST_UNCONFIRMED,
    /** 비교 기간에 걸친 달 중 비용 입력을 확인하지 않은 분류가 있음 */
    COMPARE_EXPENSE_UNCONFIRMED
}
