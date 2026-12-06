package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * POS 결제 1건 (sales_payment 한 행, #449). 토스 결제 응답에서 이 모양으로 바꾸는 일은 PosPaymentClient 가 한다.
 *
 * @param externalPaymentId POS 결제 ID
 * @param externalOrderId   이 결제가 붙은 POS 주문번호
 * @param method            CARD · CASH · EASY_PAY · OTHER
 * @param cardCompany       카드 발급사 이름. 카드가 아니거나 모르면 null
 * @param amount            결제 금액 (0 이상)
 * @param approvedAt        승인 시각
 * @param status            APPROVED · CANCELED (결제 전체 단위. 토스는 부분 취소 상태가 없다)
 * @param canceledAt        취소 시각. 승인 상태면 null
 */
public record PosPayment(
        String externalPaymentId,
        String externalOrderId,
        String method,
        String cardCompany,
        BigDecimal amount,
        Instant approvedAt,
        String status,
        Instant canceledAt
) {
}
