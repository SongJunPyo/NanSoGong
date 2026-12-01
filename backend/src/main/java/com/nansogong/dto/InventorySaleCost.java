package com.nansogong.dto;

import com.nansogong.model.InventorySaleCostStatus;

import java.math.BigDecimal;

/**
 * 판매 항목 1줄의 재료 원가 (InventoryCostService.saleCosts).
 *
 * @param cost   −Σ(qty_delta × unit_cost), 판매 차감 · 취소 환원 행. 반올림 전 (원 단위 반올림은 부르는 쪽이 합계로). CONFIRMED 가 아니면 null
 * @param status 확인 상태
 */
public record InventorySaleCost(BigDecimal cost, InventorySaleCostStatus status) {

    public static InventorySaleCost confirmed(BigDecimal cost) {
        return new InventorySaleCost(cost, InventorySaleCostStatus.CONFIRMED);
    }

    public static InventorySaleCost unconfirmed(InventorySaleCostStatus status) {
        return new InventorySaleCost(null, status);
    }
}
