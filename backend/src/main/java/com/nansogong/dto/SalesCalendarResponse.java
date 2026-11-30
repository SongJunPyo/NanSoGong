package com.nansogong.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

/**
 * 매출 캘린더 한 달 (UF-17 4단계). 그 달의 모든 날짜가 나온다.
 *
 * @param salesAmount 월 매출 (받은 날의 합). 받은 날이 하나도 없으면 null
 * @param days        1일부터 말일까지. 받지 못한 날은 금액 · 건수 · 누적이 null (화면의 '—')
 */
public record SalesCalendarResponse(
        YearMonth month,
        BigDecimal salesAmount,
        Long orderCount,
        List<Day> days,
        LocalDate receivedFrom,
        Instant syncedUntil,
        List<IntegrationConnectionResponse> connections
) {
    /** @param cumulativeSalesAmount 1일부터 그날까지 받은 날의 매출 합 */
    @Schema(name = "SalesCalendarDay")
    public record Day(LocalDate date, BigDecimal salesAmount, Long orderCount, BigDecimal cumulativeSalesAmount) {}
}
