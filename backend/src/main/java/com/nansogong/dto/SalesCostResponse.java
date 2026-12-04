package com.nansogong.dto;

import com.nansogong.model.ExpenseCategory;
import com.nansogong.model.SalesCostMissingReason;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 원가율 · 비용 구성 (GET /api/stores/{storeId}/sales/costs, 구현-5-4, #140).
 * 기준은 docs/rules/domain.md 원가율 · 비용 구성. 금액은 원 단위, 비율은 % (소수 첫째 자리).
 * 알 수 없는 값은 0 이 아니라 null 이다.
 *
 * @param asOf               조회 기준 시각
 * @param salesAmount        기간 매출액 (매출 집계 기준). 받은 날이 하루도 없으면 null
 * @param salesFullyReceived 기간의 모든 날 판매 자료를 받았는지 (매출 집계 10)
 * @param receivedFrom       받은 범위 시작 (첫 판매 영업일)
 * @param syncedUntil        POS 마지막 동기화 시각 (받은 범위 끝)
 * @param costRate           원가율 = 재료 원가 ÷ 매출액. 재료 원가가 null 이거나 매출 0 이면 null
 * @param material           판매 기준 추정 재료 · 포장재 원가 (레시피의 포장 · 배달 전용 줄 포함)
 * @param operatingCost      운영 비용 합계 (입력된 비용 기준, 기간 배분 후)
 * @param totalCost          총비용 = 재료 원가 + 운영 비용. 재료 원가가 null 이면 null
 * @param categories         운영 비용 분류별 (5개 모두)
 * @param unconfirmed        조회에 걸친 달 중 비용 입력을 확인하지 않은 달 · 분류
 * @param assumptions        추정 가정 · 반영하지 않은 범위 안내
 */
public record SalesCostResponse(
        LocalDate from,
        LocalDate to,
        Instant asOf,
        BigDecimal salesAmount,
        boolean salesFullyReceived,
        LocalDate receivedFrom,
        Instant syncedUntil,
        BigDecimal costRate,
        Material material,
        BigDecimal operatingCost,
        BigDecimal totalCost,
        List<Category> categories,
        List<ExpenseConfirmationResponse> unconfirmed,
        List<String> assumptions
) {

    /**
     * @param amount            재료 원가. 판매 자료를 모두 받았고 대상 판매의 원가가 모두 확인됐을 때만, 아니면 null
     * @param confirmedAmount   원가가 확인된 판매만의 재료 원가 (참고용, 늘 있음)
     * @param share             총비용 중 비중. 총비용이 null 이거나 0 이면 null
     * @param coverageRate      판매 수량 기준 원가 반영률. 대상 판매가 없으면 null
     * @param confirmedQuantity 원가가 확인된 남은 판매 수량
     * @param targetQuantity    반영률 대상 남은 판매 수량 (전부 취소 · 재고 안 쓰는 메뉴 제외)
     * @param missingItems      사유별 원가 미확인 판매 항목 수
     */
    public record Material(BigDecimal amount, BigDecimal confirmedAmount, BigDecimal share, BigDecimal coverageRate,
                           long confirmedQuantity, long targetQuantity, Map<SalesCostMissingReason, Long> missingItems) {}

    /**
     * @param amount    기간에 배분된 금액
     * @param share     총비용 중 비중. 총비용이 null 이거나 0 이면 null
     * @param confirmed 조회에 걸친 모든 달에서 이 분류의 입력을 확인했는지 (입력 확인 · 해당 없음)
     */
    public record Category(ExpenseCategory category, BigDecimal amount, BigDecimal share, boolean confirmed) {}
}
