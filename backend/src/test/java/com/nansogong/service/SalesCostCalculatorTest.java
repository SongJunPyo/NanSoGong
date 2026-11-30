package com.nansogong.service;

import com.nansogong.service.SalesCostCalculator.ExpenseLine;
import com.nansogong.service.SalesCostCalculator.Fraction;
import com.nansogong.service.SalesCostCalculator.MaterialCost;
import com.nansogong.service.SalesCostCalculator.MissingReason;
import com.nansogong.service.SalesCostCalculator.SaleItemCost;
import com.nansogong.service.SalesCostCalculator.Spread;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 원가율 · 비용 구성 계산 (DB 없이, #140). 기준은 #119 기준안 1 · 2 · 4.
 * 경계값: 겹치지 않는 기간 · 월 경계 · 31일 달 · 합계 반올림(.5) · 0원 비용 · 전부 취소 · 대상 판매 0 · 매출 0
 */
class SalesCostCalculatorTest {

    private static final LocalDate NOV_1 = LocalDate.of(2026, 11, 1);
    private static final LocalDate NOV_30 = LocalDate.of(2026, 11, 30);

    private static ExpenseLine even(String category, String amount, LocalDate start, LocalDate end) {
        return new ExpenseLine(category, new BigDecimal(amount), start, end, Spread.EVEN);
    }

    private static ExpenseLine onDate(String category, String amount, LocalDate date) {
        return new ExpenseLine(category, new BigDecimal(amount), date, date, Spread.ON_DATE);
    }

    private static LocalDate nov(int day) {
        return LocalDate.of(2026, 11, day);
    }

    // ------------------------------------------------------------------ 기간 배분

    @Test
    void 균등_배분은_겹친_일수만큼_나눈다() {
        // 11월 월세 150만 원 중 10일 조회 → 150만 × 10 / 30 = 50만 (기준안 1 예시)
        ExpenseLine rent = even("RENT", "1500000", NOV_1, NOV_30);

        assertThat(SalesCostCalculator.share(rent, nov(1), nov(10)).won()).isEqualByComparingTo("500000");
        assertThat(SalesCostCalculator.share(rent, NOV_1, NOV_30).won()).isEqualByComparingTo("1500000");
    }

    @Test
    void 조회_기간이_적용_기간보다_넓으면_겹친_만큼만_전액까지() {
        ExpenseLine rent = even("RENT", "1500000", NOV_1, NOV_30);

        Fraction share = SalesCostCalculator.share(rent, LocalDate.of(2026, 10, 15), LocalDate.of(2026, 12, 15));

        assertThat(share.won()).isEqualByComparingTo("1500000");
    }

    @Test
    void 기간이_겹치지_않으면_0원() {
        ExpenseLine rent = even("RENT", "1500000", NOV_1, NOV_30);

        assertThat(SalesCostCalculator.share(rent, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31)).won())
                .isEqualByComparingTo("0");
        assertThat(SalesCostCalculator.share(rent, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)).won())
                .isEqualByComparingTo("0");
    }

    @Test
    void 양_끝_날짜를_모두_포함한다() {
        ExpenseLine rent = even("RENT", "3000000", NOV_1, NOV_30);   // 하루 10만

        assertThat(SalesCostCalculator.share(rent, nov(30), nov(30)).won()).isEqualByComparingTo("100000");
        assertThat(SalesCostCalculator.share(rent, LocalDate.of(2026, 10, 31), nov(1)).won()).isEqualByComparingTo("100000");
    }

    @Test
    void 월_경계를_걸친_적용_기간은_달마다_나뉜다() {
        // 11/16 ~ 12/15 (30일) 300만 → 11월 15일분 150만, 12월 15일분 150만
        ExpenseLine payroll = even("PAYROLL", "3000000", nov(16), LocalDate.of(2026, 12, 15));

        assertThat(SalesCostCalculator.share(payroll, NOV_1, NOV_30).won()).isEqualByComparingTo("1500000");
        assertThat(SalesCostCalculator.share(payroll, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31)).won())
                .isEqualByComparingTo("1500000");
    }

    @Test
    void 나누어떨어지지_않으면_합계에서만_반올림한다() {
        // 12월(31일) 100만: 하루 32258.0645… 원. 날짜마다 반올림해 더하면 31 × 32258 = 999998 원이 된다
        ExpenseLine rent = even("RENT", "1000000", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        Fraction sum = Fraction.ZERO;
        for (int day = 1; day <= 31; day++) {
            LocalDate date = LocalDate.of(2026, 12, day);
            sum = sum.plus(SalesCostCalculator.share(rent, date, date));
        }

        assertThat(sum.won()).isEqualByComparingTo("1000000");
    }

    @Test
    void 반올림은_합계에서_한_번_5는_올린다() {
        // 1원을 2일에 나눈 하루치 0.5 → 1원 (올림). 1/3 + 1/6 = 0.5 도 소수로 자르지 않고 정확히 0.5 → 1원
        ExpenseLine half = even("OTHER", "1", nov(1), nov(2));
        ExpenseLine third = even("OTHER", "1", nov(1), nov(3));
        ExpenseLine sixth = even("OTHER", "1", nov(1), nov(6));

        assertThat(SalesCostCalculator.share(half, nov(1), nov(1)).won()).isEqualByComparingTo("1");
        Fraction sum = SalesCostCalculator.share(third, nov(1), nov(1)).plus(SalesCostCalculator.share(sixth, nov(1), nov(1)));
        assertThat(sum.won()).isEqualByComparingTo("1");
    }

    @Test
    void 발생일_비용은_그날이_조회_기간_안이면_전액() {
        ExpenseLine repair = onDate("OTHER", "250000", nov(15));

        assertThat(SalesCostCalculator.share(repair, nov(15), nov(15)).won()).isEqualByComparingTo("250000");
        assertThat(SalesCostCalculator.share(repair, NOV_1, NOV_30).won()).isEqualByComparingTo("250000");
        assertThat(SalesCostCalculator.share(repair, nov(16), NOV_30).won()).isEqualByComparingTo("0");
    }

    @Test
    void 분류별로_더하고_총비용은_반올림_전_합으로_구한다() {
        // 31일 달 10일분: 100만 × 10/31 = 322580.645…, 공과금 10만 × 10/31 = 32258.064… → 합 354838.709… → 354839
        LocalDate dec1 = LocalDate.of(2026, 12, 1);
        LocalDate dec31 = LocalDate.of(2026, 12, 31);
        List<ExpenseLine> expenses = List.of(
                even("RENT", "1000000", dec1, dec31),
                even("UTILITY", "100000", dec1, dec31),
                onDate("UTILITY", "5000", LocalDate.of(2026, 12, 20)));   // 조회 기간 밖

        Map<String, Fraction> byCategory = SalesCostCalculator.sumByCategory(expenses, dec1, LocalDate.of(2026, 12, 10));

        assertThat(byCategory).containsOnlyKeys("RENT", "UTILITY");
        assertThat(byCategory.get("RENT").won()).isEqualByComparingTo("322581");
        assertThat(byCategory.get("UTILITY").won()).isEqualByComparingTo("32258");
        assertThat(SalesCostCalculator.total(byCategory.values()).won()).isEqualByComparingTo("354839");
    }

    @Test
    void 영원_비용도_받는다() {
        ExpenseLine none = even("PAYROLL", "0", NOV_1, NOV_30);

        assertThat(SalesCostCalculator.share(none, NOV_1, NOV_30).won()).isEqualByComparingTo("0");
    }

    @Test
    void 잘못된_비용과_기간은_거부한다() {
        assertThatThrownBy(() -> even("RENT", "-1", NOV_1, NOV_30)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> even("RENT", "1000", NOV_30, NOV_1)).isInstanceOf(IllegalArgumentException.class);
        ExpenseLine rent = even("RENT", "1000", NOV_1, NOV_30);
        assertThatThrownBy(() -> SalesCostCalculator.share(rent, NOV_30, NOV_1)).isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------ 재료 원가 · 반영률

    @Test
    void 모두_확인되면_반영률_100이고_원가를_합해_반올림한다() {
        MaterialCost result = SalesCostCalculator.materialCost(List.of(
                SaleItemCost.confirmed(2, new BigDecimal("1200.25")),
                SaleItemCost.confirmed(1, new BigDecimal("800.30"))));

        assertThat(result.confirmedCost()).isEqualByComparingTo("2001");   // 2000.55 → 2001
        assertThat(result.confirmedQuantity()).isEqualTo(3);
        assertThat(result.targetQuantity()).isEqualTo(3);
        assertThat(result.coverageRate()).isEqualByComparingTo("100.0");
        assertThat(result.complete()).isTrue();
        assertThat(result.missingItems().values()).containsOnly(0L);
    }

    @Test
    void 미확인_판매는_수량_기준_반영률과_사유별_건수로_보여_준다() {
        MaterialCost result = SalesCostCalculator.materialCost(List.of(
                SaleItemCost.confirmed(5, new BigDecimal("5000")),
                SaleItemCost.missing(2, MissingReason.NO_UNIT_COST),
                SaleItemCost.missing(1, MissingReason.NEEDS_FIX),
                SaleItemCost.missing(1, MissingReason.NOT_DEDUCTED),
                SaleItemCost.missing(1, MissingReason.NOT_DEDUCTED)));

        assertThat(result.confirmedCost()).isEqualByComparingTo("5000");
        assertThat(result.confirmedQuantity()).isEqualTo(5);
        assertThat(result.targetQuantity()).isEqualTo(10);
        assertThat(result.coverageRate()).isEqualByComparingTo("50.0");
        assertThat(result.complete()).isFalse();
        assertThat(result.missingItems())
                .containsEntry(MissingReason.NO_UNIT_COST, 1L)
                .containsEntry(MissingReason.NEEDS_FIX, 1L)
                .containsEntry(MissingReason.NOT_DEDUCTED, 2L)
                .containsEntry(MissingReason.CANCEL_PENDING, 0L);
    }

    @Test
    void 반올림한_반영률이_100이어도_미확인이_있으면_완료가_아니다() {
        // 1999 / 2000 = 99.95 % → 반올림 100.0 이지만 1개는 원가 미확인
        MaterialCost result = SalesCostCalculator.materialCost(List.of(
                SaleItemCost.confirmed(1999, new BigDecimal("100")),
                SaleItemCost.missing(1, MissingReason.CANCEL_PENDING)));

        assertThat(result.coverageRate()).isEqualByComparingTo("100.0");
        assertThat(result.complete()).isFalse();
    }

    @Test
    void 전부_취소된_판매와_재고를_안_쓰는_메뉴는_대상에서_뺀다() {
        MaterialCost result = SalesCostCalculator.materialCost(List.of(
                SaleItemCost.confirmed(3, new BigDecimal("3000")),
                SaleItemCost.missing(0, MissingReason.NOT_DEDUCTED),   // 전부 취소
                SaleItemCost.skipped(4)));                              // 재고 안 쓰는 메뉴

        assertThat(result.targetQuantity()).isEqualTo(3);
        assertThat(result.coverageRate()).isEqualByComparingTo("100.0");
        assertThat(result.complete()).isTrue();
        assertThat(result.missingItems().get(MissingReason.NOT_DEDUCTED)).isZero();
    }

    @Test
    void 대상_판매가_없으면_반영률은_null() {
        MaterialCost empty = SalesCostCalculator.materialCost(List.of());
        MaterialCost onlySkipped = SalesCostCalculator.materialCost(List.of(SaleItemCost.skipped(2)));

        assertThat(empty.coverageRate()).isNull();
        assertThat(empty.confirmedCost()).isEqualByComparingTo("0");
        assertThat(empty.targetQuantity()).isZero();
        assertThat(onlySkipped.coverageRate()).isNull();
    }

    @Test
    void 판매_항목_입력이_맞지_않으면_거부한다() {
        assertThatThrownBy(() -> SaleItemCost.confirmed(1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SaleItemCost.missing(1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SaleItemCost.confirmed(-1, BigDecimal.ONE)).isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------ 비율 · 월

    @Test
    void 비율은_소수_첫째_자리로_반올림한다() {
        assertThat(SalesCostCalculator.percent(new BigDecimal("300000"), new BigDecimal("1000000"))).isEqualByComparingTo("30.0");
        assertThat(SalesCostCalculator.percent(new BigDecimal("1"), new BigDecimal("3"))).isEqualByComparingTo("33.3");
        assertThat(SalesCostCalculator.percent(new BigDecimal("1"), new BigDecimal("8"))).isEqualByComparingTo("12.5");
        assertThat(SalesCostCalculator.percent(new BigDecimal("1"), new BigDecimal("16"))).isEqualByComparingTo("6.3");   // 6.25 → 6.3
    }

    @Test
    void 매출이_0이거나_값이_없으면_비율은_null() {
        assertThat(SalesCostCalculator.percent(new BigDecimal("1000"), BigDecimal.ZERO)).isNull();
        assertThat(SalesCostCalculator.percent(null, new BigDecimal("1000"))).isNull();
        assertThat(SalesCostCalculator.percent(new BigDecimal("1000"), null)).isNull();
    }

    @Test
    void 비중은_반올림_전_값으로_구한다() {
        // 31일 달 하루치: 월세 100만/31, 공과금 50만/31 → 비중 66.7 : 33.3 (반올림 금액 32258 : 16129 로 구해도 같지만 분수로 계산)
        LocalDate dec1 = LocalDate.of(2026, 12, 1);
        Map<String, Fraction> byCategory = SalesCostCalculator.sumByCategory(List.of(
                even("RENT", "1000000", dec1, LocalDate.of(2026, 12, 31)),
                even("UTILITY", "500000", dec1, LocalDate.of(2026, 12, 31))), dec1, dec1);
        Fraction total = SalesCostCalculator.total(byCategory.values());

        assertThat(SalesCostCalculator.percent(byCategory.get("RENT"), total)).isEqualByComparingTo("66.7");
        assertThat(SalesCostCalculator.percent(byCategory.get("UTILITY"), total)).isEqualByComparingTo("33.3");
        assertThat(SalesCostCalculator.percent(byCategory.get("RENT"), Fraction.ZERO)).isNull();
    }

    @Test
    void 조회_기간이_걸친_달을_순서대로() {
        assertThat(SalesCostCalculator.monthsIn(LocalDate.of(2026, 11, 20), LocalDate.of(2027, 1, 5)))
                .containsExactly(YearMonth.of(2026, 11), YearMonth.of(2026, 12), YearMonth.of(2027, 1));
        assertThat(SalesCostCalculator.monthsIn(nov(3), nov(3))).containsExactly(YearMonth.of(2026, 11));
    }
}
