package com.nansogong.dto;

import com.nansogong.model.PurchaseOrder;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseOrderStatus;
import com.nansogong.model.PurchasePaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** 발주 목록 한 줄. 줄별 수량은 상세(PurchaseOrderResponse)에서 본다 */
public record PurchaseOrderSummaryResponse(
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
        Instant createdAt
) {
    public static PurchaseOrderSummaryResponse of(PurchaseOrder order, String supplierName) {
        return new PurchaseOrderSummaryResponse(order.getId(), order.getSupplierId(), supplierName, order.getOrderMethod(),
                order.getStatus(), order.getPaymentStatus(), order.getSubtotal(), order.getShippingFee(), order.getTotalAmount(),
                order.getOrderedAt(), order.getExpectedArrival(), order.getExternalOrderRef(), order.getCreatedAt());
    }
}
