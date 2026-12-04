package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record SalesFundsPlanResponse(String source, LocalDate asOfDate, LocalDate through, int days,
        Instant fetchedAt, int includedAccounts, Settlements settlements, List<Expense> expenses,
        int undatedExpenses, BigDecimal monthSales, int receivedSalesDays, BigDecimal reserveAmount, BigDecimal parkingAmount,
        BigDecimal forecastSales, int missingForecastDays, Projection projection, Projection registeredProjection,
        List<Day> calendar, List<String> notices) {
    public record Settlement(LocalDate date, String channel, BigDecimal amount, long count) {}
    public record Settlements(BigDecimal todayAmount, long todayCount, BigDecimal weekAmount, long weekCount,
            long missingScheduleCount, BigDecimal overdueAmount, long overdueCount, List<Settlement> entries) {}
    public record Expense(Long expenseId, String category, BigDecimal amount, LocalDate paymentDate,
            String label, boolean needsPaymentDate, LocalDate suggestedDate) {}
    public record Day(LocalDate date, BigDecimal settlement, BigDecimal estimatedReceipt, BigDecimal expense,
            BigDecimal forecastSales, BigDecimal balance) {}
    public record Projection(String status, BigDecimal openingBalance, BigDecimal operatingMinimum,
            BigDecimal minimumBalance, LocalDate minimumDate, LocalDate firstShortfallDate,
            BigDecimal shortfall, BigDecimal surplus, BigDecimal closingBalance) {}
}
