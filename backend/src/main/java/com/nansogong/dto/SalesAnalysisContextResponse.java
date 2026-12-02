package com.nansogong.dto;

import com.nansogong.model.ExpenseCategory;
import com.nansogong.model.SalesAnalysisMissing;
import com.nansogong.model.SalesProfitMissing;
import com.nansogong.model.SalesProfitStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 매출 AI 원인 분석 · 운영 제안 맥락 (#247, SalesAnalysisContextService.context).
 * 에이전트가 GET /internal/ai-jobs/{jobId}/sales-analysis-context 응답에 담는다 (검토 대기 제안 목록은 에이전트가 붙인다).
 * 증감률 · 비율은 모두 여기서 계산해 준다: Python 은 문장에 이 숫자만 쓴다.
 * 모르는 값은 0 이 아니라 null 이다. 원본 거래 · 비용 메모 · 개인정보는 넣지 않는다.
 *
 * @param dataAsOf      맥락에 반영된 매출 · 비용 자료의 기준 시각 (한국 시간 offset). 결과의 오래됨 판단에 쓴다.
 *                      반영된 자료가 하나도 없으면 맥락을 읽은 시각
 * @param period        분석 기간
 * @param comparePeriod 비교 기간. 주지 않았으면 null (아래 compare… · …Change 도 모두 null)
 * @param sales         분석 기간 매출
 * @param compareSales  비교 기간 매출
 * @param salesChange   분석 − 비교 증감 (매출액 · 주문 수 · 객단가)
 * @param weekdays      요일별 하루 평균 (월 → 일). 두 기간 모두 받은 날이 없는 요일은 줄이 없다
 * @param profit        분석 기간 예상 이익 · 원가 · 비용
 * @param compareProfit 비교 기간 예상 이익 · 원가 · 비용
 * @param profitChange  분석 − 비교 증감
 * @param missing       부족한 자료 코드 (없으면 빈 목록)
 */
@Schema(name = "SalesAnalysisContext")
public record SalesAnalysisContextResponse(
        OffsetDateTime dataAsOf,
        Period period,
        Period comparePeriod,
        Sales sales,
        Sales compareSales,
        SalesChange salesChange,
        List<Weekday> weekdays,
        Profit profit,
        Profit compareProfit,
        ProfitChange profitChange,
        List<SalesAnalysisMissing> missing
) {

    /**
     * @param days             양 끝 포함 일수
     * @param receivedDays     판매 자료를 받은 날 수
     * @param notReceivedDates 판매 자료를 받지 못한 날 (날짜 순)
     */
    @Schema(name = "SalesAnalysisPeriod")
    public record Period(LocalDate from, LocalDate to, int days, int receivedDays, List<LocalDate> notReceivedDates) {}

    /**
     * 매출 보기(/sales/summary)와 같은 기준 (domain.md 매출 집계).
     *
     * @param totals 기간 합계. 받은 날이 하나도 없으면 값이 모두 null
     * @param daily  날짜별. 받지 못한 날은 금액 · 건수가 null
     */
    @Schema(name = "SalesAnalysisSales")
    public record Sales(SalesSummaryResponse.Totals totals, List<Daily> daily) {}

    @Schema(name = "SalesAnalysisDaily")
    public record Daily(LocalDate date, BigDecimal salesAmount, Long orderCount) {}

    /** 매출 보기의 비교와 같은 값 (증감률 % 소수 첫째 자리, 비교 쪽이 0 이거나 없으면 null) */
    @Schema(name = "SalesAnalysisSalesChange")
    public record SalesChange(SalesSummaryResponse.Change salesAmount, SalesSummaryResponse.Change orderCount,
                              SalesSummaryResponse.Change averageOrderValue) {}

    /**
     * 요일 하나의 하루 평균. 받은 날만으로 나눈다 (받지 못한 날을 0 으로 보지 않는다).
     * 증감은 반올림한 평균끼리 계산한다 (문장의 숫자가 보이는 평균과 맞게).
     *
     * @param days                 분석 기간 중 그 요일에 받은 날 수
     * @param averageSales         하루 평균 매출 (원 단위 반올림). 받은 날이 없으면 null
     * @param averageOrders        하루 평균 주문 수 (소수 둘째 자리 반올림). 받은 날이 없으면 null
     * @param compareDays          비교 기간 중 그 요일에 받은 날 수. 비교 기간이 없으면 null
     * @param averageSalesChange   하루 평균 매출 증감. 어느 한쪽이 없으면 금액 · 비율 null
     * @param averageOrdersChange  하루 평균 주문 수 증감
     */
    @Schema(name = "SalesAnalysisWeekday")
    public record Weekday(DayOfWeek dayOfWeek, int days, BigDecimal averageSales, BigDecimal averageOrders,
                          Integer compareDays, BigDecimal compareAverageSales, BigDecimal compareAverageOrders,
                          SalesSummaryResponse.Change averageSalesChange, SalesSummaryResponse.Change averageOrdersChange) {}

    /**
     * 예상 이익(/sales/profit)과 같은 값. 비용 건별 내역 · 메모는 넣지 않는다.
     *
     * @param unconfirmed 비용 입력을 확인하지 않은 달 · 분류
     * @param assumptions 추정 가정 · 반영하지 않은 범위 (원인 설명에서 단정하지 않게)
     */
    @Schema(name = "SalesAnalysisProfit")
    public record Profit(SalesProfitStatus status, List<SalesProfitMissing> missing, BigDecimal salesAmount,
                         BigDecimal expectedProfit, BigDecimal profitRate, BigDecimal costRate,
                         SalesProfitResponse.Material material, BigDecimal operatingCost, BigDecimal totalCost,
                         List<SalesProfitResponse.Category> categories, List<Unconfirmed> unconfirmed,
                         List<String> assumptions) {}

    @Schema(name = "SalesAnalysisUnconfirmed")
    public record Unconfirmed(LocalDate month, ExpenseCategory category) {}

    /**
     * @param expectedProfit  예상 이익 증감. 어느 한쪽이 null 이면 금액 · 비율 null. 비율은 비교 쪽 절댓값이 아니라 그대로 나눈다
     *                        (비교가 손실이면 부호가 뒤집힐 수 있어 비율은 비교 쪽이 양수일 때만 준다)
     * @param materialCost    재료 원가 증감
     * @param operatingCost   운영 비용 증감
     * @param costRatePoint   원가율 차이 (%p, 분석 − 비교). 어느 한쪽이 null 이면 null
     * @param profitRatePoint 이익률 차이 (%p)
     */
    @Schema(name = "SalesAnalysisProfitChange")
    public record ProfitChange(SalesSummaryResponse.Change expectedProfit, SalesSummaryResponse.Change materialCost,
                               SalesSummaryResponse.Change operatingCost, BigDecimal costRatePoint,
                               BigDecimal profitRatePoint) {}
}
