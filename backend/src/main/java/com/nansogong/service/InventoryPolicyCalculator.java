package com.nansogong.service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 재고 운영 기준 계산 (구현-3-3, #118). DB · 다른 서비스를 쓰지 않는 계산만 모았다 (예측 · 사용량 · 배송 기간은 부르는 쪽이 넘긴다).
 * 🚨 item.reorder_point(발주 검토 기준)는 이제 InventoryReorderPointCalculator 가 정한다 (#327). 여기서 쓰는 것은
 *    목표 확보 수량 · 날별 예상 소모(dailyUse) · 소진 예상일이다. 아래 발주 검토 기준 공식과 Result.reorderPoint 는 쓰는 곳이 없다.
 * 공식은 ml/nansogong_ml/replenishment/README.md 3장과 같다.
 * <pre>
 *   예상 소모(d)  = Σ 메뉴 예측(d) × 메뉴 1개 사용량
 *   상한 차이(d)  = Σ 메뉴 (상한 − 예측)(d) × 메뉴 1개 사용량
 *   여유 재고 SS(n) = √Σ 상한 차이² (앞 n일, 날마다 '많이 팔리는 날'이 다 겹치지는 않는다고 본다)
 *   발주 검토 기준 = D(L + E) + SS(L + E)   L = 배송 기간, E = 다음 점검까지 1일
 *   목표 확보 수량 = D(L + R) + SS(L + R)   R = 품목 주문 주기 (item.order_cycle_days, 1 ~ 7, 기본 7)
 * </pre>
 * 데이터가 없으면 0으로 계산하지 않고 두 수량을 비운 채 사유를 돌려준다 (domain.md 발주 · 구매 1).
 * 필요한 기간에 예측이 하루도 없는 메뉴(신메뉴 · 예측 부족 등)는 빼고 계산하고 근거 menusWithoutForecast 에 남긴다.
 * 예측이 있다가 중간에 끊긴 메뉴는 빼지 않는다: 끊긴 날까지만 이어진 것으로 본다.
 * 계산했으면 근거 dailyUse 에 기준일부터의 날별 예상 소모(최대 {@link #DEPLETION_DAYS}일)를 남긴다: 재고 현황이 읽을 때마다
 * 지금 추정 재고에서 빼서 소진 예상일을 구한다 ({@link #depletionDate}, 구현-3-8).
 */
public final class InventoryPolicyCalculator {

    /** R 의 최댓값 · 기본값: 주문 주기 (일). 목표 확보 수량은 (L + R)일 치. R 은 품목마다 1 ~ 7 (item.order_cycle_days) */
    public static final int REVIEW_DAYS = 7;
    /** E: 다음 점검까지 날 수 (매일 점검 = 1). 발주 검토 기준은 (L + E)일 치 */
    public static final int REORDER_EXTRA_DAYS = 1;
    /** 소진 예상일을 찾는 최대 날 수 (데모 · 모델 예측 기간 14일). 이 안에 0이 되지 않으면 소진 예상일을 비운다 */
    public static final int DEPLETION_DAYS = 14;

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
     * 품목 하나의 운영 기준 (주문 주기 기본 {@link #REVIEW_DAYS}일).
     *
     * @param usageByMenu     이 품목을 쓰는 기본 메뉴 → 메뉴 1개당 사용량 (관리 단위). 0 이하는 안 쓰는 것으로 본다
     * @param forecastsByMenu 메뉴 → 날짜별 예측. 기준일 전 · 필요한 날 뒤의 예측은 쓰지 않는다
     * @param from            기준일 (계산하는 날, 이날부터 센다)
     * @param leadTimeDays    주 거래처 배송 기간. 모르면 null. 음수면 잘못 부른 것이다
     */
    public static Result calculate(Map<Long, BigDecimal> usageByMenu, Map<Long, Map<LocalDate, DailyForecast>> forecastsByMenu,
                                   LocalDate from, Integer leadTimeDays, Instant calculatedAt) {
        return calculate(usageByMenu, forecastsByMenu, from, leadTimeDays, REVIEW_DAYS, calculatedAt);
    }

    /**
     * 품목 하나의 운영 기준 (주문 주기를 정해서).
     *
     * @param reviewDays 주문 주기 R (1 ~ {@link #REVIEW_DAYS}). 목표 확보 수량은 (배송 기간 + R)일 치
     */
    public static Result calculate(Map<Long, BigDecimal> usageByMenu, Map<Long, Map<LocalDate, DailyForecast>> forecastsByMenu,
                                   LocalDate from, Integer leadTimeDays, int reviewDays, Instant calculatedAt) {
        if (leadTimeDays != null && leadTimeDays < 0) {
            throw new IllegalArgumentException("배송 기간은 0일 이상이어야 합니다: " + leadTimeDays);
        }
        if (reviewDays < 1 || reviewDays > REVIEW_DAYS) {
            throw new IllegalArgumentException("주문 주기는 1 ~ " + REVIEW_DAYS + "일이어야 합니다: " + reviewDays);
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
        int targetDays = leadTimeDays + reviewDays;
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

        List<BigDecimal[]> days = dailyUse(usage, forecastsByMenu, from, Math.max(requiredDays, DEPLETION_DAYS));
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
        basis.put("reviewDays", reviewDays);
        basis.put("reorderExtraDays", REORDER_EXTRA_DAYS);
        basis.put("reorderPoint", reorderPoint);
        basis.put("targetQty", targetQty);
        basis.put("safetyMethod", "rss");
        basis.put("dailyUse", days.stream().map(day -> scale(day[0])).limit(DEPLETION_DAYS).toList());
        basis.putAll(details);
        basis.put("calculatedAt", calculatedAt.toString());
        return new Result(reorderPoint, targetQty, basis);
    }

    /**
     * 목표 하한 (#485 리뷰): 목표는 최종 검토 기준보다 주문 주기 R일 치만큼 커야 한다.
     * 목표가 검토 기준 이하면 부족인데 필요량(목표 − 재고)이 0 이 되거나, 채운 직후 다시 부족이 된다.
     * 검토 기준과 목표는 계산 방법이 달라서(예측 오차 95% · 실제 소모 95% · 직접 지정 vs 예측 + 여유 재고) 주문 주기가 여유 일수보다 길어도 생길 수 있다.
     * <pre>
     *   하한 = 최종 검토 기준 + (L + R)일 예상 소모 ÷ (L + R) × R      ((s, S) 정책의 S = s + R일 소모)
     *   목표 = max(계산한 목표, 하한)
     * </pre>
     * 목표 · 검토 기준 · 예상 소모 중 하나라도 없으면 목표를 그대로 돌려준다.
     */
    public static BigDecimal raiseTarget(BigDecimal targetQty, BigDecimal reorderPoint, BigDecimal expectedUseTargetDays,
                                         int leadTimeDays, int reviewDays) {
        if (targetQty == null || reorderPoint == null || expectedUseTargetDays == null) {
            return targetQty;
        }
        BigDecimal cycleUse = expectedUseTargetDays.multiply(BigDecimal.valueOf(reviewDays))
                .divide(BigDecimal.valueOf(leadTimeDays + reviewDays), QTY_SCALE, RoundingMode.HALF_UP);
        BigDecimal floor = scale(reorderPoint.add(cycleUse));
        return targetQty.compareTo(floor) >= 0 ? targetQty : floor;
    }

    /**
     * 소진 예상일: 지금 추정 재고에서 오늘부터 날마다 예상 소모(근거 dailyUse)를 빼서 0 이하가 되는 날 (구현-3-8).
     * - 추정 재고가 0 이하 → 오늘 (예측과 관계없이 이미 없다)
     * - 근거에 날별 예상 소모가 없거나(산정 전 · 산정 실패 · 예전 모양) 오늘이 그 기간 밖 → null (모른다)
     * - 기간 안에 0 이 되지 않음 (예상 소모 0 포함) → null
     * 오늘은 남은 시간 비율만큼만 뺀다: 추정 재고에는 오늘 지금까지 팔린 양이 이미 빠져 있다 (하루 치를 다 빼면 밤에는 소진일이 하루 당겨진다).
     * 하루 중 판매가 고르게 일어난다고 본다 (영업시간은 보지 않는다).
     *
     * @param estimatedQty 지금 추정 재고 (기준점이 없으면 null → null)
     * @param basis        품목의 policy_basis (DB JSON 이라 숫자 타입이 섞여 있을 수 있다)
     * @param now          지금 (Asia/Seoul). 날짜가 오늘, 자정까지 남은 비율이 오늘 뺄 몫이다
     */
    public static LocalDate depletionDate(BigDecimal estimatedQty, Map<String, Object> basis, ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        if (estimatedQty == null) {
            return null;
        }
        if (estimatedQty.signum() <= 0) {
            return today;
        }
        if (basis == null || !(basis.get("dailyUse") instanceof List<?> dailyUse) || !(basis.get("forecastFrom") instanceof String fromText)) {
            return null;
        }
        LocalDate from;
        try {
            from = LocalDate.parse(fromText);
        } catch (RuntimeException e) {
            return null;
        }
        long offset = ChronoUnit.DAYS.between(from, today);
        if (offset < 0) {
            return null;
        }
        // 오늘 남은 시간 비율 (0 ~ 1): 자정까지 남은 초 ÷ 하루
        long secondsLeft = Duration.between(now, today.plusDays(1).atStartOfDay(now.getZone())).getSeconds();
        BigDecimal todayLeft = BigDecimal.valueOf(secondsLeft).divide(BigDecimal.valueOf(86_400), 6, RoundingMode.HALF_UP);
        BigDecimal remaining = estimatedQty;
        for (int i = (int) Math.min(offset, dailyUse.size()); i < dailyUse.size(); i++) {
            BigDecimal use = number(dailyUse.get(i));
            if (use == null) {
                return null;
            }
            if (i == offset) {
                use = use.multiply(todayLeft);
            }
            remaining = remaining.subtract(use);
            if (remaining.signum() <= 0) {
                return from.plusDays(i);
            }
        }
        return null;
    }

    private static BigDecimal number(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number || value instanceof String) {
            try {
                return new BigDecimal(value.toString());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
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
