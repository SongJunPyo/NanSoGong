package com.nansogong.model;

/**
 * 판매 항목 재료 원가의 확인 상태 (InventoryCostService.saleCosts, #146).
 * CONFIRMED 만 원가가 있고, 나머지는 원가 null (부르는 쪽이 미확인으로 센다).
 */
public enum InventorySaleCostStatus {
    /** 장부로 원가를 확정했다 (전부 취소된 판매는 0) */
    CONFIRMED,
    /** 판매 차감 행에 단가가 없다. 판매 시각 단가 사본이라 지금 단가를 넣어도 바뀌지 않는다 */
    NO_UNIT_COST,
    /** 늘어난 취소 수량이 아직 장부에 환원되지 않았다 (취소 환원 작업 전) */
    CANCEL_PENDING
}
