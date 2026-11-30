package com.nansogong.service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 재고 운영 기준 계산 (구현-3-3, #118). DB · 다른 서비스를 쓰지 않는 계산만 모았다 (예측 · 사용량 · 배송 기간은 부르는 쪽이 넘긴다).
 * 공식은 ml/nansogong_ml/replenishment/README.md 3장과 같다.
 * <pre>
 *   예상 소모(d)  = Σ 메뉴 예측(d) × 메뉴 1개 사용량
 *   상한 차이(d)  = Σ 메뉴 (상한 − 예측)(d) × 메뉴 1개 사용량
 *   여유 재고 SS(n) = √Σ 상한 차이² (앞 n일, 날마다 '많이 팔리는 날'이 다 겹치지는 않는다고 본다)
 *   발주 검토 기준 = D(L + E) + SS(L + E)   L = 배송 기간, E = 다음 점검까지 1일
 *   목표 확보 수량 = D(L + R) + SS(L + R)   R = 정기 검토 7일
 * </pre>
 * 데이터가 없으면 0으로 계산하지 않고 두 수량을 비운 채 사유를 돌려준다 (domain.md 발주 · 구매 1).
 * 필요한 기간에 예측이 하루도 없는 메뉴(신메뉴 · 예측 부족 등)는 빼고 계산하고 근거 menusWithoutForecast 에 남긴다.
 * 예측이 있다가 중간에 끊긴 메뉴는 빼지 않는다: 끊긴 날까지만 이어진 것으로 본다.
 */
public final class InventoryPolicyCalculator {

    /** R: 정기 검토 주기 (일). 목표 확보 수량은 (L + R)일 치 */
    public static final int REVIEW_DAYS = 7;
    /** E: 다음 점검까지 날 수 (매일 점검 = 1). 발주 검토 기준은 (L + E)일 치 */
    public static final int REORDER_EXTRA_DAYS = 1;

    private static final int QTY_SCALE = 3;   // item.reorder_point · target_qty 는 DECIMAL(19,3)
    private static final MathContext SQRT_CONTEXT = MathContext.DECIMAL64;

    private InventoryPolicyCalculator() {
    }

    /** 기준을 정하지 못한 사유 (policy_basis.reason) */
    public enum Reason {
        NO_USAGE,            // 이 품목을 쓰는 메뉴 레시피가 없다 (판매로 줄지 않아 예측으로 판단할 수 없다)
        NO_SUPPLIER,         // 주 거래처가 없다 (부르는 쪽이 판단)
        NO_LEAD_TIME,        // 주 거래처의 배송 기간을 모른다
        NO_FORECAST,         // 쓰는 메뉴 모두 필요한 기간에 예측이 하루도 없다
        FORECAST_TOO_SHORT   // 예측이 이어지는 날 수가 L + R 보다 짧다
    }

    /** 메뉴 하나의 하루 예측 (판매 수량). 상한이 없거나 음수가 있으면 그날은 예측이 없는 것으로 본다 */
    public record DailyForecast(BigDecimal predictedQty, BigDecimal upperQty) {
    }

    /** 계산 결과. 정하지 못했으면 두 수량이 null 이고 basis 에 reason 이 있다 */
    public record Result(BigDecimal reorderPoint, BigDecimal targetQty, Map<String, Object> basis) {

        public static Result notCalculated(Reason reason, Instant calculatedAt) {
            return notCalculated(reason, calculatedAt, Map.of());
        }

        static Result notCalculated(Reason reason, Instant calculatedAt, Map<String, Object> details) {
            Map<String, Object> basis = new LinkedHashMap<>();
            basis.put("reason", reason.name());
            basis.putAll(details);
            basis.put("calculatedAt", calculatedAt.toString());
            return new Result(null, null, basis);
        }

        public boolean calculated() {
            return reorderPoint != null;
        }
    }

    /**
     * 품목 하나의 운영 기준.
     *
     * @param usageByMenu     이 품목을 쓰는 기본 메뉴 → 메뉴 1개당 사용량 (관리 단위). 0 이하는 안 쓰는 것으로 본다
     * @param forecastsByMenu 메뉴 → 날짜별 예측. 기준일 전 · 필요한 날 뒤의 예측은 쓰지 않는다
     * @param from            기준일 (계산하는 날, 이날부터 센다)
     * @param leadTimeDays    주 거래처 배송 기간. 모르면 null. 음수면 잘못 부른 것이다
     */
    public static Result calculate(Map<Long, BigDecimal> usageByMenu, Map<Long, Map<LocalDate, DailyForecast>> forecastsByMenu,
                                   LocalDate from, Integer leadTimeDays, Instant calculatedAt) {
        if (leadTimeDays != null && leadTimeDays < 0) {
            throw new IllegalArgumentException("배송 기간은 0일 이상이어야 합니다: " + leadTimeDays);
        }
        Map<Long, BigDecimal> usage = new LinkedHashMap<>();
        usageByMenu.forEach((menuId, qty) -> {
            if (qty != null && qty.signum() > 0) {
                usage.put(menuId, qty);
            }
        });
        if (usage.isEmpty()) {
            return Result.notCalculated(Reason.NO_USAGE, calculatedAt);
        }
        if (leadTimeDays == null) {
            return Result.notCalculated(Reason.NO_LEAD_TIME, calculatedAt);
        }

        int reorderDays = leadTimeDays + REORDER_EXTRA_DAYS;
        int targetDays = leadTimeDays + REVIEW_DAYS;
        int requiredDays = Math.max(reorderDays, targetDays);

        // 필요한 기간에 예측이 하루도 없는 메뉴(신메뉴 · 예측 부족 등)는 빼고 계산하고, 근거에 남긴다
        List<Long> menusWithoutForecast = new ArrayList<>();
        usage.keySet().removeIf(menuId -> {
            boolean none = !hasForecast(forecastsByMenu.getOrDefault(menuId, Map.of()), from, requiredDays);
            if (none) {
                menusWithoutForecast.add(menuId);
            }
            return none;
        });
        menusWithoutForecast.sort(null);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("forecastFrom", from.toString());
        if (!menusWithoutForecast.isEmpty()) {
            details.put("menusWithoutForecast", menusWithoutForecast);
        }
        if (usage.isEmpty()) {
            return Result.notCalculated(Reason.NO_FORECAST, calculatedAt, details);
        }

        List<BigDecimal[]> days = dailyUse(usage, forecastsByMenu, from, requiredDays);
        if (days.size() < requiredDays) {
            details.put("requiredDays", requiredDays);
            details.put("availableDays", days.size());
            return Result.notCalculated(Reason.FORECAST_TOO_SHORT, calculatedAt, details);
        }

        BigDecimal useReorder = expectedUse(days, reorderDays);
        BigDecimal useTarget = expectedUse(days, targetDays);
        BigDecimal safetyReorder = safetyStock(days, reorderDays);
        BigDecimal safetyTarget = safetyStock(days, targetDays);
        BigDecimal reorderPoint = scale(useReorder.add(safetyReorder));
        BigDecimal targetQty = scale(useTarget.add(safetyTarget));

        Map<String, Object> basis = new LinkedHashMap<>();
        basis.put("expectedUseReorderDays", scale(useReorder));
        basis.put("expectedUseTargetDays", scale(useTarget));
        basis.put("safetyStockReorderDays", scale(safetyReorder));
        basis.put("safetyStockTargetDays", scale(safetyTarget));
        basis.put("leadTimeDays", leadTimeDays);
        basis.put("reviewDays", REVIEW_DAYS);
        basis.put("reorderExtraDays", REORDER_EXTRA_DAYS);
        basis.put("reorderPoint", reorderPoint);
        basis.put("targetQty", targetQty);
        basis.put("safetyMethod", "rss");
        basis.putAll(details);
        basis.put("calculatedAt", calculatedAt.toString());
        return new Result(reorderPoint, targetQty, basis);
    }

    /**
     * 기준일부터 하루씩 [예상 소모, 상한 차이] 를 최대 maxDays 일. 쓰는 메뉴 중 하나라도 그날 쓸 수 있는 예측({@link #usable})이 없으면 거기서 멈춘다
     * (빈 날을 건너뛰거나 0으로 채우지 않는다). 상한이 예측보다 작으면 차이를 0으로 본다.
     */
    private static List<BigDecimal[]> dailyUse(Map<Long, BigDecimal> usage, Map<Long, Map<LocalDate, DailyForecast>> forecastsByMenu,
                                               LocalDate from, int maxDays) {
        List<BigDecimal[]> days = new ArrayList<>();
        for (int i = 0; i < maxDays; i++) {
            LocalDate date = from.plusDays(i);
            BigDecimal expected = BigDecimal.ZERO;
            BigDecimal deviation = BigDecimal.ZERO;
            for (Map.Entry<Long, BigDecimal> menu : usage.entrySet()) {
                DailyForecast forecast = forecastsByMenu.getOrDefault(menu.getKey(), Map.of()).get(date);
                if (!usable(forecast)) {
                    return days;
                }
                BigDecimal upperGap = forecast.upperQty().subtract(forecast.predictedQty()).max(BigDecimal.ZERO);
                expected = expected.add(forecast.predictedQty().multiply(menu.getValue()));
                deviation = deviation.add(upperGap.multiply(menu.getValue()));
            }
            days.add(new BigDecimal[]{expected, deviation});
        }
        return days;
    }

    /** 기준일부터 days 일 중 하루라도 쓸 수 있는 예측({@link #usable})이 있는가 */
    private static boolean hasForecast(Map<LocalDate, DailyForecast> forecasts, LocalDate from, int days) {
        for (int i = 0; i < days; i++) {
            if (usable(forecasts.get(from.plusDays(i)))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 계산에 쓸 수 있는 하루 예측인가: 예측 · 상한이 모두 있고 0 이상.
     * 음수는 잘못된 데이터다. 0으로 바꾸지 않고 그날 예측이 없는 것으로 본다 (모델은 음수를 내지 않지만 DB 에 CHECK 가 없다)
     */
    private static boolean usable(DailyForecast forecast) {
        return forecast != null
                && forecast.predictedQty() != null && forecast.predictedQty().signum() >= 0
                && forecast.upperQty() != null && forecast.upperQty().signum() >= 0;
    }

    private static BigDecimal expectedUse(List<BigDecimal[]> days, int n) {
        return days.subList(0, n).stream().map(day -> day[0]).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** √Σ(상한 차이²), 앞 n일 */
    private static BigDecimal safetyStock(List<BigDecimal[]> days, int n) {
        BigDecimal sumOfSquares = days.subList(0, n).stream().map(day -> day[1].multiply(day[1])).reduce(BigDecimal.ZERO, BigDecimal::add);
        return sumOfSquares.sqrt(SQRT_CONTEXT);
    }

    private static BigDecimal scale(BigDecimal value) {
        return value.setScale(QTY_SCALE, RoundingMode.HALF_UP);
    }
}
