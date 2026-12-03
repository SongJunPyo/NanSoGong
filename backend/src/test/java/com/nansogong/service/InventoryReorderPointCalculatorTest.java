package com.nansogong.service;

import com.nansogong.service.InventoryReorderPointCalculator.Result;
import com.nansogong.service.InventoryReorderPointCalculator.Sample;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 발주 검토 기준(부족 기준) 자동 계산 (#327).
 * 자동 기준 = 보호 기간 예상 소모 + max(0, 과거 같은 길이 기간 예측 오차의 95% 분위수).
 * 오차 표본이 28개 미만이거나 지금 예측으로 예상 소모를 못 구하면 → 과거 실제 소모의 95% 분위수. 그것도 28개 미만 → 미산정.
 */
class InventoryReorderPointCalculatorTest {

    static final LocalDate DAY1 = LocalDate.of(2026, 9, 1);

    @Test
    void 분위수는_선형_보간으로_구한다() {
        List<BigDecimal> oneToTwenty = IntStream.rangeClosed(1, 20).mapToObj(BigDecimal::valueOf).toList();

        assertThat(InventoryReorderPointCalculator.quantile(oneToTwenty, 0.95)).isEqualByComparingTo("19.05");
        assertThat(InventoryReorderPointCalculator.quantile(List.of(new BigDecimal("7")), 0.95)).isEqualByComparingTo("7");
        // 순서와 관계없다
        assertThat(InventoryReorderPointCalculator.quantile(oneToTwenty.reversed(), 0.95)).isEqualByComparingTo("19.05");
    }

    @Test
    void 오차_표본이_28개면_예상_소모에_오차_95퍼센트를_더한다() {
        // 오차 e_i = actual − forecast = i − 10 (i = 1..28) → 95% 분위수 16.65
        List<Sample> samples = IntStream.rangeClosed(1, 28)
                .mapToObj(i -> new Sample(DAY1.plusDays(i), BigDecimal.valueOf(100 + i - 10), BigDecimal.valueOf(100)))
                .toList();

        Result result = InventoryReorderPointCalculator.calculate(3, new BigDecimal("6000"), samples);

        assertThat(result.autoReorderPoint()).isEqualByComparingTo("6016.650");
        assertThat(result.autoReorderPoint().scale()).isEqualTo(3);
        assertThat(result.basis()).containsEntry("method", "FORECAST_ERROR")
                .containsEntry("sampleCount", 28)
                .containsEntry("sampleFrom", DAY1.plusDays(1).toString())
                .containsEntry("sampleTo", DAY1.plusDays(28).toString())
                .doesNotContainKey("reason");
        assertThat((BigDecimal) result.basis().get("expectedUse")).isEqualByComparingTo("6000");
        assertThat((BigDecimal) result.basis().get("errorP95")).isEqualByComparingTo("16.650");
    }

    @Test
    void 오차가_모두_음수면_여유분은_0이다() {
        List<Sample> samples = IntStream.rangeClosed(1, 30)
                .mapToObj(i -> new Sample(DAY1.plusDays(i), BigDecimal.valueOf(90), BigDecimal.valueOf(100)))
                .toList();

        Result result = InventoryReorderPointCalculator.calculate(3, new BigDecimal("6000"), samples);

        assertThat(result.autoReorderPoint()).isEqualByComparingTo("6000.000");
        assertThat((BigDecimal) result.basis().get("errorP95")).isEqualByComparingTo("0");
    }

    @Test
    void 예측_표본이_27개면_과거_실제_소모의_95퍼센트로_넘어간다() {
        List<Sample> samples = new ArrayList<>();
        for (int i = 1; i <= 40; i++) {
            BigDecimal forecast = i <= 27 ? BigDecimal.valueOf(100) : null;   // 예측이 있는 표본은 27개
            samples.add(new Sample(DAY1.plusDays(i), BigDecimal.valueOf(i), forecast));
        }

        Result result = InventoryReorderPointCalculator.calculate(3, new BigDecimal("6000"), samples);

        // 실제 1..40 의 95% 분위수 = 1 + 39 × 0.95 = 38.05
        assertThat(result.autoReorderPoint()).isEqualByComparingTo("38.050");
        assertThat(result.basis()).containsEntry("method", "ACTUAL_USAGE").containsEntry("sampleCount", 40);
        assertThat((BigDecimal) result.basis().get("actualUseP95")).isEqualByComparingTo("38.050");
    }

    @Test
    void 지금_예측으로_예상_소모를_못_구하면_과거_실제_소모로_넘어간다() {
        List<Sample> samples = IntStream.rangeClosed(1, 30)
                .mapToObj(i -> new Sample(DAY1.plusDays(i), BigDecimal.valueOf(50), BigDecimal.valueOf(40)))
                .toList();

        Result result = InventoryReorderPointCalculator.calculate(3, null, samples);

        assertThat(result.autoReorderPoint()).isEqualByComparingTo("50.000");
        assertThat(result.basis()).containsEntry("method", "ACTUAL_USAGE").doesNotContainKey("expectedUse");
    }

    @Test
    void 실제_소모_표본도_27개면_미산정이다() {
        List<Sample> samples = IntStream.rangeClosed(1, 27)
                .mapToObj(i -> new Sample(DAY1.plusDays(i), BigDecimal.valueOf(50), null))
                .toList();

        Result result = InventoryReorderPointCalculator.calculate(3, new BigDecimal("6000"), samples);

        assertThat(result.autoReorderPoint()).isNull();
        assertThat(result.basis()).containsEntry("reason", "NOT_ENOUGH_HISTORY").containsEntry("sampleCount", 27);
    }

    @Test
    void 실제_소모로_넘어가면_과거_기록에_없는_신메뉴_몫을_더한다() {
        List<Sample> samples = IntStream.rangeClosed(1, 30)
                .mapToObj(i -> new Sample(DAY1.plusDays(i), BigDecimal.valueOf(24000), null))
                .toList();

        Result result = InventoryReorderPointCalculator.calculate(3, null, samples,
                InventoryReorderPointCalculator.Early.NONE, new BigDecimal("2700"));

        assertThat(result.autoReorderPoint()).isEqualByComparingTo("26700.000");
        assertThat(result.basis()).containsEntry("method", "ACTUAL_USAGE");
        assertThat((BigDecimal) result.basis().get("actualUseP95")).isEqualByComparingTo("24000");
        assertThat((BigDecimal) result.basis().get("newMenuUse")).isEqualByComparingTo("2700");
    }

    // ---- 처음 시작하는 품목 (판매 기록이 표본 28개만큼 쌓이기 전) ----

    @Test
    void 판매_7일_이상이고_표본이_모자라면_하루_최대_소모에_보호_기간을_곱한다() {
        List<Sample> samples = IntStream.rangeClosed(1, 8)
                .mapToObj(i -> new Sample(DAY1.plusDays(i), BigDecimal.valueOf(1500), null))
                .toList();

        Result result = InventoryReorderPointCalculator.calculate(3, null, samples,
                new InventoryReorderPointCalculator.Early(7, new BigDecimal("820"), new BigDecimal("500")));

        // 820 × 3일 = 2,460 (사장님 예상보다 실제 판매 기록이 먼저다)
        assertThat(result.autoReorderPoint()).isEqualByComparingTo("2460.000");
        assertThat(result.basis()).containsEntry("method", "EARLY_MAX_USE").containsEntry("salesDays", 7)
                .doesNotContainKey("reason");
        assertThat((BigDecimal) result.basis().get("maxDailyUse")).isEqualByComparingTo("820");
    }

    @Test
    void 판매_6일이면_사장님_예상_하루_사용량에_보호_기간과_1_5배를_곱한다() {
        Result result = InventoryReorderPointCalculator.calculate(3, null, List.of(),
                new InventoryReorderPointCalculator.Early(6, new BigDecimal("820"), new BigDecimal("500")));

        // 500 × 3일 × 1.5 = 2,250
        assertThat(result.autoReorderPoint()).isEqualByComparingTo("2250.000");
        assertThat(result.basis()).containsEntry("method", "OWNER_ESTIMATE").containsEntry("salesDays", 6);
        assertThat((BigDecimal) result.basis().get("expectedDailyUse")).isEqualByComparingTo("500");
        assertThat((BigDecimal) result.basis().get("safetyFactor")).isEqualByComparingTo("1.5");
    }

    @Test
    void 판매_6일이고_사장님_예상도_없으면_미산정이다() {
        Result result = InventoryReorderPointCalculator.calculate(3, null, List.of(),
                new InventoryReorderPointCalculator.Early(6, new BigDecimal("820"), null));

        assertThat(result.autoReorderPoint()).isNull();
        assertThat(result.basis()).containsEntry("reason", "NOT_ENOUGH_HISTORY").containsEntry("salesDays", 6);
    }

    @Test
    void 표본이_28개면_초기_단계보다_과거_실제_소모가_먼저다() {
        List<Sample> samples = IntStream.rangeClosed(1, 28)
                .mapToObj(i -> new Sample(DAY1.plusDays(i), BigDecimal.valueOf(50), null))
                .toList();

        Result result = InventoryReorderPointCalculator.calculate(3, null, samples,
                new InventoryReorderPointCalculator.Early(30, new BigDecimal("900"), new BigDecimal("500")));

        assertThat(result.basis()).containsEntry("method", "ACTUAL_USAGE");
        assertThat(result.autoReorderPoint()).isEqualByComparingTo("50.000");
    }

    @Test
    void 결과는_소수_셋째_자리에서_반올림한다() {
        List<Sample> samples = IntStream.rangeClosed(1, 28)
                .mapToObj(i -> new Sample(DAY1.plusDays(i), new BigDecimal("100.00049"), BigDecimal.valueOf(100)))
                .toList();

        Result result = InventoryReorderPointCalculator.calculate(3, new BigDecimal("1000.0005"), samples);

        // 1000.0005 + 0.00049 = 1000.00099 → 1000.001
        assertThat(result.autoReorderPoint()).isEqualByComparingTo("1000.001").extracting(BigDecimal::scale).isEqualTo(3);
    }
}
