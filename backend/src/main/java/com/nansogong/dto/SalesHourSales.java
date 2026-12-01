package com.nansogong.dto;

import java.math.BigDecimal;

/** SalesSummaryService.sumByHour 결과 한 줄: 한국 시간 hour 시(0 ~ 23)의 주문 수 · 매출 (매출 보기 HOUR 와 같은 기준) */
public record SalesHourSales(int hour, long orders, BigDecimal salesAmount) {}
