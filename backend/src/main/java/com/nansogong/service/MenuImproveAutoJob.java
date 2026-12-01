package com.nansogong.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 메뉴 개선 추천 정기 자동 생성 작업 (#193): 매일 05:00 (한국 시간) 모든 매장. 규칙은 MenuImproveAutoService.
 * 서버가 여러 대여도 한 대에서만 돈다. 실패해도 다음 날 다시 한다.
 *
 * app.menu.improve-auto-job-enabled=false 면 등록하지 않는다 (기본 true: application.yml,
 * 테스트는 src/test/resources/config/application.yml 에서 끈다).
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.menu.improve-auto-job-enabled", havingValue = "true", matchIfMissing = true)
public class MenuImproveAutoJob {

    private final MenuImproveAutoService menuImproveAutoService;

    @Scheduled(cron = "0 0 5 * * *", zone = "Asia/Seoul")
    @SchedulerLock(name = "menuImproveAuto", lockAtMostFor = "PT50M")
    public void run() {
        try {
            MenuImproveAutoService.Result result = menuImproveAutoService.runAll();
            log.info("메뉴 개선 자동 추천: 매장 {}곳, 새 작업 {}건, 실패 매장 {}곳", result.stores(), result.started(), result.failed());
        } catch (RuntimeException e) {
            log.warn("메뉴 개선 자동 추천 작업 실패 (내일 다시 한다)", e);
        }
    }
}
