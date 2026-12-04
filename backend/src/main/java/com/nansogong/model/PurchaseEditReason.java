package com.nansogong.model;

/**
 * 발주 추천안을 사장님이 고친 이유 (#400, 구현-3-10). suggestion.change_reason 앞에 코드로 남는다 (구현-6-9 보정 재료).
 * RECIPE_USAGE 레시피 사용량 / STOCK_SITUATION 재고 상황 / SUPPLIER 발주처 / OTHER 기타 (글 필수)
 */
public enum PurchaseEditReason {
    RECIPE_USAGE, STOCK_SITUATION, SUPPLIER, OTHER
}
