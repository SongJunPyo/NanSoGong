package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record SalesFinanceGuidanceResponse(
        String source, String method, LocalDate asOfDate, int days, String purpose, String prerequisite,
        Projection projection, List<Candidate> candidates, String candidateReason, List<String> notices) {

    public record Point(LocalDate date, BigDecimal settlement, BigDecimal expense, BigDecimal balance) {}

    public record Projection(String status, BigDecimal openingBalance, BigDecimal operatingMinimum,
            BigDecimal settlementTotal, BigDecimal expenseTotal, BigDecimal closingBalance,
            BigDecimal minimumBalance, LocalDate minimumDate, LocalDate firstShortfallDate,
            BigDecimal shortfall, BigDecimal surplus, List<Point> points) {}

    public record Evidence(LocalDate neededOn, LocalDate minimumOn, BigDecimal shortfall,
            BigDecimal operatingMinimum, String purpose) {}

    public record Candidate(String productId, String name, String purpose, String summary,
            Evidence evidence, List<String> unverifiedConditions, String sourceUrl, LocalDate checkedOn) {}
}
