package com.nansogong.dto;

import com.nansogong.model.ItemUnit;
import com.nansogong.model.PurchaseOrder;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseOrderItem;
import com.nansogong.model.PurchaseOrderLineStatus;
import com.nansogong.model.PurchaseOrderStatus;
import com.nansogong.model.PurchasePaymentStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 발주 상세: 발주 정보 + 줄마다 주문 · 도착 · 정상 · 남은 수량 (구매 단위). 결제 금액 · 시각은 결제 확인 뒤만, checkout = 쇼핑몰 주문서 (#408, 없으면 null) */
public record PurchaseOrderResponse(
        Long id,
        Long supplierId,
        String supplierName,
        PurchaseOrderChannel orderMethod,
        PurchaseOrderStatus status,
        PurchasePaymentStatus paymentStatus,
        BigDecimal subtotal,
        BigDecimal shippingFee,
        BigDecimal totalAmount,
        Instant orderedAt,
        LocalDate expectedArrival,
        String externalOrderRef,
        Instant createdAt,
        List<Line> lines,
        BigDecimal paidAmount,
        Instant paidAt,
        PurchaseCheckoutView checkout
) {
    public static PurchaseOrderResponse of(PurchaseOrder order, String supplierName, List<Line> lines) {
        return new PurchaseOrderResponse(order.getId(), order.getSupplierId(), supplierName, order.getOrderMethod(),
                order.getStatus(), order.getPaymentStatus(), order.getSubtotal(), order.getShippingFee(), order.getTotalAmount(),
                order.getOrderedAt(), order.getExpectedArrival(), order.getExternalOrderRef(), order.getCreatedAt(), lines,
                order.getPaidAmount(), order.getPaidAt(), null);
    }

    /** 쇼핑몰 주문서를 붙인 사본 (#408, 발주 상세 · 주문서 API 응답) */
    public PurchaseOrderResponse withCheckout(PurchaseCheckoutView view) {
        return new PurchaseOrderResponse(id, supplierId, supplierName, orderMethod, status, paymentStatus, subtotal, shippingFee, totalAmount,
                orderedAt, expectedArrival, externalOrderRef, createdAt, lines, paidAmount, paidAt, view);
    }

    /**
     * @param unit         품목의 관리 단위 (재고에 더할 때 단위)
     * @param arrivedQty   지금까지 도착 합 (정상 + 파손 + 오배송)
     * @param remainingQty 더 받을 수 있는 수량 = 주문 − 도착 합. 닫힌 줄(CLOSED_REMAINING) · 거절된 줄은 0
     * @param closedAt     잔량을 닫은 시각 (닫지 않았으면 null)
     * @param closeReason  잔량을 닫은 이유 (발주 취소면 "발주 취소…")
     */
    @Schema(name = "PurchaseOrderLine")
    public record Line(
            Long id,
            Long itemId,
            String itemName,
            ItemUnit unit,
            String productName,
            String productRef,
            String purchaseUnit,
            BigDecimal quantity,
            BigDecimal unitsPerOrder,
            BigDecimal unitPrice,
            PurchaseOrderLineStatus lineStatus,
            BigDecimal arrivedQty,
            BigDecimal normalQty,
            BigDecimal damagedQty,
            BigDecimal wrongQty,
            BigDecimal remainingQty,
            Instant closedAt,
            String closeReason
    ) {
        public static Line of(PurchaseOrderItem line, InventoryItemResponse item, BigDecimal arrivedQty, BigDecimal normalQty,
                              BigDecimal damagedQty, BigDecimal wrongQty) {
            return new Line(line.getId(), line.getItemId(), item == null ? null : item.name(), item == null ? null : item.unit(),
                    line.getProductName(), line.getProductRef(), line.getPurchaseUnit(), line.getQuantity(),
                    line.getUnitsPerOrder(), line.getUnitPrice(), line.getLineStatus(), arrivedQty, normalQty, damagedQty,
                    wrongQty, remaining(line, arrivedQty), line.getClosedAt(), line.getCloseReason());
        }

        /** 더 받을 수 있는 수량. 정리(CLOSED_REMAINING) · 거절된 품목은 0. 입고 확정 응답도 같은 규칙을 쓴다 */
        public static BigDecimal remaining(PurchaseOrderItem line, BigDecimal arrivedQty) {
            if (line.getLineStatus() == PurchaseOrderLineStatus.CLOSED_REMAINING || line.getLineStatus() == PurchaseOrderLineStatus.REJECTED) {
                return BigDecimal.ZERO;
            }
            return line.getQuantity().subtract(arrivedQty);
        }
    }
}
