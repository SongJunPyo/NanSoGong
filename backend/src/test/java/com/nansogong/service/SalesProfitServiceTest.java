package com.nansogong.service;

import com.nansogong.dto.ExpenseConfirmationResponse;
import com.nansogong.dto.SalesCostResponse;
import com.nansogong.dto.SalesProfitResponse;
import com.nansogong.model.ExpenseCategory;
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
        SalesProfitResponse r = SalesProfitService.toProfit(cost("15000", true, "2850", 0, "25000", List.of()));

        assertThat(r.expectedProfit()).isEqualByComparingTo("-12850");   // 15,000 − 2,850 − 25,000 (손실도 그대로)
        assertThat(r.status()).isEqualTo(SalesProfitStatus.CONFIRMED);
        assertThat(r.missing()).isEmpty();
        assertThat(r.categories()).hasSize(5);
        assertThat(r.basis()).isEqualTo(SalesProfitService.BASIS);
        assertThat(r.assumptions()).endsWith(SalesProfitService.PROFIT_ASSUMPTION);
    }

    @Test
    void 매출_원가_비용이_모두_0이면_예상_이익은_null이_아니라_0() {
        SalesProfitResponse r = SalesProfitService.toProfit(cost("0", true, "0", 0, "0", List.of()));

        assertThat(r.expectedProfit()).isEqualByComparingTo("0");
        assertThat(r.status()).isEqualTo(SalesProfitStatus.CONFIRMED);
    }

    @Test
    void 비용_미확인은_금액을_주고_EXPENSES_UNCONFIRMED() {
        SalesProfitResponse r = SalesProfitService.toProfit(cost("100000", true, "30000", 0, "20000", List.of(FEE_UNCONFIRMED)));

        assertThat(r.expectedProfit()).isEqualByComparingTo("50000");
        assertThat(r.status()).isEqualTo(SalesProfitStatus.EXPENSES_UNCONFIRMED);
        assertThat(r.missing()).containsExactly(SalesProfitMissing.EXPENSE_UNCONFIRMED);
        assertThat(r.unconfirmed()).containsExactly(FEE_UNCONFIRMED);
    }

    @Test
    void 원가_미확인_판매가_있으면_null이고_사유를_준다() {
        SalesProfitResponse r = SalesProfitService.toProfit(cost("100000", true, null, 1, "20000", List.of(FEE_UNCONFIRMED)));

        assertThat(r.expectedProfit()).isNull();
        assertThat(r.status()).isEqualTo(SalesProfitStatus.UNAVAILABLE);
        assertThat(r.missing()).containsExactly(SalesProfitMissing.MATERIAL_COST_UNCONFIRMED, SalesProfitMissing.EXPENSE_UNCONFIRMED);
        assertThat(r.salesAmount()).isEqualByComparingTo("100000");     // 확인된 값은 계속 준다
        assertThat(r.material().confirmedAmount()).isEqualByComparingTo("1000");
        assertThat(r.operatingCost()).isEqualByComparingTo("20000");
    }

    @Test
    void 받지_못한_날이_있으면_null() {
        SalesProfitResponse r = SalesProfitService.toProfit(cost("100000", false, null, 0, "20000", List.of()));

        assertThat(r.expectedProfit()).isNull();
        assertThat(r.status()).isEqualTo(SalesProfitStatus.UNAVAILABLE);
        assertThat(r.missing()).containsExactly(SalesProfitMissing.SALES_NOT_RECEIVED);
    }

    @Test
    void 판매_자료가_하나도_없으면_매출도_예상_이익도_null() {
        SalesProfitResponse r = SalesProfitService.toProfit(cost(null, false, null, 0, "0", List.of()));

        assertThat(r.salesAmount()).isNull();
        assertThat(r.expectedProfit()).isNull();
        assertThat(r.status()).isEqualTo(SalesProfitStatus.UNAVAILABLE);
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
}
