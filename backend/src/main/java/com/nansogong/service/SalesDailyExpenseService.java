package com.nansogong.service;

import com.nansogong.dto.ExpensePeriodResponse;
import com.nansogong.dto.ExpenseResponse;
import com.nansogong.dto.SalesDailyExpenseResponse;
import com.nansogong.service.SalesCostCalculator.ExpenseLine;
import com.nansogong.service.SalesCostCalculator.Fraction;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 재무 캘린더의 날짜별 운영 비용 (구현-5-2, #211).
 * 비용 원본은 ExpenseService.getPeriod (매장 권한 확인 포함), 배분은 원가율 · 예상 이익과 같은 SalesCostCalculator.share 를 날짜마다 쓴다.
 * 반올림: 날짜 칸 · 건별 몫은 각각 원 단위, 월 합계는 반올림 전 값의 합을 한 번 (docs/rules/domain.md 재무 캘린더 비용).
 */
@Service
@RequiredArgsConstructor
public class SalesDailyExpenseService {

    private static final Comparator<ExpenseResponse> ORDER = Comparator.comparing(ExpenseResponse::category)
            .thenComparing(ExpenseResponse::periodStart)
            .thenComparing(ExpenseResponse::expenseId);

    private final ExpenseService expenseService;   // 비용 원본 (같은 매출 · 비용 도메인)

    /** 바깥 트랜잭션이 격리 수준을 정하므로 getPeriod 와 같은 REPEATABLE_READ 로 연다 (금액 · 확인 상태가 같은 스냅샷). */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesDailyExpenseResponse getMonth(Long memberId, Long storeId, YearMonth month) {
        LocalDate first = month.atDay(1);
        LocalDate last = month.atEndOfMonth();
        ExpensePeriodResponse period = expenseService.getPeriod(memberId, storeId, first, last);
        List<ExpenseResponse> expenses = period.expenses().stream().sorted(ORDER).toList();

        List<SalesDailyExpenseResponse.Day> days = new ArrayList<>();
        Fraction monthTotal = Fraction.ZERO;
        for (LocalDate date = first; !date.isAfter(last); date = date.plusDays(1)) {
            Fraction dayTotal = Fraction.ZERO;
            List<SalesDailyExpenseResponse.Item> items = new ArrayList<>();
            for (ExpenseResponse e : expenses) {
                Fraction share = SalesCostCalculator.share(
                        new ExpenseLine(e.category(), e.amount(), e.periodStart(), e.periodEnd(), e.allocation()), date, date);
                if (share.numerator().signum() == 0) {   // 그날 몫이 없는 비용은 넣지 않는다
                    continue;
                }
                dayTotal = dayTotal.plus(share);
                items.add(new SalesDailyExpenseResponse.Item(e.expenseId(), e.category(), e.allocation(), e.amount(),
                        e.periodStart(), e.periodEnd(), e.memo(), share.won()));
            }
            monthTotal = monthTotal.plus(dayTotal);
            days.add(new SalesDailyExpenseResponse.Day(date, dayTotal.won(), List.copyOf(items)));
        }
        return new SalesDailyExpenseResponse(month, monthTotal.won(), List.copyOf(days), period.unconfirmed());
    }
}
