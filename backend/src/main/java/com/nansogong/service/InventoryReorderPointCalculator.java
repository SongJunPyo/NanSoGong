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
 *        자동 기준 = 95% 분위수(실제)
 *   ③ 둘 다 아니면 미산정 (reason NOT_ENOUGH_HISTORY)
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

    public static final String REASON_NOT_ENOUGH_HISTORY = "NOT_ENOUGH_HISTORY";

    private static final int QTY_SCALE = 3;
    private static final int CALC_SCALE = 10;

    private InventoryReorderPointCalculator() {
    }

    public enum Method {
        FORECAST_ERROR,   // 예상 소모 + 예측 오차 95% 분위수
        ACTUAL_USAGE      // 과거 실제 소모 95% 분위수 (예측 표본이 모자랄 때)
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
            BigDecimal auto = scale(quantile(samples.stream().map(Sample::actual).toList(), QUANTILE));
            basis.put("method", Method.ACTUAL_USAGE.name());
            basis.put("autoReorderPoint", auto);
            basis.put("actualUseP95", auto);
            putSamples(basis, samples);
            return new Result(auto, basis);
        }
        basis.put("reason", REASON_NOT_ENOUGH_HISTORY);
        basis.put("sampleCount", samples.size());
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
