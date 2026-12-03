package com.nansogong.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 발주 검토 기준(부족 기준) 자동 계산 (#327). DB · 다른 서비스를 쓰지 않는 계산만 모았다 (표본 · 예상 소모는 부르는 쪽이 넘긴다).
 * <pre>
 *   보호 기간 n      = 주 거래처 배송 기간 + 여유 일수 (부르는 쪽이 정한다)
 *   표본 하나        = 과거 시작일 d 부터 n 일: 실제 소모(재고 장부) · 그 기간이 시작되기 전에 만든 예측의 예상 소모
 *   ① 예측 표본이 {@value #MIN_SAMPLES}개 이상이고 지금 예상 소모 E(n)가 있으면 (FORECAST_ERROR)
 *        자동 기준 = E(n) + max(0, 95% 분위수(실제 − 예측))
 *   ② 아니면 실제 소모 표본이 {@value #MIN_SAMPLES}개 이상이면 (ACTUAL_USAGE, #327 임시 기준)
 *        자동 기준 = 95% 분위수(실제) + 예측 없는 신메뉴 몫 (부르는 쪽이 채운 양, 과거 기록에 없어서)
 *   처음 시작하는 품목 (표본이 {@value #MIN_SAMPLES}개가 되기 전):
 *   ③ 판매 기록이 {@value #MIN_EARLY_DAYS}일 이상이면 (EARLY_MAX_USE)
 *        자동 기준 = 지금까지 하루 최대 소모 × 보호 기간 (보수적으로)
 *   ④ 아니면 사장님이 넣은 하루 예상 사용량이 있으면 (OWNER_ESTIMATE)
 *        자동 기준 = 하루 예상 사용량 × 보호 기간 × {@link #OWNER_SAFETY_FACTOR}
 *   ⑤ 모두 아니면 미산정 (reason NOT_ENOUGH_HISTORY)
 * 표본이 {@value #MIN_SAMPLES}개가 되면 ① · ② 로 저절로 바뀐다.
 * </pre>
 * 분위수는 선형 보간(type 7)이다. 수량은 소수 셋째 자리에서 반올림한다 (item.reorder_point DECIMAL(19,3)).
 */
public final class InventoryReorderPointCalculator {

    /** 분위수를 믿을 수 있는 최소 표본 수. 기간이 겹친 표본이라 넉넉히 잡았다 */
    public static final int MIN_SAMPLES = 28;
    public static final double QUANTILE = 0.95;
    /** 모델이 한 번에 예측하는 날 수. 보호 기간이 이보다 길면 지금 예측으로 E(n)을 구할 수 없다 */
    public static final int MAX_FORECAST_DAYS = 14;
    /** 여유 일수 상한 (item.reorder_buffer_days CHECK) */
    public static final int MAX_BUFFER_DAYS = 7;

    /** 처음 시작하는 품목: 하루 최대 소모로 계산하기 시작하는 판매 기록 일수 */
    public static final int MIN_EARLY_DAYS = 7;
    /** 사장님 예상 하루 사용량에 곱하는 여유 배수 (예상이 빗나갈 몫) */
    public static final BigDecimal OWNER_SAFETY_FACTOR = new BigDecimal("1.5");

    public static final String REASON_NOT_ENOUGH_HISTORY = "NOT_ENOUGH_HISTORY";

    private static final int QTY_SCALE = 3;
    private static final int CALC_SCALE = 10;

    private InventoryReorderPointCalculator() {
    }

    public enum Method {
        FORECAST_ERROR,   // 예상 소모 + 예측 오차 95% 분위수
        ACTUAL_USAGE,     // 과거 실제 소모 95% 분위수 (예측 표본이 모자랄 때)
        EARLY_MAX_USE,    // 처음 시작: 판매 7일 이상, 하루 최대 소모 × 보호 기간
        OWNER_ESTIMATE    // 처음 시작: 사장님 예상 하루 사용량 × 보호 기간 × 1.5
    }

    /**
     * 처음 시작하는 품목의 재료 (관리 단위).
     *
     * @param salesDays        그 품목 첫 판매일부터 마지막 완료일까지 날 수 (판매 없는 날 포함). 판매가 없으면 0
     * @param maxDailyUse      그 기간 하루 최대 소모. 판매가 없으면 null
     * @param expectedDailyUse 사장님이 넣은 하루 예상 사용량 (item.expected_daily_use). 없으면 null
     */
    public record Early(int salesDays, BigDecimal maxDailyUse, BigDecimal expectedDailyUse) {
        public static final Early NONE = new Early(0, null, null);
    }

    /**
     * 과거 시작일 하나의 표본 (관리 단위).
     *
     * @param actual   그 기간 실제 소모 (재고 장부 판매 − 취소)
     * @param forecast 그 기간이 시작되기 전에 만든 예측의 예상 소모. 쓰는 메뉴 중 하나라도 예측이 비면 null
     */
    public record Sample(LocalDate start, BigDecimal actual, BigDecimal forecast) {
    }

    /** 계산 결과. 정하지 못했으면 autoReorderPoint 가 null 이고 basis 에 reason 이 있다 */
    public record Result(BigDecimal autoReorderPoint, Map<String, Object> basis) {
    }

    /**
     * @param protectionDays 보호 기간 (근거 protectionDays 에 남긴다. 표본은 부르는 쪽이 같은 길이로 만든다)
     * @param expectedUse    오늘부터 보호 기간의 예상 소모. 지금 예측으로 구할 수 없으면 null (일부 메뉴 예측 누락 · 14일 초과)
     * @param samples        과거 같은 길이 기간의 표본 (시작일 순서는 상관없다)
     */
    public static Result calculate(int protectionDays, BigDecimal expectedUse, List<Sample> samples) {
        return calculate(protectionDays, expectedUse, samples, Early.NONE);
    }

    /** early: 처음 시작하는 품목의 재료 (표본이 모자랄 때만 쓴다) */
    public static Result calculate(int protectionDays, BigDecimal expectedUse, List<Sample> samples, Early early) {
        return calculate(protectionDays, expectedUse, samples, early, null);
    }

    /**
     * newMenuUse: 예측 없는 신메뉴 몫 (부르는 쪽이 채운 양). ② 과거 실제 소모로 넘어가면 더한다 (과거 기록에 그 메뉴 소모가 거의 없다).
     * ① 은 부르는 쪽이 이미 expectedUse 에 넣었으므로 더하지 않는다. null 이면 0
     */
    public static Result calculate(int protectionDays, BigDecimal expectedUse, List<Sample> samples, Early early, BigDecimal newMenuUse) {
        Map<String, Object> basis = new LinkedHashMap<>();
        basis.put("protectionDays", protectionDays);
        List<Sample> withForecast = samples.stream().filter(s -> s.forecast() != null).toList();
        if (expectedUse != null && withForecast.size() >= MIN_SAMPLES) {
            BigDecimal errorP95 = quantile(withForecast.stream().map(s -> s.actual().subtract(s.forecast())).toList(), QUANTILE)
                    .max(BigDecimal.ZERO);
            BigDecimal auto = scale(expectedUse.add(errorP95));
            basis.put("method", Method.FORECAST_ERROR.name());
            basis.put("autoReorderPoint", auto);
            basis.put("expectedUse", scale(expectedUse));
            basis.put("errorP95", scale(errorP95));
            putSamples(basis, withForecast);
            return new Result(auto, basis);
        }
        if (samples.size() >= MIN_SAMPLES) {
            BigDecimal p95 = scale(quantile(samples.stream().map(Sample::actual).toList(), QUANTILE));
            boolean addNew = newMenuUse != null && newMenuUse.signum() > 0;
            BigDecimal auto = addNew ? scale(p95.add(newMenuUse)) : p95;
            basis.put("method", Method.ACTUAL_USAGE.name());
            basis.put("autoReorderPoint", auto);
            basis.put("actualUseP95", p95);
            if (addNew) {
                basis.put("newMenuUse", scale(newMenuUse));
            }
            putSamples(basis, samples);
            return new Result(auto, basis);
        }
        BigDecimal days = BigDecimal.valueOf(protectionDays);
        if (early.salesDays() >= MIN_EARLY_DAYS && early.maxDailyUse() != null) {
            BigDecimal auto = scale(early.maxDailyUse().multiply(days));
            basis.put("method", Method.EARLY_MAX_USE.name());
            basis.put("autoReorderPoint", auto);
            basis.put("salesDays", early.salesDays());
            basis.put("maxDailyUse", scale(early.maxDailyUse()));
            return new Result(auto, basis);
        }
        if (early.expectedDailyUse() != null) {
            BigDecimal auto = scale(early.expectedDailyUse().multiply(days).multiply(OWNER_SAFETY_FACTOR));
            basis.put("method", Method.OWNER_ESTIMATE.name());
            basis.put("autoReorderPoint", auto);
            basis.put("salesDays", early.salesDays());
            basis.put("expectedDailyUse", scale(early.expectedDailyUse()));
            basis.put("safetyFactor", OWNER_SAFETY_FACTOR);
            return new Result(auto, basis);
        }
        basis.put("reason", REASON_NOT_ENOUGH_HISTORY);
        basis.put("sampleCount", samples.size());
        basis.put("salesDays", early.salesDays());
        return new Result(null, basis);
    }

    /** p 분위수 (선형 보간, type 7): 정렬 후 h = (n − 1)p, x[⌊h⌋] + (h − ⌊h⌋)(x[⌊h⌋ + 1] − x[⌊h⌋]) */
    public static BigDecimal quantile(List<BigDecimal> values, double p) {
        if (values.isEmpty()) {
            throw new IllegalArgumentException("분위수를 구할 값이 없습니다");
        }
        List<BigDecimal> sorted = values.stream().map(Objects::requireNonNull).sorted(Comparator.naturalOrder()).toList();
        BigDecimal h = BigDecimal.valueOf(sorted.size() - 1L).multiply(BigDecimal.valueOf(p));
        int low = h.intValue();
        BigDecimal fraction = h.subtract(BigDecimal.valueOf(low));
        BigDecimal base = sorted.get(low);
        if (low + 1 >= sorted.size() || fraction.signum() == 0) {
            return base;
        }
        return base.add(fraction.multiply(sorted.get(low + 1).subtract(base))).setScale(CALC_SCALE, RoundingMode.HALF_UP).stripTrailingZeros();
    }

    private static void putSamples(Map<String, Object> basis, List<Sample> samples) {
        basis.put("sampleCount", samples.size());
        samples.stream().map(Sample::start).min(Comparator.naturalOrder()).ifPresent(d -> basis.put("sampleFrom", d.toString()));
        samples.stream().map(Sample::start).max(Comparator.naturalOrder()).ifPresent(d -> basis.put("sampleTo", d.toString()));
    }

    private static BigDecimal scale(BigDecimal value) {
        return value.setScale(QTY_SCALE, RoundingMode.HALF_UP);
    }
}
