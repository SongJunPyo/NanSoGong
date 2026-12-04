package com.nansogong.model;

/**
 * 발주 줄 상태 (purchase_order_item.line_status). 직접 발주는 ORDERED 로 시작하고,
 * 도착 합계가 주문 수량에 닿으면 RECEIVED, 일부면 PARTIALLY_RECEIVED. 파손 · 오배송도 "도착"으로 센다.
 * CLOSED_REMAINING 은 안 온 수량 정리 · 발주 취소(#244)가 만든다 (남은 수량을 더 받지 않음).
 * ACCEPTED · REJECTED 는 승인 발주를 보낸 결과(#408)다: 거래처가 접수한 줄 ACCEPTED, 거절한 줄 REJECTED (입고 예정에서 빠짐).
 */
public enum PurchaseOrderLineStatus {
    ORDERED, ACCEPTED, REJECTED, PARTIALLY_RECEIVED, RECEIVED, CLOSED_REMAINING;

    /** 더 받을 수 없는 줄 */
    public boolean isFinished() {
        return this == RECEIVED || this == REJECTED || this == CLOSED_REMAINING;
    }
}
