package com.nansogong.model;

/**
 * 결제 상태 (purchase_order.payment_status). 주문 상태와 별개다 (docs/rules/domain.md 주문 · 결제 · 입고 결과).
 * PAID 는 결제 완료를 확인했을 때만 쓴다. 직접 발주는 앱이 결제를 확인하지 않으므로 UNKNOWN 이다.
 */
public enum PurchasePaymentStatus {
    PENDING, PAID, FAILED, UNKNOWN, NOT_REQUIRED
}
