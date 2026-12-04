package com.nansogong.service;

import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.dto.PosIntegrationRef;
import com.nansogong.dto.SalesSaveResult;
import com.nansogong.model.IntegrationStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.Set;

/** 토스 주문을 끝 페이지까지 저장한 뒤에만 판매 수집 완료일을 기록한다. */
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
        IntegrationConnectionResponse connection = integrations.getPosConnection(storeId, integrationId);
        if (connection.status() == IntegrationStatus.DISCONNECTED || connection.externalStoreId() == null) {
            throw new IllegalStateException("판매를 수집할 POS 연동이 아닙니다");
        }
        LocalDate today = LocalDate.now(KST);
        Instant to = today.atStartOfDay(KST).toInstant();
        String cursor = null;
        Set<String> seen = new HashSet<>();
        for (int page = 0; page < MAX_PAGES; page++) {
            PosOrderClient.Page batch = orders.fetch(connection.externalStoreId(), to, cursor);
            SalesSaveResult saved = sales.saveOrders(storeId, integrationId, batch.orders());
            if (!saved.failedOrderIds().isEmpty()) {
                throw new IllegalStateException("일부 판매 주문을 저장하지 못했습니다");
            }
            String next = batch.nextCursor();
            if (next == null) {
                integrations.recordSalesCompleteThrough(storeId, integrationId, today.minusDays(1));
                return;
            }
            if (!seen.add(next)) throw new IllegalStateException("토스 주문 커서가 반복됩니다");
            cursor = next;
        }
        throw new IllegalStateException("토스 주문 페이지 한도를 넘었습니다");
    }
}
