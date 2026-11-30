package com.nansogong.dto;

/**
 * 취소 환원 대상 후보 (SalesService.findDeductedItemsWithCancel): 차감이 끝난 판매 항목과 지금까지의 누적 취소 수량.
 * 재고 쪽은 CANCEL:{salesOrderItemId}:{canceledQuantity} 키가 이미 있으면 건너뛴다.
 */
public record SalesCanceledItem(Long salesOrderItemId, int canceledQuantity) {}
