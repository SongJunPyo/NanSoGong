package com.nansogong.model;

/**
 * 판매 항목의 재고 차감 상태 (sales_order_item.deduct_status). docs/rules/domain.md 판매 → 재고 차감.
 * PENDING 저장만 함 → DONE 차감 완료 / NEEDS_FIX 미매핑 · 레시피 누락 · 음수 사용량 / SKIPPED 재고를 쓰지 않는 메뉴
 */
public enum SalesDeductStatus {
    PENDING, DONE, NEEDS_FIX, SKIPPED
}
