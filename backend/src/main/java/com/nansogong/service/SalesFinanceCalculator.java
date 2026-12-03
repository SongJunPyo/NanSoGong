package com.nansogong.service;

import com.nansogong.dto.SalesFinanceGuidanceResponse.Point;
import com.nansogong.dto.SalesFinanceGuidanceResponse.Projection;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** 독립 데모 시나리오만 계산한다. 거래 누락을 실제 0원으로 채우지 않는다. */
public final class SalesFinanceCalculator {
    private SalesFinanceCalculator() {}

    public record Entry(LocalDate date, BigDecimal settlement, BigDecimal expense) {}
    public record Scenario(String source, LocalDate asOfDate, int days, BigDecimal openingBalance,
            BigDecimal operatingMinimum, List<Entry> entries) {}

    public static Projection calculate(Scenario scenario, LocalDate asOfDate, int days) {
        if (!complete(scenario, asOfDate, days)) return unavailable();
        BigDecimal balance = scenario.openingBalance();
        BigDecimal minimum = balance;
        BigDecimal settlements = BigDecimal.ZERO;
        BigDecimal expenses = BigDecimal.ZERO;
        LocalDate minimumDate = scenario.asOfDate();
        LocalDate firstShortfall = balance.compareTo(scenario.operatingMinimum()) < 0 ? minimumDate : null;
        List<Point> points = new ArrayList<>();
        points.add(new Point(scenario.asOfDate(), BigDecimal.ZERO, BigDecimal.ZERO, balance));
        for (Entry entry : scenario.entries()) {
            settlements = settlements.add(entry.settlement());
            expenses = expenses.add(entry.expense());
            balance = balance.add(entry.settlement()).subtract(entry.expense());
            points.add(new Point(entry.date(), entry.settlement(), entry.expense(), balance));
            if (balance.compareTo(minimum) < 0) { minimum = balance; minimumDate = entry.date(); }
            if (firstShortfall == null && balance.compareTo(scenario.operatingMinimum()) < 0) firstShortfall = entry.date();
        }
        return new Projection("AVAILABLE", scenario.openingBalance(), scenario.operatingMinimum(), settlements, expenses,
                balance, minimum, minimumDate, firstShortfall, scenario.operatingMinimum().subtract(minimum).max(BigDecimal.ZERO),
                minimum.subtract(scenario.operatingMinimum()).max(BigDecimal.ZERO), List.copyOf(points));
    }

    private static boolean complete(Scenario s, LocalDate asOfDate, int days) {
        if (s == null || !"DEMO".equals(s.source()) || asOfDate == null || !asOfDate.equals(s.asOfDate())
                || (days != 7 && days != 30) || s.days() != days
                || s.openingBalance() == null || s.operatingMinimum() == null || s.operatingMinimum().signum() < 0
                || s.entries() == null || s.entries().size() != s.days()) return false;
        for (int i = 0; i < s.days(); i++) {
            Entry entry = s.entries().get(i);
            if (entry == null || !s.asOfDate().plusDays(i + 1L).equals(entry.date()) || entry.settlement() == null
                    || entry.expense() == null || entry.settlement().signum() < 0 || entry.expense().signum() < 0) return false;
        }
        return true;
    }

    private static Projection unavailable() {
        return new Projection("UNAVAILABLE", null, null, null, null, null, null, null, null, null, null, List.of());
    }
}
