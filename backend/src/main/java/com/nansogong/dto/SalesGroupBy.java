package com.nansogong.dto;

/**
 * 매출 추이를 묶는 단위 (GET /sales/summary?groupBy=).
 * HOUR: 주문 시각의 한국 시간 0 ~ 23시 (기간 전체를 시간대별로 합친다) · DAY: 영업일 · WEEK: 월요일 시작 주 · MONTH: 달
 */
public enum SalesGroupBy {
    HOUR, DAY, WEEK, MONTH
}
