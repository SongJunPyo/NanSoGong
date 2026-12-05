package com.nansogong.service;

import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.dto.PosIntegrationRef;
import com.nansogong.dto.PosOrder;
import com.nansogong.model.IntegrationStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 토스 주문을 끝 페이지까지 저장한 뒤에만 판매 수집 완료일을 기록한다.
 * 조회 범위는 결제 내역 변동 시각 기준으로 [완료일 다음 날 − 7일 0시, 오늘 0시). 완료일이 없으면 처음부터 읽는다.
 * 결제 취소는 결제 내역 변동 시각을 바꾸므로 범위에 들어온다. 결제는 그대로 두고 주문만 취소하면 이 시각이 바뀌는지
 * 토스 문서에 없어서, 최근 7일을 겹쳐 다시 읽어 그 안의 주문 취소를 받는다. 다시 받은 주문은 판매 저장이 중복 없이
 * 늘어난 취소 수량만 반영한다. 7일보다 늦은 주문 취소는 토스 주문 취소 웹훅(#353)으로 받는다.
 * 판매 입력으로 바꾸지 못한 주문은 다시 받아도 계속 실패하므로 로그만 남기고 완료일을 막지 않는다 (PosOrderClient).
 * 저장하지 못한 주문이 있으면 나머지 페이지는 끝까지 저장하고, 완료일만 기록하지 않는다 (다음 수집에서 다시 받는다).
 * 다음 페이지를 읽기 전마다 연동 상태를 다시 확인해, 수집 중 해제하면 더 읽지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PosSalesSyncService {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final int MAX_PAGES = 1000;
    /** 완료일 앞으로 겹쳐 다시 읽는 날 수 (주문만 늦게 취소된 경우를 받으려고) */
    private static final int RECHECK_DAYS = 7;

    private final IntegrationService integrations;
    private final PosOrderClient orders;
    private final SalesService sales;
    private final PosPaymentSyncService payments;

    public void syncAll() {
        for (PosIntegrationRef ref : integrations.getPosIntegrationsToSync()) {
            try {
                sync(ref.storeId(), ref.integrationId());
            } catch (RuntimeException e) {
                log.warn("토스 판매 수집 실패: storeId={}, integrationId={}, error={}",
                        ref.storeId(), ref.integrationId(), e.getClass().getSimpleName());
            }
        }
    }

    public void sync(Long storeId, Long integrationId) {
        String merchantId = collectableMerchantId(storeId, integrationId);
        LocalDate today = LocalDate.now(KST);
        LocalDate yesterday = today.minusDays(1);
        Optional<LocalDate> complete = integrations.posSalesCompleteThrough(storeId, integrationId);
        if (complete.filter(day -> !day.isBefore(yesterday)).isPresent()) {
            return;   // 이미 어제까지 받았다
        }
        Instant from = complete.map(day -> day.plusDays(1).minusDays(RECHECK_DAYS).atStartOfDay(KST).toInstant()).orElse(null);
        Instant to = today.atStartOfDay(KST).toInstant();
        String cursor = null;
        Set<String> seen = new HashSet<>();
        int failed = 0;
        int skipped = 0;
        PosPaymentSyncService.SyncAttempt paymentAttempt = new PosPaymentSyncService.SyncAttempt();
        for (int page = 0; page < MAX_PAGES; page++) {
            if (page > 0 && !merchantId.equals(collectableMerchantId(storeId, integrationId))) {
                throw new IllegalStateException("수집 중 POS 연동이 바뀌었습니다");
            }
            PosOrderClient.Page batch = orders.fetch(merchantId, from, to, cursor);
            skipped += batch.invalidOrderIds().size();
            if (!batch.orders().isEmpty()) {
                failed += sales.saveOrders(storeId, integrationId, batch.orders()).failedOrderIds().size();
                // 결제 기록 (#449). 실패해도 완료일은 막지 않는다. 완료 주문은 다음 수집에서 다시 확인한다.
                payments.syncForOrders(integrationId, merchantId,
                        batch.orders().stream().map(PosOrder::externalOrderId).toList(), paymentAttempt);
            }
            String next = batch.nextCursor();
            if (next == null) {
                if (failed > 0) {
                    throw new IllegalStateException("판매 주문 " + failed + "건을 저장하지 못해 수집 완료일을 기록하지 않았습니다");
                }
                if (skipped > 0) {
                    log.warn("판매 입력으로 바꾸지 못한 토스 주문 {}건을 빼고 수집 완료: storeId={}, integrationId={}",
                            skipped, storeId, integrationId);
                }
                integrations.recordSalesCompleteThrough(storeId, integrationId, yesterday);
                return;
            }
            if (!seen.add(next)) throw new IllegalStateException("토스 주문 커서가 반복됩니다");
            cursor = next;
        }
        throw new IllegalStateException("토스 주문 페이지 한도를 넘었습니다");
    }

    /**
     * 주문 완료 · 취소 웹훅의 주문 하나를 판매로 저장한다 (#353). 매일 수집과 같은 저장이라 같은 주문을 다시 받아도 중복되지 않는다.
     * 수집 완료일은 바꾸지 않는다 (매일 수집이 그대로 채운다). 진행 중인 주문이면 저장하지 않는다.
     *
     * @throws IllegalStateException 조회 · 저장 실패 (웹훅이 실패로 답해 토스가 다시 보낸다)
     */
    public void syncOrder(Long storeId, Long integrationId, String orderId) {
        String merchantId = collectableMerchantId(storeId, integrationId);
        orders.fetchOne(merchantId, orderId).ifPresent(order -> {
            if (!sales.saveOrders(storeId, integrationId, List.of(order)).failedOrderIds().isEmpty()) {
                throw new IllegalStateException("토스 주문을 판매로 저장하지 못했습니다");
            }
            payments.syncForOrders(integrationId, merchantId, List.of(orderId));   // 결제 기록 (#449). 실패해도 웹훅은 성공
        });
    }

    /** 해제하지 않은 POS 연동의 토스 매장 ID. 해제했거나 매장 ID 가 없으면 실패한다 */
    private String collectableMerchantId(Long storeId, Long integrationId) {
        IntegrationConnectionResponse connection = integrations.getPosConnection(storeId, integrationId);
        if (connection.status() == IntegrationStatus.DISCONNECTED || connection.externalStoreId() == null) {
            throw new IllegalStateException("판매를 수집할 POS 연동이 아닙니다");
        }
        return connection.externalStoreId();
    }
}
