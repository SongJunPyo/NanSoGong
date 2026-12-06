package com.nansogong.dto;

import com.nansogong.model.ExpenseAllocation;
import com.nansogong.model.ExpenseCategory;
import com.nansogong.model.ExpenseSource;
import com.nansogong.model.SalesCostMissingReason;
import com.nansogong.model.SalesProfitMissing;
import com.nansogong.model.SalesProfitStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 예상 이익 (GET /api/stores/{storeId}/sales/profit, 구현-5-5, #174).
 * 기준은 docs/rules/domain.md 예상 이익. 금액은 원 단위, 비율은 % (소수 첫째 자리). 알 수 없는 값은 0 이 아니라 null 이다.
 * 매출 · 재료 원가 · 운영 비용은 원가율 · 비용 구성(/sales/costs)과 같은 값이다.
 *
 * @param asOf               조회 기준 시각 (나중에 들어온 취소 · 비용 수정으로 지난 숫자가 바뀔 수 있다)
 * @param expectedProfit     예상 이익 = 매출액 − 재료 원가 − 운영 비용 (반올림한 값끼리). 음수면 손실. 확인 불가면 null
 * @param profitRate         이익률 = 예상 이익 ÷ 매출액(부가세 포함) × 100 (%, 소수 첫째 자리). 손실이면 음수.
 *                           상태가 CONFIRMED 가 아니거나(비용 미확인 · 확인 불가) 매출이 0 이하면 null
 * @param status             예상 이익 상태
 * @param missing            빠졌거나 확인되지 않은 항목 (없으면 빈 목록)
 * @param salesAmount        기간 매출액 (매출 집계 기준). 받은 날이 하루도 없으면 null
 * @param salesFullyReceived 기간의 모든 날 판매 자료를 받았는지
 * @param receivedFrom       받은 범위 시작 (첫 판매 영업일)
 * @param syncedUntil        POS 마지막 동기화 시각 (받은 범위 끝)
 * @param material           판매 기준 추정 재료 · 포장재 원가 (레시피의 포장 · 배달 전용 줄 포함)
 * @param operatingCost      운영 비용 합계 (입력된 비용 기준, 기간 배분 후)
 * @param costRate           원가율 = 재료 원가 ÷ 매출액 (원가율 · 비용 구성과 같은 값). 재료 원가가 null 이거나 매출 0 이면 null
 * @param totalCost          총비용 = 재료 원가 + 운영 비용. 재료 원가가 null 이면 null
 * @param categories         운영 비용 분류별 (5개 모두)
 * @param expenses           계산에 반영된 비용 내역 (APPLIED 비용 건별, 분류 · 적용 시작일 · 번호 순)
 * @param unconfirmed       조회에 걸친 달 중 비용 입력을 확인하지 않은 달 · 분류
 * @param basis              적용 기준 (날짜 · 배분 · 반올림)
 * @param assumptions        추정 가정 · 반영하지 않은 범위
 */
public record SalesProfitResponse(
        LocalDate from,
        LocalDate to,
        Instant asOf,
        BigDecimal expectedProfit,
        BigDecimal profitRate,
        SalesProfitStatus status,
        List<SalesProfitMissing> missing,
        BigDecimal salesAmount,
        boolean salesFullyReceived,
        LocalDate receivedFrom,
        Instant syncedUntil,
        Material material,
        BigDecimal operatingCost,
        BigDecimal costRate,
        BigDecimal totalCost,
        List<Category> categories,
        List<Expense> expenses,
        List<ExpenseConfirmationResponse> unconfirmed,
        List<String> basis,
        List<String> assumptions
) {

    /**
     * @param amount            재료 원가. 판매 자료를 모두 받았고 대상 판매의 원가가 모두 확인됐을 때만, 아니면 null
     * @param confirmedAmount   원가가 확인된 판매만의 재료 원가 (참고용, 늘 있음)
     * @param share             총비용 중 비중. 총비용이 null 이거나 0 이면 null
     * @param coverageRate      판매 수량 기준 원가 반영률. 대상 판매가 없으면 null
     * @param confirmedQuantity 원가가 확인된 남은 판매 수량
     * @param targetQuantity    반영률 대상 남은 판매 수량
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

    /**
     * 계산에 반영된 비용 한 건.
     * 건별 반영액은 건마다 원 단위로 반올림한 값이라, 건별 합이 분류 합계(반올림 전 값을 더한 뒤 한 번 반올림)와 1원쯤 다를 수 있다.
     *
     * @param amount        비용 원래 금액 (배분 전)
     * @param periodStart   적용 시작일 (ON_DATE 는 발생일)
     * @param periodEnd     적용 종료일
     * @param bankDate      연결된 출금의 한국 시간 출금일 (없으면 null)
     * @param appliedAmount 이 조회 기간에 반영된 금액 (EVEN: 금액 × 겹친 일수 ÷ 전체 일수, ON_DATE: 발생일이 기간 안이면 전액)
     */
    public record Expense(Long expenseId, ExpenseCategory category, BigDecimal amount, LocalDate periodStart,
                          LocalDate periodEnd, ExpenseAllocation allocation, ExpenseSource source, LocalDate bankDate,
                          String memo, BigDecimal appliedAmount) {}
}
