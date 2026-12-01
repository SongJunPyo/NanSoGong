package com.nansogong.model;

/**
 * 판매 항목의 재료 원가를 알 수 없는 사유 (원가율 · 비용 구성, #140 · #119 기준안 2).
 * 원가를 모르는 판매는 0원으로 더하지 않고 사유별로 센다.
 */
public enum SalesCostMissingReason {
    /** 아직 재고 차감 전 (deduct_status PENDING, 1분 작업 대기) */
    NOT_DEDUCTED,
    /** 메뉴 연결 · 레시피가 없어 차감 보류 (deduct_status NEEDS_FIX) */
    NEEDS_FIX,
    /** 판매 차감 행에 판매 시각 단가가 없음. 지금 단가를 넣어도 풀리지 않는다 (InventorySaleCostStatus.NO_UNIT_COST) */
    NO_UNIT_COST,
    /** 늘어난 취소 수량이 아직 장부에 환원되지 않음 (InventorySaleCostStatus.CANCEL_PENDING) */
    CANCEL_PENDING,
    /** 차감이 끝났는데 재고 원가 조회 결과에 없음 (장부 이상, domain.md 도메인 사이 메서드 계약 saleCosts) */
    NO_LEDGER
}
