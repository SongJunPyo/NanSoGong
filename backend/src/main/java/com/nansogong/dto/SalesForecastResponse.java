package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 저장된 메뉴별 수량을 현재 판매가로 환산한 값이다. 없는 메뉴·날짜는 null이며 월말까지 외삽하지 않는다. */
public record SalesForecastResponse(
        Long storeId, LocalDate from, LocalDate to, LocalDate today, Instant asOf,
        LocalDate actualThrough, String status, Instant priceAsOf, List<String> modelVersions,
        List<Day> actual, List<Day> forecast, Totals totals, Coverage coverage,
        List<String> limitations, List<String> assumptions
) {
    /** amount는 해당 날 전체가 확보됐을 때만 준다. receivedAmount는 확보된 부분만의 합이다. */
    public record Day(LocalDate date, BigDecimal amount, BigDecimal receivedAmount,
                      int expectedMenus, int receivedMenus, List<Long> missingMenuIds,
                      Instant oldestDataAsOf, Instant latestDataAsOf, Long dataAgeDays) {}

    public record Totals(BigDecimal actualAmount, BigDecimal forecastAmount, BigDecimal total,
                         BigDecimal receivedActualAmount, BigDecimal receivedForecastAmount) {}

    public record Coverage(int actualDays, int receivedActualDays, int forecastDays, int completeForecastDays,
                           int expectedMenus, LocalDate availableForecastFrom, LocalDate availableForecastTo) {}
}
