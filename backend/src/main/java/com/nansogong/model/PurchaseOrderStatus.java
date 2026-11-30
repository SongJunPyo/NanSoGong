package com.nansogong.model;

/**
 * 발주 상태 (purchase_order.status). 결제 상태(PurchasePaymentStatus)와 따로 본다.
 * 직접 발주는 REQUESTED 로 시작하고, 입고 확정에 따라 PARTIALLY_RECEIVED → RECEIVED 로 바뀐다.
 * READY_TO_SEND · ACCEPTED · SHIPPING · NEEDS_CHECK · CLOSED · CANCELED 는 연동 발주 · 정정 · 취소 기능에서 쓴다 (지금은 만들지 않음).
 */
public enum PurchaseOrderStatus {
    READY_TO_SEND, REQUESTED, ACCEPTED, SHIPPING, PARTIALLY_RECEIVED, NEEDS_CHECK, RECEIVED, CLOSED, CANCELED;

    /** 더 받을 수 없는 상태 (끝났거나 취소됨) */
    public boolean isFinished() {
        return this == RECEIVED || this == CLOSED || this == CANCELED;
    }
}
