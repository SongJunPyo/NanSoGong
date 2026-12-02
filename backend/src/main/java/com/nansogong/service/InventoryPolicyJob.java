package com.nansogong.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 재고 운영 기준 매일 산정 작업 (구현-3-3, #118): 매일 04:30 (Asia/Seoul) 그리고 서버가 켜질 때 한 번,
 * 모든 매장의 사용 중 품목 기준(발주 검토 기준 · 목표 확보 수량 · 근거)을 다시 계산한다. 규칙은 InventoryPolicyService.
 * - 매장마다 따로 커밋한다. 한 매장이 실패해도 나머지는 계속하고, 실패한 매장은 마지막 기준을 그대로 둔다
 * - 서버가 켜질 때는 재고 부족 알림 작업(InventoryStockAlertJob)보다 먼저 돈다 (@Order): 알림이 새 기준으로 판단하게.
 *   매일 회차는 다음 10분 알림 회차에 반영된다
 * - 04:30 은 수요예측 저장(#93, 아직 없음) 뒤를 가정한 시각이다. 예측 저장 시각이 정해지면 그 뒤로 맞춘다
 * - 서버가 여러 대여도 한 대에서만 돈다. 서버 시작 때 실행이 실패해도 시작을 막지 않는다
 *
 * app.inventory.policy-job-enabled=false 면 등록하지 않는다 (기본 true: application.yml · AppProperties.Inventory,
 * 테스트는 src/test/resources/config/application.yml 에서 끈다).
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.policy-job-enabled", havingValue = "true", matchIfMissing = true)
public class InventoryPolicyJob {

    private final InventoryPolicyService inventoryPolicyService;

    @Scheduled(cron = "0 30 4 * * *", zone = "Asia/Seoul")
    @EventListener(ApplicationReadyEvent.class)
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @SchedulerLock(name = "inventoryPolicy", lockAtMostFor = "PT30M")
    public void refreshPolicies() {
        int calculated = 0;
        int notCalculated = 0;
        int failed = 0;
        try {
            for (Long storeId : inventoryPolicyService.storeIds()) {
                try {
                    InventoryPolicyService.RefreshResult result = inventoryPolicyService.refresh(storeId);
                    calculated += result.calculated();
                    notCalculated += result.notCalculated();
                } catch (RuntimeException e) {
                    failed++;
                    log.warn("재고 운영 기준 산정 실패 (마지막 기준 유지): storeId={}", storeId, e);
                }
            }
        } catch (RuntimeException e) {
            log.warn("재고 운영 기준 작업 실패 (다음 회차에 다시 한다)", e);
            return;
        }
        log.info("재고 운영 기준: 산정 {}개, 기준 없음 {}개, 실패 매장 {}곳", calculated, notCalculated, failed);
    }
}
