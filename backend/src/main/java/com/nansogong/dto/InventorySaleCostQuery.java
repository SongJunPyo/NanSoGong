package com.nansogong.dto;

/**
 * 재료 원가를 물을 판매 항목 (InventoryCostService.saleCosts). 부르는 쪽(매출)이 차감 상태 DONE 인 이 매장 판매만 넘긴다.
 *
 * @param quantity         판매 수량
 * @param canceledQuantity 지금 누적 취소 수량
 */
public record InventorySaleCostQuery(Long salesOrderItemId, int quantity, int canceledQuantity) {
}
