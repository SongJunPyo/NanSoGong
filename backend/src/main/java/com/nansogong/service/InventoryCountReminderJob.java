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
 * 주간 재고 정비 알림 작업 (UF-11 1단계): 매주 월요일 09:00 (Asia/Seoul) 그리고 서버가 켜질 때 한 번,
 * 모든 매장에 이번 주 정비 알림을 만든다. 규칙은 InventoryCountReminderService.
 * - 서버가 켜질 때는 놓친 이번 주 알림을 채운다 (이미 있으면 그대로라 여러 번 켜도 한 주에 하나)
 * - 서버가 여러 대여도 한 대에서만 돈다. 서버 시작 때 실행이 실패해도 시작을 막지 않는다
 *
 * app.inventory.count-reminder-job-enabled=false 면 등록하지 않는다 (기본 true: application.yml · AppProperties.Inventory,
 * 테스트는 src/test/resources/config/application.yml 에서 끈다).
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.count-reminder-job-enabled", havingValue = "true", matchIfMissing = true)
public class InventoryCountReminderJob {

    private final InventoryCountReminderService inventoryCountReminderService;

    @Scheduled(cron = "0 0 9 * * MON", zone = "Asia/Seoul")
    @EventListener(ApplicationReadyEvent.class)
    @SchedulerLock(name = "inventoryCountReminder", lockAtMostFor = "PT30M")
    public void remind() {
        try {
            InventoryCountReminderService.Result result = inventoryCountReminderService.refreshAll();
            log.info("주간 재고 정비 알림: 새로 {}건, 건너뜀 {}곳, 실패 {}곳", result.created(), result.skipped(), result.failed());
        } catch (RuntimeException e) {
            log.warn("주간 재고 정비 알림 작업 실패 (다음 회차에 다시 한다)", e);
        }
    }
}
