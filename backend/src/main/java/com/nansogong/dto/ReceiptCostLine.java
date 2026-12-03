package com.nansogong.dto;

import java.math.BigDecimal;

/**
 * 입고 단가 기록 한 줄 (MenuCostService.recordReceiptCosts 입력, #314). 입고 확정의 입고 품목 하나다.
 *
 * @param itemId        품목
 * @param receiptItemId 입고 품목 번호 (receipt_item.receipt_item_id). item_cost.ref_id 에 남는다
 * @param unitCost      관리 단위 1당 단가 (발주 단가 ÷ units_per_order)
 * @param qty           재고에 더한 양 (관리 단위, 정상 수량 × units_per_order). 같은 품목 줄을 합칠 때 가중치
 */
public record ReceiptCostLine(Long itemId, Long receiptItemId, BigDecimal unitCost, BigDecimal qty) {
}
