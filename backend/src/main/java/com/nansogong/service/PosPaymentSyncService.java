package com.nansogong.service;

import com.nansogong.dto.PosPayment;
import com.nansogong.repository.SalesPaymentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.util.Collection;

/**
 * 토스 결제를 sales_payment 에 저장한다 (#449). 매출 화면의 총 결제금액 · 환불금액이 이 기록을 쓴다.
 * <ul>
 *   <li>주문 수집 · 주문 웹훅 뒤: 결제 기록이 없는 주문(또는 취소됐는데 승인 결제가 남은 주문)만 토스에 결제를 묻는다.
 *       매일 수집은 최근 7일을 다시 읽으므로, 실패한 주문은 그 안에서 다시 묻는다</li>
 *   <li>결제 승인 · 취소 웹훅: 본문의 결제를 바로 반영한다. 주문을 아직 받지 않았으면 건너뛴다 (주문 완료 때 묻는다)</li>
 * </ul>
 * 결제 조회 실패는 판매 저장 · 수집 완료일을 막지 않는다 (로그만 남긴다).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PosPaymentSyncService {

    private final PosPaymentClient client;
    private final SalesPaymentRepository payments;

    /** 주문들 중 결제를 다시 물어야 하는 것만 조회해 저장한다. 저장하지 못한 주문 수를 돌려준다 */
    public int syncForOrders(Long integrationId, String merchantId, Collection<String> externalOrderIds) {
        int failed = 0;
        for (String orderId : payments.ordersNeedingPayments(integrationId, externalOrderIds)) {
            try {
                var order = payments.findOrder(integrationId, orderId).orElse(null);
                if (order == null) continue;
                for (PosPayment payment : client.fetchByOrder(merchantId, orderId)) {
                    payments.upsert(order, payment);
                }
            } catch (RuntimeException e) {
                failed++;
                log.warn("토스 결제를 저장하지 못함: integrationId={}, orderId={}, error={}",
                        integrationId, orderId, e.getClass().getSimpleName());
            }
        }
        return failed;
    }

    /** 결제 승인 · 취소 웹훅의 결제 하나 (data.payment) */
    public void saveFromEvent(Long integrationId, JsonNode payment) {
        PosPayment parsed = PosPaymentClient.toPayment(payment).orElse(null);
        if (parsed == null) {
            log.warn("토스 결제 웹훅을 결제 기록으로 바꾸지 못해 건너뜀: integrationId={}", integrationId);
            return;
        }
        payments.findOrder(integrationId, parsed.externalOrderId())
                .ifPresent(order -> payments.upsert(order, parsed));
    }
}
