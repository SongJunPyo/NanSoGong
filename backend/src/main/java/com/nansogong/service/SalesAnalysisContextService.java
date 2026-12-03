package com.nansogong.service;

import com.nansogong.dto.SalesAnalysisContextResponse;
import com.nansogong.dto.SalesAnalysisContextResponse.Daily;
import com.nansogong.dto.SalesAnalysisContextResponse.Period;
import com.nansogong.dto.SalesAnalysisContextResponse.Profit;
import com.nansogong.dto.SalesAnalysisContextResponse.ProfitChange;
import com.nansogong.dto.SalesAnalysisContextResponse.Sales;
import com.nansogong.dto.SalesAnalysisContextResponse.SalesChange;
import com.nansogong.dto.SalesAnalysisContextResponse.Unconfirmed;
import com.nansogong.dto.SalesAnalysisContextResponse.Weekday;
import com.nansogong.dto.SalesGroupBy;
import com.nansogong.dto.SalesProfitResponse;
import com.nansogong.dto.SalesSummaryResponse;
import com.nansogong.dto.SalesSummaryResponse.Change;
import com.nansogong.dto.SalesWeekdaySales;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.SalesAnalysisMissing;
import com.nansogong.model.SalesProfitMissing;
import com.nansogong.repository.ExpenseConfirmationRepository;
import com.nansogong.repository.ExpenseRepository;
import com.nansogong.repository.SalesOrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 매출 AI 원인 분석 · 운영 제안 맥락 (#247). 에이전트(AgentAnalysisService)가 작업 행의 매장 · 요청자 · 기간으로 부른다.
 * - 매출은 매출 보기(SalesSummaryService.getSummary), 원가 · 비용 · 예상 이익은 예상 이익(SalesProfitService.getProfit)을 그대로 쓴다.
 *   화면과 숫자가 같아야 해서 다시 계산하지 않는다
 * - 증감률 · 비율은 여기서 계산해 넣는다. Python 은 맥락에 있는 숫자만 문장에 쓴다
 * - 모두 한 트랜잭션(REPEATABLE_READ)에서 읽어 같은 시점의 값이 되게 한다 (안쪽 메서드는 이 트랜잭션에 합류한다)
 *
 * 자료 기준 시각(dataAsOf)은 "맥락 숫자를 바꿀 수 있는 자료가 마지막으로 바뀐 시각"이다:
 * 두 기간 판매 주문 · 줄의 updated_at (새 판매 · 늦은 취소 · 재고 차감 상태), 매장 비용의 updated_at (기간과 상관없이 매장 전체,
 * 기간 밖으로 옮긴 비용도 잡으려고), 비용 확인 시각, 그리고 기간 끝까지 아직 받지 못했으면 POS 마지막 동기화 시각.
 * 반영하지 못하는 것: 늘어난 취소의 재고 환원(재고 장부만 바뀐다), 비용 확인을 미확인으로 되돌린 것 (행이 지워지거나 시각이 비워진다).
 */
@Service
@RequiredArgsConstructor
public class SalesAnalysisContextService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final StoreService storeService;
    private final IntegrationService integrationService;          // 연동은 service 로만 부른다
    private final SalesSummaryService salesSummaryService;        // 매출 · 요일별 (같은 매출 도메인)
    private final SalesProfitService salesProfitService;          // 원가 · 비용 · 예상 이익 (같은 매출 · 비용 도메인)
    private final SalesOrderRepository salesOrderRepository;
    private final ExpenseRepository expenseRepository;
    private final ExpenseConfirmationRepository expenseConfirmationRepository;

    /**
     * 분석 맥락. 매장 권한(403) · 기간 검사(400, 매출 보기와 같은 규칙: 양 끝 포함 최대 366일, 비교 기간은 둘 다 또는 둘 다 생략)를 한다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesAnalysisContextResponse context(Long memberId, Long storeId, LocalDate from, LocalDate to,
                                                LocalDate compareFrom, LocalDate compareTo) {
        storeService.checkOwner(memberId, storeId);
        Instant readAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        SalesSummaryResponse summary = salesSummaryService.getSummary(memberId, storeId, from, to, SalesGroupBy.DAY,
                compareFrom, compareTo);   // 기간 검사 포함
        Instant changedAt = lastChangedAt(storeId, from, to, compareFrom, compareTo);
        boolean compared = compareFrom != null;

        SalesSummaryResponse compareSummary = compared ? salesSummaryService.getSummary(memberId, storeId,
                compareFrom, compareTo, SalesGroupBy.DAY, null, null) : null;
        SalesProfitResponse profit = salesProfitService.getProfit(memberId, storeId, from, to);
        SalesProfitResponse compareProfit = compared ? salesProfitService.getProfit(memberId, storeId, compareFrom, compareTo) : null;

        Period period = period(summary);
        Period comparePeriod = compared ? period(compareSummary) : null;

        List<SalesAnalysisMissing> missing = new ArrayList<>();
        addMissing(missing, period, profit, false);
        if (compared) {
            addMissing(missing, comparePeriod, compareProfit, true);
        }

        return new SalesAnalysisContextResponse(
                (changedAt == null ? readAt : changedAt).atZone(KST).toOffsetDateTime(),
                period,
                comparePeriod,
                sales(summary),
                compared ? sales(compareSummary) : null,
                compared ? new SalesChange(summary.comparison().salesAmount(), summary.comparison().orderCount(),
                        summary.comparison().averageOrderValue()) : null,
                weekdays(salesSummaryService.sumByWeekday(storeId, from, to),
                        compared ? salesSummaryService.sumByWeekday(storeId, compareFrom, compareTo) : null, compared),
                profit(profit),
                compared ? profit(compareProfit) : null,
                compared ? profitChange(profit, compareProfit) : null,
                List.copyOf(missing));
    }

    /**
     * 지금 자료 기준 시각 (결과의 오래됨 판단용, context 의 dataAsOf 와 같은 기준). 반영된 자료가 하나도 없으면 null
     * (부르는 쪽은 null 이면 오래되지 않은 것으로 본다). 매장 권한 · 기간 검사는 부르는 쪽이 한다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OffsetDateTime dataAsOf(Long storeId, LocalDate from, LocalDate to, LocalDate compareFrom, LocalDate compareTo) {
        Instant changedAt = lastChangedAt(storeId, from, to, compareFrom, compareTo);
        return changedAt == null ? null : changedAt.atZone(KST).toOffsetDateTime();
    }

    // ---- 자료 기준 시각 ----

    private Instant lastChangedAt(Long storeId, LocalDate from, LocalDate to, LocalDate compareFrom, LocalDate compareTo) {
        LocalDate lastEnd = compareTo != null && compareTo.isAfter(to) ? compareTo : to;
        return Stream.of(
                        salesOrderRepository.findLastChangedAt(storeId, from, to),
                        compareFrom == null ? null : salesOrderRepository.findLastChangedAt(storeId, compareFrom, compareTo),
                        expenseRepository.findLastChangedAt(storeId),
                        expenseConfirmationRepository.findLastConfirmedAt(storeId),
                        openSyncedUntil(storeId, lastEnd))
                .filter(Objects::nonNull)
                .map(t -> t.truncatedTo(ChronoUnit.MICROS))
                .max(Comparator.naturalOrder())
                .orElse(null);
    }

    /**
     * 기간 끝까지 아직 받지 못했으면 POS 마지막 동기화 시각 (동기화가 나아가면 받지 못한 날이 0 원인 날로 바뀔 수 있다).
     * 기간 끝까지 받았으면 null (그 뒤의 동기화는 이 기간 숫자를 바꾸지 않는다)
     */
    private Instant openSyncedUntil(Long storeId, LocalDate lastEnd) {
        Instant syncedUntil = SalesReceivedRange.syncedUntil(
                integrationService.getConnections(storeId, IntegrationProvider.TOSS_PLACE));
        if (syncedUntil == null || !LocalDate.ofInstant(syncedUntil, KST).isBefore(lastEnd)) {
            return null;
        }
        return syncedUntil;
    }

    // ---- 매출 ----

    private static Period period(SalesSummaryResponse summary) {
        List<LocalDate> notReceived = summary.trend().stream()
                .filter(b -> b.salesAmount() == null)
                .map(SalesSummaryResponse.Bucket::start)
                .toList();
        int days = summary.trend().size();
        return new Period(summary.from(), summary.to(), days, days - notReceived.size(), notReceived);
    }

    private static Sales sales(SalesSummaryResponse summary) {
        return new Sales(summary.totals(), summary.trend().stream()
                .map(b -> new Daily(b.start(), b.salesAmount(), b.orderCount()))
                .toList());
    }

    private static void addMissing(List<SalesAnalysisMissing> missing, Period period, SalesProfitResponse profit, boolean compare) {
        if (period.receivedDays() < period.days()) {
            missing.add(compare ? SalesAnalysisMissing.COMPARE_SALES_NOT_RECEIVED : SalesAnalysisMissing.SALES_NOT_RECEIVED);
        }
        if (profit.missing().contains(SalesProfitMissing.MATERIAL_COST_UNCONFIRMED)) {
            missing.add(compare ? SalesAnalysisMissing.COMPARE_MATERIAL_COST_UNCONFIRMED : SalesAnalysisMissing.MATERIAL_COST_UNCONFIRMED);
        }
        if (profit.missing().contains(SalesProfitMissing.EXPENSE_UNCONFIRMED)) {
            missing.add(compare ? SalesAnalysisMissing.COMPARE_EXPENSE_UNCONFIRMED : SalesAnalysisMissing.EXPENSE_UNCONFIRMED);
        }
    }

    /** 요일별 하루 평균 (월 → 일). 두 기간 중 한쪽이라도 받은 날이 있는 요일만 */
    private static List<Weekday> weekdays(List<SalesWeekdaySales> current, List<SalesWeekdaySales> previous, boolean compared) {
        Map<DayOfWeek, SalesWeekdaySales> now = byDay(current);
        Map<DayOfWeek, SalesWeekdaySales> before = byDay(previous);
        Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        days.addAll(now.keySet());
        days.addAll(before.keySet());

        List<Weekday> result = new ArrayList<>();
        for (DayOfWeek day : days) {   // EnumSet 은 월 → 일 순서
            SalesWeekdaySales n = now.get(day);
            SalesWeekdaySales b = before.get(day);
            BigDecimal sales = averageSales(n);
            BigDecimal orders = averageOrders(n);
            BigDecimal compareSales = averageSales(b);
            BigDecimal compareOrders = averageOrders(b);
            result.add(new Weekday(day, n == null ? 0 : n.days(), sales, orders,
                    compared ? (b == null ? 0 : b.days()) : null,
                    compareSales, compareOrders,
                    compared ? change(sales, compareSales) : null,
                    compared ? change(orders, compareOrders) : null));
        }
        return result;
    }

    private static Map<DayOfWeek, SalesWeekdaySales> byDay(List<SalesWeekdaySales> rows) {
        if (rows == null) {
            return new EnumMap<>(DayOfWeek.class);
        }
        return rows.stream().collect(Collectors.toMap(SalesWeekdaySales::dayOfWeek, Function.identity(),
                (a, b) -> a, () -> new EnumMap<>(DayOfWeek.class)));
    }

    private static BigDecimal averageSales(SalesWeekdaySales row) {
        return row == null || row.days() == 0 ? null
                : row.salesAmount().divide(BigDecimal.valueOf(row.days()), 0, RoundingMode.HALF_UP);
    }

    private static BigDecimal averageOrders(SalesWeekdaySales row) {
        return row == null || row.days() == 0 ? null
                : BigDecimal.valueOf(row.orders()).divide(BigDecimal.valueOf(row.days()), 2, RoundingMode.HALF_UP);
    }

    // ---- 원가 · 비용 · 예상 이익 ----

    private static Profit profit(SalesProfitResponse p) {
        return new Profit(p.status(), p.missing(), p.salesAmount(), p.expectedProfit(), p.profitRate(), p.costRate(),
                p.material(), p.operatingCost(), p.totalCost(), p.categories(),
                p.unconfirmed().stream().map(u -> new Unconfirmed(u.month(), u.category())).toList(),
                p.assumptions());
    }

    private static ProfitChange profitChange(SalesProfitResponse now, SalesProfitResponse before) {
        Change profit = change(now.expectedProfit(), before.expectedProfit());
        // 비교 쪽이 손실(음수)이면 증감률의 부호가 뒤집혀 읽혀서 금액만 준다
        if (before.expectedProfit() != null && before.expectedProfit().signum() < 0) {
            profit = new Change(profit.amount(), null);
        }
        return new ProfitChange(profit,
                change(now.material().amount(), before.material().amount()),
                change(now.operatingCost(), before.operatingCost()),
                point(now.costRate(), before.costRate()),
                point(now.profitRate(), before.profitRate()));
    }

    // ---- 계산 (매출 집계 8 과 같은 규칙) ----

    /** 증감액 = 기준 − 비교, 증감률 = 증감액 ÷ 비교 × 100 (소수 첫째 자리). 비교가 0 이거나 어느 한쪽이 없으면 null */
    static Change change(BigDecimal now, BigDecimal before) {
        if (now == null || before == null) {
            return new Change(null, null);
        }
        BigDecimal amount = now.subtract(before);
        BigDecimal rate = before.signum() == 0 ? null : amount.multiply(HUNDRED).divide(before, 1, RoundingMode.HALF_UP);
        return new Change(amount, rate);
    }

    /** 비율 차이 (%p). 어느 한쪽이 없으면 null */
    static BigDecimal point(BigDecimal now, BigDecimal before) {
        return now == null || before == null ? null : now.subtract(before);
    }
}
