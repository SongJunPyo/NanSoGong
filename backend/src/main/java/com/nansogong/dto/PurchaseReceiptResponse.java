package com.nansogong.dto;

import com.nansogong.model.ItemUnit;
import com.nansogong.model.PurchaseOrderLineStatus;
import com.nansogong.model.PurchaseOrderStatus;
import com.nansogong.model.PurchaseReceiptItem;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 입고 확정 결과: 줄마다 저장한 입고 확인과 재고에 더한 양 + 발주 상태.
 * 같은 Idempotency-Key 로 다시 보내면 처음 저장한 입고 확인으로 같은 모양을 돌려준다 (replayed = true).
 * 이때 lineStatus · remainingQty · status 는 지금 값이다 (그 뒤에 다른 입고가 있었으면 처음과 다를 수 있다).
 */
public record PurchaseReceiptResponse(
        Long purchaseOrderId,
        PurchaseOrderStatus status,
        boolean replayed,
        List<Line> lines
) {
    /**
     * @param stockQty 재고에 더한 양 (관리 단위) = normalQty × unitsPerOrder. 정상 수량이 0 이면 0 (장부 기록 없음)
     */
    @Schema(name = "PurchaseReceiptResultLine")
    public record Line(
            Long receiptItemId,
            Long purchaseOrderItemId,
            Long itemId,
            BigDecimal arrivedQty,
            BigDecimal normalQty,
            BigDecimal damagedQty,
            BigDecimal wrongQty,
            Instant arrivedAt,
            LocalDate expiryDate,
            Instant confirmedAt,
            BigDecimal stockQty,
            ItemUnit unit,
            PurchaseOrderLineStatus lineStatus,
            BigDecimal remainingQty
    ) {
        public static Line of(PurchaseReceiptItem receipt, Long itemId, BigDecimal stockQty, ItemUnit unit,
                              PurchaseOrderLineStatus lineStatus, BigDecimal remainingQty) {
            return new Line(receipt.getId(), receipt.getPurchaseOrderItemId(), itemId, receipt.getArrivedQty(),
                    receipt.getNormalQty(), receipt.getDamagedQty(), receipt.getWrongQty(), receipt.getArrivedAt(),
                    receipt.getExpiryDate(), receipt.getConfirmedAt(), stockQty, unit, lineStatus, remainingQty);
        }
    }
}
