package com.nansogong.dto;

import com.nansogong.model.InventoryTransaction;
import com.nansogong.model.InventoryTransactionType;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 재고 장부 한 줄 응답. qtyDelta 는 증감량 (폐기 · 손실이면 음수).
 * unitCost 는 그 행에 남긴 관리 단위 1당 단가 사본 (단가 기록이 없었으면 null)
 */
public record InventoryTransactionResponse(
        Long id,
        Long itemId,
        InventoryTransactionType txnType,
        BigDecimal qtyDelta,
        BigDecimal unitCost,
        Instant occurredAt,
        Instant recordedAt,
        String memo
) {
    public static InventoryTransactionResponse from(InventoryTransaction txn) {
        return new InventoryTransactionResponse(txn.getId(), txn.getItemId(), txn.getTxnType(), txn.getQtyDelta(),
                txn.getUnitCost(), txn.getOccurredAt(), txn.getRecordedAt(), txn.getMemo());
    }
}
