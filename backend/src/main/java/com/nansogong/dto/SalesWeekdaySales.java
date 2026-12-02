package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.DayOfWeek;

/**
 * SalesSummaryService.sumByWeekday 결과 한 줄: 기간 중 그 요일(받은 날만)의 주문 수 · 매출 합 (매출 보기와 같은 기준).
 * 기간에 그 요일이 여러 번 있으면 더한다. 받은 날이 없는 요일은 줄이 없다
 */
public record SalesWeekdaySales(DayOfWeek dayOfWeek, long orders, BigDecimal salesAmount) {}
