package com.nansogong.service;

import com.nansogong.service.InventoryPolicyCalculator.DailyForecast;
import com.nansogong.service.InventoryPolicyCalculator.Result;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 재고 운영 기준 계산 (#118 Step 3). DB 없이 공식만 본다.
 * 기본 예: 우유, 라떼 1잔 = 200ml, 라떼 예측 하루 40잔 · 상한 50잔 → 하루 예상 소모 8,000ml · 상한 차이 2,000ml
 */
class InventoryPolicyCalculatorTest {

    static final LocalDate FROM = LocalDate.of(2026, 12, 1);
    static final Instant NOW = Instant.parse("2026-11-30T21:00:00Z");
    static final long LATTE = 10L, CAPPUCCINO = 11L;

    /** 기준일부터 days 일 동안 같은 예측 */
    static Map<LocalDate, DailyForecast> daily(int days, String predicted, String upper) {
        Map<LocalDate, DailyForecast> map = new HashMap<>();
        for (int i = 0; i < days; i++) {
            map.put(FROM.plusDays(i), new DailyForecast(new BigDecimal(predicted), upper == null ? null : new BigDecimal(upper)));
        }
        return map;
    }

    static Map<Long, BigDecimal> usage(long menuId, String qty) {
        return Map.of(menuId, new BigDecimal(qty));
    }

    static Result latte(Map<LocalDate, DailyForecast> forecast, Integer leadTimeDays) {
        return InventoryPolicyCalculator.calculate(usage(LATTE, "200"), Map.of(LATTE, forecast), FROM, leadTimeDays, NOW);
    }

    @Test
    void 우유_예시_배송_2일() {
        Result result = latte(daily(14, "40", "50"), 2);

        // 발주 검토 기준 = 3일 치 24,000 + √(3 × 2,000²) = 3,464.1016… → 27,464.102
        assertThat(result.reorderPoint()).isEqualByComparingTo("27464.102");
        // 목표 확보 수량 = 9일 치 72,000 + √(9 × 2,000²) = 6,000 → 78,000
        assertThat(result.targetQty()).isEqualByComparingTo("78000");
        assertThat(result.reorderPoint().scale()).isEqualTo(3);
        assertThat(result.basis())
                .containsEntry("leadTimeDays", 2).containsEntry("reviewDays", 7).containsEntry("reorderExtraDays", 1)
                .containsEntry("safetyMethod", "rss").containsEntry("forecastFrom", "2026-12-01")
                .containsEntry("calculatedAt", NOW.toString())
                .doesNotContainKey("reason");
        assertThat((BigDecimal) result.basis().get("expectedUseReorderDays")).isEqualByComparingTo("24000");
        assertThat((BigDecimal) result.basis().get("safetyStockReorderDays")).isEqualByComparingTo("3464.102");
        assertThat((BigDecimal) result.basis().get("expectedUseTargetDays")).isEqualByComparingTo("72000");
        assertThat((BigDecimal) result.basis().get("safetyStockTargetDays")).isEqualByComparingTo("6000");
    }

    @Test
    void 여러_메뉴가_쓰면_날마다_더한_뒤_여유_재고를_계산한다() {
        // 라떼 200ml (40잔, 상한 50) + 카푸치노 150ml (20잔, 상한 30) → 하루 소모 11,000 · 상한 차이 2,000 + 1,500 = 3,500
        Result result = InventoryPolicyCalculator.calculate(
                Map.of(LATTE, new BigDecimal("200"), CAPPUCCINO, new BigDecimal("150")),
                Map.of(LATTE, daily(14, "40", "50"), CAPPUCCINO, daily(14, "20", "30")), FROM, 2, NOW);

        assertThat(result.reorderPoint()).isEqualByComparingTo("39062.178");   // 33,000 + √3 × 3,500 = 6,062.1778…
        assertThat(result.targetQty()).isEqualByComparingTo("109500");         // 99,000 + 3 × 3,500
    }

    @Test
    void 예측이_0이면_기준도_0이다() {
        // 0 은 "안 팔릴 것"이라는 예측값이다 (데이터 없음과 다르다)
        Result result = latte(daily(14, "0", "0"), 2);

        assertThat(result.calculated()).isTrue();
        assertThat(result.reorderPoint()).isEqualByComparingTo("0");
        assertThat(result.targetQty()).isEqualByComparingTo("0");
    }

    @Test
    void 상한이_예측과_같으면_여유_재고는_0이다() {
        Result result = latte(daily(14, "40", "40"), 2);

        assertThat(result.reorderPoint()).isEqualByComparingTo("24000");
        assertThat(result.targetQty()).isEqualByComparingTo("72000");
    }

    @Test
    void 상한이_예측보다_작으면_차이를_0으로_본다() {
        assertThat(latte(daily(14, "40", "35"), 2).reorderPoint()).isEqualByComparingTo("24000");
    }

    @Test
    void 배송_기간_0일이면_검토_기준은_1일_목표는_7일_치() {
        Result result = latte(daily(14, "40", "40"), 0);

        assertThat(result.reorderPoint()).isEqualByComparingTo("8000");
        assertThat(result.targetQty()).isEqualByComparingTo("56000");
    }

    @Test
    void 필요한_날_뒤와_기준일_전의_예측은_쓰지_않는다() {
        Map<LocalDate, DailyForecast> forecast = daily(9, "40", "50");
        forecast.put(FROM.plusDays(9), new DailyForecast(new BigDecimal("9999"), new BigDecimal("9999")));    // 10일째
        forecast.put(FROM.minusDays(1), new DailyForecast(new BigDecimal("9999"), new BigDecimal("9999")));   // 어제

        Result result = latte(forecast, 2);

        assertThat(result.reorderPoint()).isEqualByComparingTo("27464.102");
        assertThat(result.targetQty()).isEqualByComparingTo("78000");
    }

    @Test
    void 소수_사용량은_셋째_자리에서_반올림한다() {
        // 시럽 12.5ml × 예측 3.33잔 = 41.625 → 9일 374.625, 여유 재고 0
        Result result = InventoryPolicyCalculator.calculate(usage(LATTE, "12.5"), Map.of(LATTE, daily(14, "3.33", "3.33")),
                FROM, 2, NOW);

        assertThat(result.reorderPoint()).isEqualByComparingTo("124.875");   // 3 × 41.625
        assertThat(result.targetQty()).isEqualByComparingTo("374.625");
        // 반올림: √3 × 0.0005 처럼 넷째 자리 이하만 남는 경우
        Result tiny = InventoryPolicyCalculator.calculate(usage(LATTE, "0.001"), Map.of(LATTE, daily(14, "0", "0.5")), FROM, 2, NOW);
        assertThat(tiny.reorderPoint()).isEqualByComparingTo("0.001");      // √3 × 0.0005 = 0.000866… → 0.001
        assertThat(tiny.targetQty()).isEqualByComparingTo("0.002");         // 3 × 0.0005 = 0.0015 → 0.002 (HALF_UP)
    }

    // ---- 정하지 못하는 경우: 0이 아니라 비우고 사유 ----

    @Test
    void 쓰는_메뉴가_없으면_NO_USAGE() {
        Result empty = InventoryPolicyCalculator.calculate(Map.of(), Map.of(), FROM, 2, NOW);
        Result zero = InventoryPolicyCalculator.calculate(usage(LATTE, "0"), Map.of(LATTE, daily(14, "40", "50")), FROM, 2, NOW);
        Result negative = InventoryPolicyCalculator.calculate(usage(LATTE, "-50"), Map.of(LATTE, daily(14, "40", "50")), FROM, 2, NOW);

        for (Result result : new Result[]{empty, zero, negative}) {
            assertThat(result.calculated()).isFalse();
            assertThat(result.reorderPoint()).isNull();
            assertThat(result.targetQty()).isNull();
            assertThat(result.basis()).containsEntry("reason", "NO_USAGE").containsEntry("calculatedAt", NOW.toString());
        }
    }

    @Test
    void 배송_기간을_모르면_NO_LEAD_TIME() {
        Result result = latte(daily(14, "40", "50"), null);

        assertThat(result.reorderPoint()).isNull();
        assertThat(result.basis()).containsEntry("reason", "NO_LEAD_TIME");
    }

    @Test
    void 쓰는_메뉴_모두_예측이_없으면_NO_FORECAST() {
        Result result = InventoryPolicyCalculator.calculate(usage(LATTE, "200"), Map.of(), FROM, 2, NOW);

        assertThat(result.reorderPoint()).isNull();
        assertThat(result.basis()).containsEntry("reason", "NO_FORECAST").containsEntry("forecastFrom", "2026-12-01")
                .containsEntry("menusWithoutForecast", List.of(LATTE));
    }

    // ---- 예측이 하루도 없는 메뉴: 빼고 계산하고 근거에 남긴다 ----

    @Test
    void 예측이_없는_메뉴는_빼고_계산하고_근거에_남긴다() {
        // 우유를 라떼 · 신메뉴(카푸치노)가 쓰는데, 신메뉴는 예측이 아직 없다 → 라떼만으로 계산
        Result result = InventoryPolicyCalculator.calculate(
                Map.of(LATTE, new BigDecimal("200"), CAPPUCCINO, new BigDecimal("150")),
                Map.of(LATTE, daily(14, "40", "50")), FROM, 2, NOW);

        assertThat(result.reorderPoint()).isEqualByComparingTo("27464.102");
        assertThat(result.targetQty()).isEqualByComparingTo("78000");
        assertThat(result.basis()).containsEntry("menusWithoutForecast", List.of(CAPPUCCINO));
    }

    @Test
    void 필요한_기간_밖에만_예측이_있는_메뉴도_예측이_없는_것으로_본다() {
        Map<LocalDate, DailyForecast> outside = new HashMap<>();
        outside.put(FROM.minusDays(1), new DailyForecast(new BigDecimal("20"), new BigDecimal("30")));   // 어제
        outside.put(FROM.plusDays(9), new DailyForecast(new BigDecimal("20"), new BigDecimal("30")));    // 배송 2일 + 검토 7일 뒤
        Map<LocalDate, DailyForecast> noUpper = daily(14, "20", null);                                    // 상한이 없는 예측뿐

        Result result = InventoryPolicyCalculator.calculate(
                Map.of(LATTE, new BigDecimal("200"), CAPPUCCINO, new BigDecimal("150"), 12L, new BigDecimal("100")),
                Map.of(LATTE, daily(14, "40", "50"), CAPPUCCINO, outside, 12L, noUpper), FROM, 2, NOW);

        assertThat(result.reorderPoint()).isEqualByComparingTo("27464.102");
        assertThat(result.basis()).containsEntry("menusWithoutForecast", List.of(CAPPUCCINO, 12L));
    }

    @Test
    void 모든_메뉴에_예측이_있으면_근거에_빠진_메뉴를_적지_않는다() {
        assertThat(latte(daily(14, "40", "50"), 2).basis()).doesNotContainKey("menusWithoutForecast");
    }

    @Test
    void 예측이_중간에_끊긴_메뉴는_빼지_않고_끊긴_날까지만_본다() {
        // 카푸치노는 첫날만 예측이 있다 → 빼지 않으므로 이어진 날은 1일
        Result result = InventoryPolicyCalculator.calculate(
                Map.of(LATTE, new BigDecimal("200"), CAPPUCCINO, new BigDecimal("150")),
                Map.of(LATTE, daily(14, "40", "50"), CAPPUCCINO, daily(1, "20", "30")), FROM, 2, NOW);

        assertThat(result.reorderPoint()).isNull();
        assertThat(result.basis()).containsEntry("reason", "FORECAST_TOO_SHORT").containsEntry("availableDays", 1)
                .doesNotContainKey("menusWithoutForecast");
    }

    @Test
    void 예측_날_수가_배송_더하기_검토보다_짧으면_FORECAST_TOO_SHORT() {
        // 배송 7일 → 14일 치 필요, 예측은 13일
        Result result = latte(daily(13, "40", "50"), 7);

        assertThat(result.reorderPoint()).isNull();
        assertThat(result.basis()).containsEntry("reason", "FORECAST_TOO_SHORT")
                .containsEntry("requiredDays", 14).containsEntry("availableDays", 13);
    }

    @Test
    void 중간에_빈_날이_있으면_거기까지만_이어진_것으로_본다() {
        // 3일째 카푸치노 예측이 없다 → 이어진 날은 2일
        Map<LocalDate, DailyForecast> cappuccino = daily(14, "20", "30");
        cappuccino.remove(FROM.plusDays(2));
        Map<LocalDate, DailyForecast> noUpper = daily(14, "40", "50");
        noUpper.put(FROM.plusDays(1), new DailyForecast(new BigDecimal("40"), null));   // 상한이 없는 날도 빈 날

        Result gap = InventoryPolicyCalculator.calculate(Map.of(LATTE, new BigDecimal("200"), CAPPUCCINO, new BigDecimal("150")),
                Map.of(LATTE, daily(14, "40", "50"), CAPPUCCINO, cappuccino), FROM, 2, NOW);
        Result upperMissing = latte(noUpper, 2);

        assertThat(gap.basis()).containsEntry("reason", "FORECAST_TOO_SHORT").containsEntry("availableDays", 2);
        assertThat(upperMissing.basis()).containsEntry("reason", "FORECAST_TOO_SHORT").containsEntry("availableDays", 1);
    }

    @Test
    void 음수_예측은_0으로_바꾸지_않고_그날_예측이_없는_것으로_본다() {
        // 3일째 예측이 음수 → 이어진 날은 2일
        Map<LocalDate, DailyForecast> negativePredicted = daily(14, "40", "50");
        negativePredicted.put(FROM.plusDays(2), new DailyForecast(new BigDecimal("-1"), new BigDecimal("50")));
        // 2일째 상한이 음수 → 이어진 날은 1일
        Map<LocalDate, DailyForecast> negativeUpper = daily(14, "40", "50");
        negativeUpper.put(FROM.plusDays(1), new DailyForecast(new BigDecimal("40"), new BigDecimal("-0.01")));

        assertThat(latte(negativePredicted, 2).basis()).containsEntry("reason", "FORECAST_TOO_SHORT").containsEntry("availableDays", 2);
        assertThat(latte(negativeUpper, 2).basis()).containsEntry("reason", "FORECAST_TOO_SHORT").containsEntry("availableDays", 1);
        // 필요한 기간 내내 음수뿐이면 예측이 없는 메뉴다
        Result allNegative = latte(daily(14, "-5", "-1"), 2);
        assertThat(allNegative.reorderPoint()).isNull();
        assertThat(allNegative.basis()).containsEntry("reason", "NO_FORECAST").containsEntry("menusWithoutForecast", List.of(LATTE));
    }

    @Test
    void 쓰는_메뉴가_없으면_배송_기간보다_먼저_NO_USAGE() {
        assertThat(InventoryPolicyCalculator.calculate(Map.of(), Map.of(), FROM, null, NOW).basis())
                .containsEntry("reason", "NO_USAGE");
    }

    @Test
    void 사유만_정한_결과도_만들_수_있다() {
        // 주 거래처가 없는 품목처럼 부르는 쪽이 판단한 사유
        Result result = Result.notCalculated(InventoryPolicyCalculator.Reason.NO_SUPPLIER, NOW);

        assertThat(result.calculated()).isFalse();
        assertThat(result.basis()).containsExactly(Map.entry("reason", "NO_SUPPLIER"), Map.entry("calculatedAt", NOW.toString()));
    }

    @Test
    void 배송_기간이_음수면_잘못_부른_것이다() {
        assertThatThrownBy(() -> latte(daily(14, "40", "50"), -1)).isInstanceOf(IllegalArgumentException.class);
    }
}
