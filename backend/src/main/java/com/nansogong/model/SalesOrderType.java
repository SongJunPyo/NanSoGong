package com.nansogong.model;

/** 주문 유형 (sales_order.order_type). POS가 주지 않으면 UNKNOWN */
public enum SalesOrderType {
    DINE_IN, TAKEOUT, DELIVERY, UNKNOWN
}
