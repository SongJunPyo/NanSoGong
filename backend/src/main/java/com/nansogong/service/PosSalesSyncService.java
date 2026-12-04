package com.nansogong.service;

import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.dto.PosIntegrationRef;
import com.nansogong.model.IntegrationStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * 토스 주문을 끝 페이지까지 저장한 뒤에만 판매 수집 완료일을 기록한다.
 * 조회 범위는 결제 내역 변동 시각 기준으로 (완료일 다음 날 0시, 오늘 0시]. 완료일이 없으면 처음부터 읽는다.
 * 지난 주문의 늦은 취소도 결제 내역 변동 시각이 바뀌므로 이 범위에 들어온다.
 * 바꾸지 못했거나 저장하지 못한 주문이 있어도 나머지 페이지는 끝까지 저장하고, 완료일만 기록하지 않는다.
 * 다음 페이지를 읽기 전마다 연동 상태를 다시 확인해, 수집 중 해제하면 더 읽지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PosSalesSyncService {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final int MAX_PAGES = 1000;

    private final IntegrationService integrations;
    private final PosOrderClient orders;
    private final SalesService sales;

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
        Instant from = complete.map(day -> day.plusDays(1).atStartOfDay(KST).toInstant()).orElse(null);
        Instant to = today.atStartOfDay(KST).toInstant();
        String cursor = null;
        Set<String> seen = new HashSet<>();
        int failed = 0;
        for (int page = 0; page < MAX_PAGES; page++) {
            if (page > 0 && !merchantId.equals(collectableMerchantId(storeId, integrationId))) {
                throw new IllegalStateException("수집 중 POS 연동이 바뀌었습니다");
            }
            PosOrderClient.Page batch = orders.fetch(merchantId, from, to, cursor);
            failed += batch.invalidOrderIds().size();
            if (!batch.orders().isEmpty()) {
                failed += sales.saveOrders(storeId, integrationId, batch.orders()).failedOrderIds().size();
            }
            String next = batch.nextCursor();
            if (next == null) {
                if (failed > 0) {
                    throw new IllegalStateException("판매 주문 " + failed + "건을 저장하지 못해 수집 완료일을 기록하지 않았습니다");
                }
                integrations.recordSalesCompleteThrough(storeId, integrationId, yesterday);
                return;
            }
            if (!seen.add(next)) throw new IllegalStateException("토스 주문 커서가 반복됩니다");
            cursor = next;
        }
        throw new IllegalStateException("토스 주문 페이지 한도를 넘었습니다");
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
