package com.nansogong.service;

import com.nansogong.dto.ExpenseConfirmationResponse;
import com.nansogong.dto.ExpenseResponse;
import com.nansogong.dto.SalesCostResponse;
import com.nansogong.dto.SalesProfitResponse;
import com.nansogong.model.ExpenseAllocation;
import com.nansogong.model.ExpenseCategory;
import com.nansogong.model.ExpenseSource;
import com.nansogong.model.ExpenseStatus;
import com.nansogong.model.SalesCostMissingReason;
import com.nansogong.model.SalesProfitMissing;
import com.nansogong.model.SalesProfitStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 예상 이익 판정 · 계산 (구현-5-5, #174). 원가율 · 비용 구성 결과만 받아 계산하므로 DB 없이 확인한다. */
class SalesProfitServiceTest {

    static final LocalDate FROM = LocalDate.of(2026, 11, 1);
    static final LocalDate TO = LocalDate.of(2026, 11, 30);
    static final ExpenseConfirmationResponse FEE_UNCONFIRMED = ExpenseConfirmationResponse.unconfirmed(FROM, ExpenseCategory.FEE);

    @Test
    void 모두_확인되면_반올림한_값끼리_빼서_CONFIRMED() {
        SalesProfitResponse r = SalesProfitService.toProfit(cost("15000", true, "2850", 0, "25000", List.of()), List.of());

        assertThat(r.expectedProfit()).isEqualByComparingTo("-12850");   // 15,000 − 2,850 − 25,000 (손실도 그대로)
        assertThat(r.profitRate()).isEqualByComparingTo("-85.7");        // −12,850 ÷ 15,000 = −85.66… (손실은 음수 %)
        assertThat(r.status()).isEqualTo(SalesProfitStatus.CONFIRMED);
        assertThat(r.missing()).isEmpty();
        assertThat(r.categories()).hasSize(5);
        assertThat(r.basis()).isEqualTo(SalesProfitService.BASIS);
        assertThat(r.assumptions()).endsWith(SalesProfitService.PROFIT_ASSUMPTION);
    }

    @Test
    void 매출_원가_비용이_모두_0이면_예상_이익은_null이_아니라_0() {
        SalesProfitResponse r = SalesProfitService.toProfit(cost("0", true, "0", 0, "0", List.of()), List.of());

        assertThat(r.expectedProfit()).isEqualByComparingTo("0");
        assertThat(r.profitRate()).isNull();                              // 매출 0 이면 나눌 수 없다
        assertThat(r.status()).isEqualTo(SalesProfitStatus.CONFIRMED);
    }

    @Test
    void 이익률은_부가세_포함_매출로_나누고_소수_첫째_자리로_반올림() {
        SalesProfitResponse r = SalesProfitService.toProfit(cost("30000", true, "9000", 0, "10001", List.of()), List.of());

        assertThat(r.expectedProfit()).isEqualByComparingTo("10999");
        assertThat(r.profitRate()).isEqualByComparingTo("36.7");         // 10,999 ÷ 30,000 = 36.663…
    }

    @Test
    void 비용_미확인은_금액을_주고_EXPENSES_UNCONFIRMED() {
        SalesProfitResponse r = SalesProfitService.toProfit(cost("100000", true, "30000", 0, "20000", List.of(FEE_UNCONFIRMED)), List.of());

        assertThat(r.expectedProfit()).isEqualByComparingTo("50000");
        assertThat(r.profitRate()).isNull();                              // 비용 미확인이면 이익률은 주지 않는다
        assertThat(r.status()).isEqualTo(SalesProfitStatus.EXPENSES_UNCONFIRMED);
        assertThat(r.missing()).containsExactly(SalesProfitMissing.EXPENSE_UNCONFIRMED);
        assertThat(r.unconfirmed()).containsExactly(FEE_UNCONFIRMED);
    }

    @Test
    void 원가_미확인_판매가_있으면_null이고_사유를_준다() {
        SalesProfitResponse r = SalesProfitService.toProfit(cost("100000", true, null, 1, "20000", List.of(FEE_UNCONFIRMED)), List.of());

        assertThat(r.expectedProfit()).isNull();
        assertThat(r.profitRate()).isNull();
        assertThat(r.status()).isEqualTo(SalesProfitStatus.UNAVAILABLE);
        assertThat(r.missing()).containsExactly(SalesProfitMissing.MATERIAL_COST_UNCONFIRMED, SalesProfitMissing.EXPENSE_UNCONFIRMED);
        assertThat(r.salesAmount()).isEqualByComparingTo("100000");     // 확인된 값은 계속 준다
        assertThat(r.material().confirmedAmount()).isEqualByComparingTo("1000");
        assertThat(r.operatingCost()).isEqualByComparingTo("20000");
    }

    @Test
    void 받지_못한_날이_있으면_null() {
        SalesProfitResponse r = SalesProfitService.toProfit(cost("100000", false, null, 0, "20000", List.of()), List.of());

        assertThat(r.expectedProfit()).isNull();
        assertThat(r.status()).isEqualTo(SalesProfitStatus.UNAVAILABLE);
        assertThat(r.missing()).containsExactly(SalesProfitMissing.SALES_NOT_RECEIVED);
    }

    @Test
    void 판매_자료가_하나도_없으면_매출도_예상_이익도_null() {
        SalesProfitResponse r = SalesProfitService.toProfit(cost(null, false, null, 0, "0", List.of()), List.of());

        assertThat(r.salesAmount()).isNull();
        assertThat(r.expectedProfit()).isNull();
        assertThat(r.status()).isEqualTo(SalesProfitStatus.UNAVAILABLE);
    }

    @Test
    void 원가율_총비용_비중은_원가율_비용_구성_결과를_그대로_준다() {
        SalesCostResponse base = cost("15000", true, "2850", 0, "25000", List.of());
        SalesCostResponse withShares = new SalesCostResponse(base.from(), base.to(), base.asOf(), base.salesAmount(),
                base.salesFullyReceived(), base.receivedFrom(), base.syncedUntil(), new BigDecimal("19.0"),
                new SalesCostResponse.Material(base.material().amount(), base.material().confirmedAmount(), new BigDecimal("10.2"),
                        base.material().coverageRate(), base.material().confirmedQuantity(), base.material().targetQuantity(),
                        base.material().missingItems()),
                base.operatingCost(), new BigDecimal("27850"),
                List.of(new SalesCostResponse.Category(ExpenseCategory.RENT, new BigDecimal("20000"), new BigDecimal("71.8"), true)),
                base.unconfirmed(), base.assumptions());

        SalesProfitResponse r = SalesProfitService.toProfit(withShares, List.of());

        assertThat(r.costRate()).isEqualByComparingTo("19.0");
        assertThat(r.totalCost()).isEqualByComparingTo("27850");
        assertThat(r.material().share()).isEqualByComparingTo("10.2");
        assertThat(r.categories().getFirst().share()).isEqualByComparingTo("71.8");
    }

    @Test
    void 반영된_비용_내역은_건별로_기간_반영액을_준다() {
        List<ExpenseResponse> expenses = List.of(
                expense(3L, ExpenseCategory.OTHER, "50000", "2026-11-05", "2026-11-05", ExpenseAllocation.ON_DATE),
                expense(2L, ExpenseCategory.RENT, "1000000", "2026-10-15", "2026-11-14", ExpenseAllocation.EVEN),
                expense(1L, ExpenseCategory.RENT, "1500000", "2026-10-16", "2026-11-14", ExpenseAllocation.EVEN));

        SalesProfitResponse r = SalesProfitService.toProfit(cost("0", true, "0", 0, "0", List.of()), expenses);

        assertThat(r.expenses()).extracting(SalesProfitResponse.Expense::expenseId).containsExactly(2L, 1L, 3L);  // 분류 · 시작일 · 번호 순
        assertThat(r.expenses()).extracting(SalesProfitResponse.Expense::appliedAmount).containsExactly(
                new BigDecimal("451613"),   // 1,000,000 × 14 ÷ 31 = 451,612.9… → 반올림
                new BigDecimal("700000"),   // 1,500,000 × 14 ÷ 30
                new BigDecimal("50000"));   // ON_DATE 발생일이 기간 안 → 전액
        assertThat(r.expenses().get(1).amount()).isEqualByComparingTo("1500000");   // 원래 금액은 그대로
    }

    @Test
    void 비용이_없으면_내역은_빈_목록() {
        assertThat(SalesProfitService.toProfit(cost("0", true, "0", 0, "0", List.of()), List.of()).expenses()).isEmpty();
    }

    /** 원가율 · 비용 구성 결과. missingCount 는 NOT_DEDUCTED 판매 항목 수 */
    private static SalesCostResponse cost(String sales, boolean fullyReceived, String material, long missingCount,
                                          String operating, List<ExpenseConfirmationResponse> unconfirmed) {
        Map<SalesCostMissingReason, Long> missingItems = new EnumMap<>(SalesCostMissingReason.class);
        for (SalesCostMissingReason reason : SalesCostMissingReason.values()) {
            missingItems.put(reason, 0L);
        }
        missingItems.put(SalesCostMissingReason.NOT_DEDUCTED, missingCount);
        List<SalesCostResponse.Category> categories = List.of(ExpenseCategory.values()).stream()
                .map(c -> new SalesCostResponse.Category(c, BigDecimal.ZERO, null, true))
                .toList();
        return new SalesCostResponse(FROM, TO, Instant.parse("2026-12-01T00:00:00Z"),
                sales == null ? null : new BigDecimal(sales), fullyReceived, FROM, null, null,
                new SalesCostResponse.Material(material == null ? null : new BigDecimal(material),
                        material == null ? new BigDecimal("1000") : new BigDecimal(material), null, null,
                        10, 10 + missingCount, missingItems),
                new BigDecimal(operating), null, categories, unconfirmed, SalesCostService.ASSUMPTIONS);
    }

    private static ExpenseResponse expense(Long id, ExpenseCategory category, String amount, String start, String end,
                                           ExpenseAllocation allocation) {
        return new ExpenseResponse(id, 1L, category, new BigDecimal(amount), LocalDate.parse(start), LocalDate.parse(end),
                allocation, ExpenseSource.MANUAL, ExpenseStatus.APPLIED, null, null, null, null, null, null, null);
    }
}
