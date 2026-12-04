package com.nansogong.service;

import com.nansogong.dto.ExpenseResponse;
import com.nansogong.dto.SalesCostResponse;
import com.nansogong.dto.SalesProfitResponse;
import com.nansogong.model.SalesProfitMissing;
import com.nansogong.model.SalesProfitStatus;
import com.nansogong.service.SalesCostCalculator.ExpenseLine;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 예상 이익 조회 (구현-5-5, UF-18 4 · 5단계, #174). 기준은 docs/rules/domain.md 예상 이익.
 * 매출액 · 재료 원가 · 운영 비용 · 원가율 · 총비용 · 비중은 원가율 · 비용 구성(SalesCostService.getCosts)을 그대로 쓰고 다시 계산하지 않는다.
 * 화면이 예상 이익과 비용 구성을 이 응답 하나로 보여 주게 해서, 두 API 를 따로 불러 다른 시점 값이 섞이지 않게 한다 (PR #190 리뷰).
 * 반영된 비용 내역은 같은 비용 원본(ExpenseService.getPeriod)을 같은 배분 기준(SalesCostCalculator.share)으로 건별로 보여 준다.
 * 두 조회를 한 트랜잭션(REPEATABLE_READ)으로 묶어 같은 스냅샷에서 읽는다 (안쪽 두 메서드는 이 트랜잭션에 합류한다).
 * 비용을 수정하면 저장한 결과 없이 조회할 때마다 다시 계산되므로 바로 반영된다.
 */
@Service
@RequiredArgsConstructor
public class SalesProfitService {

    /** 적용 기준 (UF-18 "반영된 항목 · 추정 가정과 적용 기준") */
    static final List<String> BASIS = List.of(
            "매출 · 재료 · 포장재 원가는 POS 판매 영업일 기준이며, 나중에 들어온 취소도 원래 판매일에서 뺍니다",
            "운영 비용은 비용 적용 기간에 날짜 수로 나눠 반영하며, 통장의 실제 출금일과 다를 수 있습니다",
            "재료 · 포장재 구매 대금은 운영 비용에 넣지 않고, 판매에 쓴 만큼만 재료 · 포장재 원가로 반영합니다",
            "예상 이익은 원 단위로 반올림한 매출액 · 재료 · 포장재 원가 · 운영 비용끼리 뺀 값입니다",
            "이익률은 예상 이익을 부가세 포함 매출액으로 나눈 값이며, 비용 입력이 모두 확인됐을 때만 보여 줍니다",
            "비용 내역의 건별 반영액은 건마다 반올림해서, 더하면 분류 합계와 1원쯤 다를 수 있습니다");

    /** 원가율 · 비용 구성의 추정 가정 뒤에 붙인다 */
    static final String PROFIT_ASSUMPTION = "예상 이익은 매출에서 추정 원가와 운영 비용을 뺀 추정값이며, 통장 입출금(순입출금)과 다릅니다";

    private final SalesCostService salesCostService;
    private final ExpenseService expenseService;   // 반영된 비용 내역 (같은 매출 · 비용 도메인)

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesProfitResponse getProfit(Long memberId, Long storeId, LocalDate from, LocalDate to) {
        SalesCostResponse cost = salesCostService.getCosts(memberId, storeId, from, to);   // 매장 권한 · 기간 검사 포함
        List<ExpenseResponse> expenses = expenseService.getPeriod(memberId, storeId, from, to).expenses();
        return toProfit(cost, expenses);
    }

    /**
     * 원가율 · 비용 구성 결과 + 비용 원본 → 예상 이익.
     * 판매 자료를 다 받지 못했거나 원가 미확인 판매가 있으면 (재료 원가 null) 예상 이익은 null.
     * 운영 비용 미확인은 금액을 막지 않고 상태 · 미확인 목록으로 알린다 (입력된 비용 기준).
     */
    static SalesProfitResponse toProfit(SalesCostResponse cost, List<ExpenseResponse> expenses) {
        SalesCostResponse.Material m = cost.material();

        List<SalesProfitMissing> missing = new ArrayList<>();
        if (!cost.salesFullyReceived()) {
            missing.add(SalesProfitMissing.SALES_NOT_RECEIVED);
        }
        if (m.missingItems().values().stream().mapToLong(Long::longValue).sum() > 0) {
            missing.add(SalesProfitMissing.MATERIAL_COST_UNCONFIRMED);
        }
        if (!cost.unconfirmed().isEmpty()) {
            missing.add(SalesProfitMissing.EXPENSE_UNCONFIRMED);
        }

        BigDecimal profit = cost.salesAmount() == null || m.amount() == null ? null
                : cost.salesAmount().subtract(m.amount()).subtract(cost.operatingCost());
        SalesProfitStatus status = profit == null ? SalesProfitStatus.UNAVAILABLE
                : missing.contains(SalesProfitMissing.EXPENSE_UNCONFIRMED) ? SalesProfitStatus.EXPENSES_UNCONFIRMED
                : SalesProfitStatus.CONFIRMED;

        // 이익률: 모두 확인된(CONFIRMED) 예상 이익만. 비용 미확인이면 실제보다 높게 보일 수 있어 null (#174)
        BigDecimal profitRate = status == SalesProfitStatus.CONFIRMED
                ? SalesCostCalculator.percent(profit, cost.salesAmount()) : null;

        return new SalesProfitResponse(cost.from(), cost.to(), cost.asOf(), profit, profitRate, status, List.copyOf(missing),
                cost.salesAmount(), cost.salesFullyReceived(), cost.receivedFrom(), cost.syncedUntil(),
                new SalesProfitResponse.Material(m.amount(), m.confirmedAmount(), m.share(), m.coverageRate(),
                        m.confirmedQuantity(), m.targetQuantity(), m.missingItems()),
                cost.operatingCost(),
                cost.costRate(),
                cost.totalCost(),
                cost.categories().stream()
                        .map(c -> new SalesProfitResponse.Category(c.category(), c.amount(), c.share(), c.confirmed()))
                        .toList(),
                appliedExpenses(expenses, cost.from(), cost.to()),
                cost.unconfirmed(),
                BASIS,
                Stream.concat(cost.assumptions().stream(), Stream.of(PROFIT_ASSUMPTION)).toList());
    }

    /** 비용 건별 이 기간 반영액. 분류 합계와 같은 배분식(SalesCostCalculator.share)을 쓰고 건마다 원 단위로 반올림한다 */
    private static List<SalesProfitResponse.Expense> appliedExpenses(List<ExpenseResponse> expenses, LocalDate from, LocalDate to) {
        return expenses.stream()
                .sorted(Comparator.comparing(ExpenseResponse::category)
                        .thenComparing(ExpenseResponse::periodStart)
                        .thenComparing(ExpenseResponse::expenseId))
                .map(e -> new SalesProfitResponse.Expense(e.expenseId(), e.category(), e.amount(), e.periodStart(),
                        e.periodEnd(), e.allocation(), e.source(), e.bankDate(), e.memo(),
                        SalesCostCalculator.share(new ExpenseLine(e.category(), e.amount(), e.periodStart(),
                                e.periodEnd(), e.allocation()), from, to).won()))
                .toList();
    }
}
