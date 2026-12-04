package com.nansogong.service;

import com.nansogong.dto.*;
import com.nansogong.dto.SalesFundsPlanResponse.*;
import com.nansogong.model.ExpenseAllocation;
import com.nansogong.exception.SalesFundsPlanException;
import com.nansogong.repository.BankAccountRepository;
import com.nansogong.repository.SalesFundsPlanRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

/** 저장 정산·미결제 비용·저장 매출 예측을 조합한다. 은행 잔액을 추정하거나 거래를 생성하지 않는다. */
@Service
@RequiredArgsConstructor
public class SalesFundsPlanService {
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private final StoreService stores;
    private final ExpenseService expenses;
    private final SalesSummaryService sales;
    private final SalesForecastService forecasts;
    private final BankAccountRepository accounts;
    private final SalesFundsPlanRepository records;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesFundsPlanResponse get(Long memberId, Long storeId, SalesFundsPlanRequest request) {
        stores.checkOwner(memberId, storeId);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        LocalDate to = today.plusDays(request.days() - 1L);
        LocalDate lastInput = today.plusDays(29);
        Map<Long, LocalDate> dates = new HashMap<>();
        for (var input : request.expenseDates()) {
            checkDate(input.paymentDate(), today, lastInput);
            if (dates.put(input.expenseId(), input.paymentDate()) != null) invalid("같은 지출의 결제일은 한 번만 입력해 주세요");
        }
        var expenseData = expenses.getPeriod(memberId, storeId, today, lastInput);
        boolean costsUnconfirmed = expenseData.unconfirmed().stream()
                .anyMatch(check -> !check.month().isAfter(to.withDayOfMonth(1)));
        Set<Long> allowed = new HashSet<>();
        List<Expense> expenseRows = new ArrayList<>();
        Map<LocalDate, BigDecimal> out = new HashMap<>();
        int undated = 0;
        for (var expense : records.unpaidExpenses(storeId, lastInput)) {
            // 은행 거래에 연결된 비용은 조회에서 제외한다.
            allowed.add(expense.expenseId());
            LocalDate day = dates.get(expense.expenseId());
            if (day == null && expense.periodStart().isAfter(to)) continue;
            if (day != null && day.isBefore(today)) continue;
            if (day == null) undated++;
            expenseRows.add(new Expense(expense.expenseId(), expense.category(), expense.amount(), day,
                    expense.memo(), day == null, expense.allocation() == ExpenseAllocation.ON_DATE && !expense.periodStart().isBefore(today) ? expense.periodStart() : null));
            if (day != null && !day.isAfter(to)) out.merge(day, expense.amount(), BigDecimal::add);
        }
        if (!allowed.containsAll(dates.keySet())) invalid("이 매장의 미결제 지출에서 결제일을 선택해 주세요");
        for (var extra : request.additionalExpenses()) {
            checkDate(extra.date(), today, lastInput);
            expenseRows.add(new Expense(null, "PLANNED", extra.amount(), extra.date(), extra.label(), false, null));
            if (!extra.date().isAfter(to)) out.merge(extra.date(), extra.amount(), BigDecimal::add);
        }
        List<Settlement> settlements = records.settlements(storeId, today, to);
        Map<LocalDate, BigDecimal> in = new HashMap<>();
        for (var row : settlements) in.merge(row.date(), row.amount(), BigDecimal::add);
        LocalDate sunday = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY));
        var todayRows = settlements.stream().filter(r -> r.date().equals(today)).toList();
        var weekRows = settlements.stream().filter(r -> !r.date().isAfter(sunday)).toList();
        long missingSchedules = records.missingSchedules(storeId, today.minusDays(30));
        List<Settlement> overdue = records.settlements(storeId, null, today.minusDays(1));
        List<Settlement> allSettlements = new ArrayList<>(overdue);
        allSettlements.addAll(settlements);
        var receiptSummary = new Settlements(sumSettlements(todayRows), count(todayRows), sumSettlements(weekRows),
                count(weekRows), missingSchedules, sumSettlements(overdue), count(overdue), List.copyOf(allSettlements));

        var summary = sales.getSummary(memberId, storeId, today.withDayOfMonth(1), today, SalesGroupBy.DAY, null, null);
        BigDecimal monthSales = summary.totals().salesAmount();
        int receivedSalesDays = (int) summary.trend().stream().filter(day -> day.salesAmount() != null).count();
        boolean completeMonthSales = monthSales != null && receivedSalesDays == today.getDayOfMonth();
        BigDecimal reserve = !completeMonthSales || request.reservePercentage() == null ? null
                : monthSales.multiply(request.reservePercentage()).divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP);
        BigDecimal forecastSales = null;
        Map<LocalDate, BigDecimal> predicted = new HashMap<>();
        Map<LocalDate, BigDecimal> estimated = new HashMap<>();
        int missingForecast = 0;
        // 이미 주문이 저장된 날과 오늘은 매출 예측을 입금 예정에 중복 반영하지 않는다.
        if (request.depositDelayDays() != null && request.receiptPercentage().signum() > 0
                && request.depositDelayDays() < request.days() - 1) {
            var forecast = forecasts.get(memberId, storeId, today.plusDays(1), to);
            forecastSales = forecast.totals().forecastAmount();
            for (var day : forecast.forecast()) if (day.amount() != null) predicted.put(day.date(), day.amount());
            Set<LocalDate> alreadySold = new HashSet<>(records.recordedSalesDays(storeId, today.plusDays(1), to));
            for (LocalDate date = today.plusDays(1); !date.plusDays(request.depositDelayDays()).isAfter(to); date = date.plusDays(1)) {
                if (alreadySold.contains(date)) continue;
                BigDecimal amount = predicted.get(date);
                if (amount == null) { missingForecast++; continue; }
                estimated.merge(date.plusDays(request.depositDelayDays()), amount.multiply(request.receiptPercentage())
                        .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP), BigDecimal::add);
            }
        }
        List<Day> calendar = new ArrayList<>();
        BigDecimal balance = request.openingBalance();
        List<Day> baseDays = new ArrayList<>();
        BigDecimal baseBalance = request.openingBalance();
        for (LocalDate date = today; !date.isAfter(to); date = date.plusDays(1)) {
            BigDecimal receipt = in.getOrDefault(date, ZERO), estimate = estimated.getOrDefault(date, ZERO), expense = out.getOrDefault(date, ZERO);
            if (baseBalance != null) baseBalance = baseBalance.add(receipt).subtract(expense);
            if (balance != null) balance = balance.add(receipt).add(estimate).subtract(expense);
            baseDays.add(new Day(date, receipt, ZERO, expense, predicted.get(date), baseBalance));
            calendar.add(new Day(date, receipt, missingForecast > 0 ? null : estimate, expense, predicted.get(date),
                    missingForecast > 0 ? null : balance));
        }
        List<String> notices = new ArrayList<>();
        notices.add("입력한 현재 잔액에 아직 입금되지 않은 정산과 등록된 지출을 반영했어요. 실시간 은행 잔액은 아니에요.");
        if (undated > 0) notices.add("결제일이 없는 비용 " + undated + "건은 날짜를 정하면 계산에 반영돼요.");
        if (!overdue.isEmpty()) notices.add("입금 예정일이 지난 정산 " + count(overdue) + "건이 있어요. 입금일 확인 전에는 예상 잔액에 더하지 않았어요.");
        if (!completeMonthSales) notices.add("이번 달 매출 자료가 아직 다 들어오지 않아 예비 자금과 보관 가능액을 확정하지 않았어요.");
        if (missingSchedules > 0) notices.add("입금일·금액이 아직 정해지지 않은 결제 " + missingSchedules + "건은 예정액에서 제외했어요.");
        if (request.depositDelayDays() != null) notices.add("내일 이후 예상 매출의 " + request.receiptPercentage().stripTrailingZeros().toPlainString()
                + "%가 " + request.depositDelayDays() + "일 뒤 입금된다고 가정해요. 영업일·휴일·수수료는 직접 입력한 조건에 따르며 실제 입금과 다를 수 있어요.");
        if (missingForecast > 0) notices.add("입금 계산에 필요한 매출 예측 " + missingForecast + "일이 없어 예상 잔액을 확정하지 않았어요. 등록 내역만으로도 계산할 수 있어요.");
        if (costsUnconfirmed) notices.add("아직 확인하지 않은 비용이 있어요. 빠진 지출이 있는지 확인해 주세요.");
        int included = accounts.findByStoreIdAndIncludedTrue(storeId).size();
        if (included == 0) notices.add("자금 캘린더에 포함할 정산 계좌를 선택해 주세요.");
        Projection projection = missingForecast > 0 ? unavailable("FORECAST_INCOMPLETE", request) : project(request, calendar);
        BigDecimal parking = reserve == null || projection.surplus() == null || undated > 0 || costsUnconfirmed
                ? null : projection.surplus().subtract(reserve).max(ZERO);
        return new SalesFundsPlanResponse("STORE_RECORDS", today, to, request.days(), Instant.now(), included,
                receiptSummary, List.copyOf(expenseRows), undated, monthSales, receivedSalesDays, reserve,
                parking,
                forecastSales, missingForecast,
                projection,
                project(request, baseDays), List.copyOf(calendar), List.copyOf(notices));
    }

    private static Projection project(SalesFundsPlanRequest r, List<Day> days) {
        if (r.openingBalance() == null) return unavailable("NEEDS_BALANCE", r);
        BigDecimal min = r.openingBalance();
        LocalDate minDate = days.getFirst().date();
        LocalDate first = min.compareTo(r.operatingMinimum()) < 0 ? minDate : null;
        for (var day : days) {
            if (day.balance().compareTo(min) < 0) { min = day.balance(); minDate = day.date(); }
            if (first == null && day.balance().compareTo(r.operatingMinimum()) < 0) first = day.date();
        }
        return new Projection("AVAILABLE", r.openingBalance(), r.operatingMinimum(), min, minDate, first,
                r.operatingMinimum().subtract(min).max(ZERO), min.subtract(r.operatingMinimum()).max(ZERO), days.getLast().balance());
    }

    private static Projection unavailable(String status, SalesFundsPlanRequest r) {
        return new Projection(status, r.openingBalance(), r.operatingMinimum(), null, null, null, null, null, null);
    }
    private static BigDecimal sumSettlements(List<Settlement> rows) {
        return rows.isEmpty() ? null : rows.stream().map(Settlement::amount).reduce(ZERO, BigDecimal::add);
    }
    private static long count(List<Settlement> rows) { return rows.stream().mapToLong(Settlement::count).sum(); }
    private static void checkDate(LocalDate day, LocalDate from, LocalDate to) {
        if (day.isBefore(from) || day.isAfter(to)) invalid("결제 예정일은 오늘부터 30일 안으로 입력해 주세요");
    }
    private static void invalid(String message) { throw new SalesFundsPlanException(message); }
}
