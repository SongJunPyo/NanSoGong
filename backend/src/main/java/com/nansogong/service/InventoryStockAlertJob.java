package com.nansogong.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 재고 부족 알림 작업 (구현-3-8, #142): 10분마다(매시 5 · 15 · 25 … 분) 그리고 서버가 켜질 때 한 번,
 * 모든 매장의 부족 품목 알림을 저장하고 풀린 알림을 만료한다. 규칙은 InventoryStockAlertService.
 * 같은 긴급도면 새 버전을 만들지 않아서 자주 돌아도 알림이 쌓이지 않는다. 서버가 여러 대여도 한 대에서만 돈다.
 * 서버가 켜질 때의 실행은 실패해도 서버 시작을 막지 않는다 (로그만 남기고 다음 회차에 다시 한다).
 *
 * app.inventory.stock-alert-job-enabled=false 면 등록하지 않는다 (기본 true: application.yml · AppProperties.Inventory,
 * 테스트는 src/test/resources/config/application.yml 에서 끈다).
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.stock-alert-job-enabled", havingValue = "true", matchIfMissing = true)
public class InventoryStockAlertJob {

    private final InventoryStockAlertService inventoryStockAlertService;

    @Scheduled(cron = "0 5/10 * * * *", zone = "Asia/Seoul")
    @EventListener(ApplicationReadyEvent.class)
    @SchedulerLock(name = "inventoryStockAlert", lockAtMostFor = "PT9M")
    public void refreshAlerts() {
        try {
            InventoryStockAlertService.Result result = inventoryStockAlertService.refreshAll();
            if (result.shortage() + result.expired() + result.failed() > 0) {
                log.info("재고 부족 알림: 부족 품목 {}개, 만료 {}건, 실패 {}건", result.shortage(), result.expired(), result.failed());
            }
        } catch (RuntimeException e) {
            log.warn("재고 부족 알림 작업 실패 (다음 회차에 다시 한다)", e);
        }
    }
}
