package com.nansogong.service;

import com.nansogong.dto.PosPayment;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 토스 결제를 sales_payment 에 저장한다 (#449). 매출 화면의 총 결제금액 · 환불금액이 이 기록을 쓴다.
 * <ul>
 *   <li>주문 수집 · 주문 웹훅 뒤: 완료 주문은 결제 수단 변경을 복구하기 위해 다시 묻는다.
 *       취소 주문은 기록이 없거나 승인 결제가 남았을 때 묻는다. 매일 수집은 최근 7일을 다시 읽는다</li>
 *   <li>결제 승인 · 취소 웹훅: 본문의 결제를 바로 반영한다. 주문을 아직 받지 않았으면 건너뛴다 (주문 완료 때 묻는다)</li>
 * </ul>
 * 결제 조회 실패는 판매 저장 · 수집 완료일을 막지 않는다 (로그만 남긴다).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PosPaymentSyncService {
    private static final int MAX_CONSECUTIVE_FAILURES = 3;
    private static final long REQUEST_INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(100);

    private final PosPaymentClient client;
    private final SalesService sales;

    /** 한 번의 매일 수집에서 페이지를 넘어 공유하는 호출 상태. 매장별로 새로 만든다. */
    public static class SyncAttempt {
        private int consecutiveFailures;
        private boolean stopped;
        private long nextRequestAt;
        private final Set<String> checkedOrderIds = new HashSet<>();

        private void pace() {
            long remaining = nextRequestAt - System.nanoTime();
            if (remaining > 0) {
                try {
                    TimeUnit.NANOSECONDS.sleep(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("토스 결제 조회 대기가 중단됐습니다", e);
                }
            }
            nextRequestAt = System.nanoTime() + REQUEST_INTERVAL_NANOS;
        }
    }

    /** 주문들 중 결제를 다시 물어야 하는 것만 조회해 저장한다. 실패한 조회 수를 돌려준다 */
    public int syncForOrders(Long integrationId, String merchantId, Collection<String> externalOrderIds) {
        return syncForOrders(integrationId, merchantId, externalOrderIds, new SyncAttempt());
    }

    public int syncForOrders(Long integrationId, String merchantId, Collection<String> externalOrderIds, SyncAttempt attempt) {
        int failed = 0;
        if (attempt.stopped) return 0;
        List<String> candidates = sales.ordersNeedingPayments(integrationId, List.copyOf(externalOrderIds));
        for (String orderId : candidates) {
            if (attempt.stopped) break;
            if (!attempt.checkedOrderIds.add(orderId)) continue;
            try {
                // 토스 Open API는 매장별 최대 100개 토큰, 초당 10개씩 충전한다.
                attempt.pace();
                for (PosPayment payment : client.fetchByOrder(merchantId, orderId)) {
                    sales.savePayment(integrationId, payment);
                }
                attempt.consecutiveFailures = 0;
            } catch (RuntimeException e) {
                failed++;
                if (++attempt.consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) attempt.stopped = true;
                log.warn("토스 결제를 저장하지 못함: integrationId={}, orderId={}, error={}",
                        integrationId, orderId, e.getClass().getSimpleName());
                if (attempt.stopped) log.warn("토스 결제 조회가 연속 {}회 실패해 이번 수집의 나머지 조회를 멈춤: integrationId={}",
                        attempt.consecutiveFailures, integrationId);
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
        sales.savePayment(integrationId, parsed);
    }
}
