package com.nansogong.model;

/**
 * 거래처 주문 방식 (supplier.order_channel) · 실제 주문에 쓴 방식 (purchase_order.order_method). 두 칸의 값이 같다.
 * API 연동 API / BROWSER 브라우저 자동 주문 / MANUAL 사장님 직접 주문
 */
public enum PurchaseOrderChannel {
    API, BROWSER, MANUAL
}
