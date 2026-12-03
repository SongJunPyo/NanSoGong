package com.nansogong.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 기간 매출 (#52 매출 집계 기준, UF-17 1 ~ 3단계). 날짜는 한국 영업일이다.
 * 받지 못한 날은 0 이 아니라 null 이다: 받은 범위는 receivedFrom(첫 판매일) ~ syncedUntil(POS 마지막 동기화)
 *
 * @param totals     기준 기간 합계. 기간에 받은 날이 하나도 없으면 값이 모두 null
 * @param comparison 비교 기간을 주지 않으면 null
 * @param trend      groupBy 단위의 추이 (기간 순서, HOUR 는 0 ~ 23시)
 */
public record SalesSummaryResponse(
        LocalDate from,
        LocalDate to,
        SalesGroupBy groupBy,
        Totals totals,
        Comparison comparison,
        List<Bucket> trend,
        LocalDate receivedFrom,
        Instant syncedUntil,
        List<IntegrationConnectionResponse> connections,
        Overview overview,
        SalesPaymentSummaryResponse payments
) {
    public SalesSummaryResponse(LocalDate from, LocalDate to, SalesGroupBy groupBy, Totals totals,
                                Comparison comparison, List<Bucket> trend, LocalDate receivedFrom,
                                Instant syncedUntil, List<IntegrationConnectionResponse> connections, Overview overview) {
        this(from, to, groupBy, totals, comparison, trend, receivedFrom, syncedUntil, connections, overview, null);
    }

    /** 기존 내부 호출의 생성 계약을 유지한다. 확장 자료가 없으면 미확인이다. */
    public SalesSummaryResponse(LocalDate from, LocalDate to, SalesGroupBy groupBy, Totals totals,
                                Comparison comparison, List<Bucket> trend, LocalDate receivedFrom,
                                Instant syncedUntil, List<IntegrationConnectionResponse> connections) {
        this(from, to, groupBy, totals, comparison, trend, receivedFrom, syncedUntil, connections, null);
    }

    public record Overview(List<OrderType> orderTypes, List<AverageBucket> weekdayAverages,
                           List<AverageBucket> hourAverages, int receivedDays) {}

    public record OrderType(String type, long orderCount, BigDecimal share) {}

    /** 수신된 날짜만 분모로 쓴다. 날짜가 없으면 평균은 null이다. 주문 평균은 소수 첫째 자리다. */
    public record AverageBucket(Integer weekday, Integer hour, BigDecimal salesAmount,
                                BigDecimal orderCount, int receivedDays) {}

    /**
     * 매출 합계. 금액은 원 단위 반올림.
     *
     * @param salesAmount       매출액 (줄 금액에서 취소 수량만큼 뺀 순매출, 할인 반영 후)
     * @param orderCount        주문 건수 (모든 줄이 전부 취소된 주문은 빼고, 부분 취소 주문은 센다)
     * @param averageOrderValue 객단가 = 매출액 ÷ 주문 건수. 0건이면 null
     * @param discountAmount    매출액에 들어간 할인 (취소된 수량의 할인은 빼고)
     * @param canceledAmount    취소로 뺀 금액 = 줄 금액 합계 − 매출액
     */
    @Schema(name = "SalesTotals")
    public record Totals(BigDecimal salesAmount, Long orderCount, BigDecimal averageOrderValue,
                         BigDecimal discountAmount, BigDecimal canceledAmount) {

        public static final Totals NOT_RECEIVED = new Totals(null, null, null, null, null);
    }

    /** 비교 기간의 합계와 기준 기간 − 비교 기간 증감 */
    @Schema(name = "SalesComparison")
    public record Comparison(LocalDate from, LocalDate to, Totals totals,
                             Change salesAmount, Change orderCount, Change averageOrderValue) {}

    /**
     * @param amount 기준 − 비교. 어느 한쪽이 null 이면 null
     * @param rate   증감률 % (소수 첫째 자리) = amount ÷ 비교 × 100. 비교가 0 이거나 null 이면 null ('비교 불가')
     */
    @Schema(name = "SalesChange")
    public record Change(BigDecimal amount, BigDecimal rate) {}

    /**
     * 추이 한 칸. 받지 못한 칸은 금액 · 건수가 null.
     *
     * @param start DAY 는 그날, WEEK 는 그 주 월요일(기간 밖일 수 있다), MONTH 는 그달 1일. HOUR 는 null
     * @param hour  HOUR 일 때 0 ~ 23. 그 밖에는 null
     */
    @Schema(name = "SalesTrendBucket")
    public record Bucket(LocalDate start, Integer hour, BigDecimal salesAmount, Long orderCount) {}
}
