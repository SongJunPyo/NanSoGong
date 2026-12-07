package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 재고 운영 기준의 근거 요약 (item.policy_basis, 구현-3-3 "산정된 기준과 근거를 확인", #118). 재고 현황 응답에 붙는다.
 * 근거는 매일 산정 작업이 저장한 값을 그대로 옮긴다. 없는 키는 null 이다 (데모 데이터처럼 예전 모양이면 leadTimeDays · calculatedAt 만 있을 수 있다).
 *
 * @param reason                 기준을 정하지 못한 사유 (NO_USAGE · NO_SUPPLIER · NO_LEAD_TIME · NO_FORECAST · FORECAST_TOO_SHORT). 정했으면 null
 * @param calculatedAt           산정 시각
 * @param forecastFrom           예측을 읽기 시작한 날 (산정 기준일)
 * @param leadTimeDays           주 거래처 배송 기간 L
 * @param reorderExtraDays       다음 점검까지 E (발주 검토 기준 = L + E 일 치)
 * @param reviewDays             정기 검토 R (목표 확보 수량 = L + R 일 치)
 * @param expectedUseReorderDays L + E 일 예상 소모 (관리 단위)
 * @param safetyStockReorderDays L + E 일 여유 재고
 * @param expectedUseTargetDays  L + R 일 예상 소모
 * @param safetyStockTargetDays  L + R 일 여유 재고
 * @param menusWithoutForecast   예측이 없어 계산에서 뺀 메뉴 번호 (없으면 빈 목록)
 * @param forecastModelVersion   읽은 예측의 모델 버전
 * @param forecastDataAsOf       읽은 예측의 데이터 기준 시각 (예측 쪽에 없으면 null)
 * @param method                 발주 검토 기준을 정한 방법 (#327): FORECAST_ERROR(예상 소모 + 예측 오차 95%) · ACTUAL_USAGE(과거 실제 소모 95%)
 *                               · EARLY_MAX_USE(판매 7일 이상, 하루 최대 소모 × 보호 기간) · OWNER_ESTIMATE(사장님 하루 예상 × 보호 기간 × 1.5)
 * @param autoReorderPoint       매일 산정한 자동 기준 (직접 지정 중에도 갱신된다. 자동으로 돌아가면 이 값을 쓴다)
 * @param protectionDays         보호 기간 = 배송 기간 + 여유 일수
 * @param bufferDays             여유 일수
 * @param expectedUse            보호 기간 예상 소모 (FORECAST_ERROR)
 * @param errorP95               과거 같은 길이 기간 예측 오차의 95% 분위수, 0 이상 (FORECAST_ERROR)
 * @param actualUseP95           과거 같은 길이 기간 실제 소모의 95% 분위수 (ACTUAL_USAGE)
 * @param sampleCount            쓴 과거 표본 수
 * @param sampleFrom             표본 첫 시작일
 * @param sampleTo               표본 마지막 시작일
 * @param usageScope             예상 소모가 반영한 사용량 범위 (ORDER_TYPE_MIX = 기본 메뉴의 주문 유형별 레시피를 최근 판매 비율로 혼합, 옵션 제외)
 * @param errorInSample          과거 예측이 모델 학습 기간과 겹쳐 오차가 실제보다 작을 수 있음
 * @param horizonExceeded        보호 기간이 모델 예측 길이(14일)를 넘어 예측으로 계산하지 못함
 * @param missingMenus           지금 예측이 비어 예상 소모를 구하지 못하게 한 메뉴 번호 (없으면 빈 목록)
 * @param targetReason           목표 확보 수량을 정하지 못한 사유 (NO_FORECAST · FORECAST_TOO_SHORT). 정했으면 null
 * @param leadTimeSource         배송 기간 출처: MANUAL(거래처에 넣은 값) · RECEIPTS(최근 입고 기록 중앙값) · DEFAULT(모름, 기본 1일 가정)
 * @param leadTimeOrderCount     RECEIPTS 일 때 계산에 쓴 발주 수
 * @param salesDays              처음 시작하는 품목: 첫 판매일부터 마지막 완료일까지 날 수 (EARLY_MAX_USE · OWNER_ESTIMATE · NOT_ENOUGH_HISTORY)
 * @param maxDailyUse            EARLY_MAX_USE: 그 기간 하루 최대 소모
 * @param expectedDailyUse       OWNER_ESTIMATE: 사장님 하루 예상 사용량
 * @param safetyFactor           OWNER_ESTIMATE: 여유 배수 (1.5)
 * @param filledMenus            예측이 없어 몫을 채운 메뉴 (하루 판매 추정 × 1개 사용량 × 보호 기간 × 1.5). 없으면 빈 목록
 * @param newMenuUse             ACTUAL_USAGE 에 더한 예측 없는 신메뉴 몫 (과거 기록에 없어서)
 */
public record InventoryPolicySummary(
        String reason,
        Instant calculatedAt,
        LocalDate forecastFrom,
        Integer leadTimeDays,
        Integer reorderExtraDays,
        Integer reviewDays,
        BigDecimal expectedUseReorderDays,
        BigDecimal safetyStockReorderDays,
        BigDecimal expectedUseTargetDays,
        BigDecimal safetyStockTargetDays,
        List<Long> menusWithoutForecast,
        String forecastModelVersion,
        Instant forecastDataAsOf,
        String method,
        BigDecimal autoReorderPoint,
        Integer protectionDays,
        Integer bufferDays,
        BigDecimal expectedUse,
        BigDecimal errorP95,
        BigDecimal actualUseP95,
        Integer sampleCount,
        LocalDate sampleFrom,
        LocalDate sampleTo,
        String usageScope,
        boolean errorInSample,
        boolean horizonExceeded,
        List<Long> missingMenus,
        String targetReason,
        String leadTimeSource,
        Integer leadTimeOrderCount,
        Integer salesDays,
        BigDecimal maxDailyUse,
        BigDecimal expectedDailyUse,
        BigDecimal safetyFactor,
        List<FilledMenu> filledMenus,
        BigDecimal newMenuUse
) {
    /**
     * 몫을 채운 메뉴 하나.
     *
     * @param source       SALES = 최근 14일 하루 최대 판매량, OWNER = 메뉴의 하루 예상 판매량
     * @param firstSaleDay SALES 신메뉴의 첫 판매일 (없으면 null)
     */
    public record FilledMenu(Long menuId, Integer dailyQty, String source, LocalDate firstSaleDay) {
    }

    /** 근거가 없으면 (산정 전) null */
    public static InventoryPolicySummary from(Map<String, Object> basis) {
        if (basis == null || basis.isEmpty()) {
            return null;
        }
        return new InventoryPolicySummary(
                text(basis.get("reason")),
                instant(basis.get("calculatedAt")),
                date(basis.get("forecastFrom")),
                integer(basis.get("leadTimeDays")),
                integer(basis.get("reorderExtraDays")),
                integer(basis.get("reviewDays")),
                decimal(basis.get("expectedUseReorderDays")),
                decimal(basis.get("safetyStockReorderDays")),
                decimal(basis.get("expectedUseTargetDays")),
                decimal(basis.get("safetyStockTargetDays")),
                basis.get("menusWithoutForecast") instanceof List<?> ids
                        ? ids.stream().map(InventoryPolicySummary::decimal).filter(java.util.Objects::nonNull).map(BigDecimal::longValue).toList()
                        : List.of(),
                text(basis.get("forecastModelVersion")),
                instant(basis.get("forecastDataAsOf")),
                text(basis.get("method")),
                decimal(basis.get("autoReorderPoint")),
                integer(basis.get("protectionDays")),
                integer(basis.get("bufferDays")),
                decimal(basis.get("expectedUse")),
                decimal(basis.get("errorP95")),
                decimal(basis.get("actualUseP95")),
                integer(basis.get("sampleCount")),
                date(basis.get("sampleFrom")),
                date(basis.get("sampleTo")),
                text(basis.get("usageScope")),
                Boolean.TRUE.equals(basis.get("errorInSample")),
                Boolean.TRUE.equals(basis.get("horizonExceeded")),
                ids(basis.get("missingMenus")),
                text(basis.get("targetReason")),
                text(basis.get("leadTimeSource")),
                integer(basis.get("leadTimeOrderCount")),
                integer(basis.get("salesDays")),
                decimal(basis.get("maxDailyUse")),
                decimal(basis.get("expectedDailyUse")),
                decimal(basis.get("safetyFactor")),
                filledMenus(basis.get("filledMenus")),
                decimal(basis.get("newMenuUse")));
    }

    private static List<FilledMenu> filledMenus(Object value) {
        if (!(value instanceof List<?> rows)) {
            return List.of();
        }
        return rows.stream().filter(Map.class::isInstance).map(Map.class::cast)
                .map(row -> new FilledMenu(integer(row.get("menuId")) == null ? null : decimal(row.get("menuId")).longValue(),
                        integer(row.get("dailyQty")), text(row.get("source")), date(row.get("firstSaleDay"))))
                .toList();
    }

    private static List<Long> ids(Object value) {
        return value instanceof List<?> ids
                ? ids.stream().map(InventoryPolicySummary::decimal).filter(java.util.Objects::nonNull).map(BigDecimal::longValue).toList()
                : List.of();
    }

    // DB JSON 에서 읽은 값이라 타입이 섞여 있을 수 있다 (Integer · Double · String). 읽을 수 없으면 null

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private static BigDecimal decimal(Object value) {
        if (value instanceof BigDecimal d) {
            return d;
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

    private static Integer integer(Object value) {
        BigDecimal d = decimal(value);
        return d == null ? null : d.intValue();
    }

    private static Instant instant(Object value) {
        try {
            return value == null ? null : Instant.parse(value.toString());
        } catch (RuntimeException e) {
            return null;   // 데모 데이터의 now()::text 처럼 ISO 가 아닌 글자
        }
    }

    private static LocalDate date(Object value) {
        try {
            return value == null ? null : LocalDate.parse(value.toString());
        } catch (RuntimeException e) {
            return null;
        }
    }
}
