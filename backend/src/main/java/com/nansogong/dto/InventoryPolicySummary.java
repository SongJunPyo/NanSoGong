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
        Instant forecastDataAsOf
) {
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
                instant(basis.get("forecastDataAsOf")));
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
