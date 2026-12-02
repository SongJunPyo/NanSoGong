package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 매출 캘린더에서 고른 날의 상세 (UF-17 4단계).
 *
 * @param previousDay          전일 대비
 * @param sameWeekdayLastWeek  지난주 같은 요일 대비
 * @param hours                0 ~ 23시 매출 (주문 시각의 한국 시간)
 */
public record SalesDayResponse(
        LocalDate date,
        SalesSummaryResponse.Totals totals,
        SalesSummaryResponse.Comparison previousDay,
        SalesSummaryResponse.Comparison sameWeekdayLastWeek,
        List<SalesSummaryResponse.Bucket> hours,
        LocalDate receivedFrom,
        Instant syncedUntil,
        List<IntegrationConnectionResponse> connections,
        Payments payments
) {
    /** 결제 기록 기준이다. 판매 순매출·수집 완료·부분 환불 반영액을 뜻하지 않는다. */
    public record Payments(boolean available, String basis, List<PaymentMethod> methods) {}

    public record PaymentMethod(String method, BigDecimal approvedAmount, BigDecimal canceledAmount,
                                long approvedCount, long canceledCount) {}
}
