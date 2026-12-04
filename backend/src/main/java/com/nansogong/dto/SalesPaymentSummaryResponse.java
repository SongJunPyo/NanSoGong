package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 저장된 POS 결제 기록의 합계다. 판매 순매출이나 은행의 실제 환불 입금을 뜻하지 않는다. */
public record SalesPaymentSummaryResponse(String basis, Totals totals, Comparison comparison) {

    /**
     * RECEIVED도 전체 수집 완료를 보증하지 않는다. 기록이 없는 주문·부분 환불·잘못된 기록은 합계를 확정하지 않는다.
     * paymentAmount는 현재 승인 상태의 합계, refundAmount는 결제 취소가 확인된 기록의 합계다.
     */
    public record Totals(Status status, BigDecimal paymentAmount, BigDecimal refundAmount,
                         long recordCount, long orderCount, long coveredOrderCount) {}

    public record Comparison(LocalDate from, LocalDate to, Totals totals,
                             SalesSummaryResponse.Change paymentAmount, SalesSummaryResponse.Change refundAmount) {}

    public enum Status { NOT_RECEIVED, PARTIAL, UNVERIFIED, RECEIVED }
}
