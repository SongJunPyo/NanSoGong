package com.nansogong.dto;

import com.nansogong.model.ExecutionStatus;
import com.nansogong.model.PurchaseOrder;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseOrderStatus;
import com.nansogong.model.PurchasePaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 발주 목록 한 줄. 줄별 수량은 상세(PurchaseOrderResponse)에서 본다.
 *
 * @param checkoutState 쇼핑몰 주문서 상태 (PurchaseCheckoutView.state). 주문서를 만든 쇼핑몰 발주(BROWSER · REQUESTED)만, 아니면 null
 * @param sendStatus    거래처로 보내기 실행 상태. 보내기 전 API 거래처 발주(API · READY_TO_SEND)만, 아니면 null
 */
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
        Instant createdAt,
        String checkoutState,
        ExecutionStatus sendStatus
) {
    /** 진행 칸(checkoutState · sendStatus) 없이 */
    public PurchaseOrderSummaryResponse(Long id, Long supplierId, String supplierName, PurchaseOrderChannel orderMethod,
                                        PurchaseOrderStatus status, PurchasePaymentStatus paymentStatus, BigDecimal subtotal,
                                        BigDecimal shippingFee, BigDecimal totalAmount, Instant orderedAt, LocalDate expectedArrival,
                                        String externalOrderRef, Instant createdAt) {
        this(id, supplierId, supplierName, orderMethod, status, paymentStatus, subtotal, shippingFee, totalAmount, orderedAt,
                expectedArrival, externalOrderRef, createdAt, null, null);
    }

    public PurchaseOrderSummaryResponse withProgress(String checkoutState, ExecutionStatus sendStatus) {
        return new PurchaseOrderSummaryResponse(id, supplierId, supplierName, orderMethod, status, paymentStatus, subtotal, shippingFee,
                totalAmount, orderedAt, expectedArrival, externalOrderRef, createdAt, checkoutState, sendStatus);
    }

    public static PurchaseOrderSummaryResponse of(PurchaseOrder order, String supplierName) {
        return new PurchaseOrderSummaryResponse(order.getId(), order.getSupplierId(), supplierName, order.getOrderMethod(),
                order.getStatus(), order.getPaymentStatus(), order.getSubtotal(), order.getShippingFee(), order.getTotalAmount(),
                order.getOrderedAt(), order.getExpectedArrival(), order.getExternalOrderRef(), order.getCreatedAt());
    }
}
