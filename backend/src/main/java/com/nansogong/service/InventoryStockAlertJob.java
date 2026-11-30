package com.nansogong.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 재고 부족 알림 작업 (구현-3-8, #142): 1시간마다(매시 10분) 모든 매장의 부족 품목 알림을 저장하고, 풀린 알림을 만료한다.
 * 규칙은 InventoryStockAlertService. 서버가 여러 대여도 한 대에서만 돈다.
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

    @Scheduled(cron = "0 10 * * * *", zone = "Asia/Seoul")
    @SchedulerLock(name = "inventoryStockAlert", lockAtMostFor = "PT30M")
    public void refreshAlerts() {
        InventoryStockAlertService.Result result = inventoryStockAlertService.refreshAll();
        if (result.shortage() + result.expired() + result.failed() > 0) {
            log.info("재고 부족 알림: 부족 품목 {}개, 만료 {}건, 실패 {}건", result.shortage(), result.expired(), result.failed());
        }
    }
}
