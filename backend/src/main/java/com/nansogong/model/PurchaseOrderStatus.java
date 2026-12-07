package com.nansogong.model;

/**
 * 발주 상태 (purchase_order.status). 결제 상태(PurchasePaymentStatus)와 따로 본다.
 * 직접 발주는 REQUESTED 로 시작하고, 입고 확정에 따라 PARTIALLY_RECEIVED → RECEIVED 로 바뀐다.
 * 모든 품목이 끝났는데 하나라도 정리 · 거절됐으면 CLOSED, 발주 취소면 CANCELED (#244, PurchaseOrder.refreshStatus · cancel).
 * READY_TO_SEND 는 발주 추천안 승인(#400)이 만든다. 보내면(#408) 접수 ACCEPTED, 결과를 모르면 NEEDS_CHECK, 사장님이 "주문됐어요"로 확인하면 REQUESTED.
 * SHIPPING 은 배송 상태 갱신(#162 P6)에서 쓴다 (지금은 만들지 않음).
 */
public enum PurchaseOrderStatus {
    READY_TO_SEND, REQUESTED, ACCEPTED, SHIPPING, PARTIALLY_RECEIVED, NEEDS_CHECK, RECEIVED, CLOSED, CANCELED;

    /** 더 받을 수 없는 상태 (끝났거나 취소됨) */
    public boolean isFinished() {
        return this == RECEIVED || this == CLOSED || this == CANCELED;
    }
}
