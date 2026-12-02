package com.nansogong.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * 승인한 쿠폰의 POS 등록 · 결과 확인 (#227). 1분마다 CouponPosSyncService.runOnce. 서버가 여러 대여도 ShedLock 으로 한 대에서만 돈다.
 * app.coupon.pos-sync-job-enabled=false 면 등록하지 않는다 (기본 true: application.yml, 테스트는 src/test/resources/config 에서 끈다)
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coupon.pos-sync-job-enabled", havingValue = "true", matchIfMissing = true)
public class CouponPosSyncJob {

    private final CouponPosSyncService couponPosSyncService;

    @Scheduled(cron = "30 * * * * *", zone = "Asia/Seoul")   // 판매 차감(0초) · AI 작업 정리(15초)와 겹치지 않게 30초
    // 잠금은 한 회차 최대 시간(약 9분: 보내기 · 조회 각 20건 × 13초)보다 길게. 멈춘 실행 기준(STUCK_RUNNING 15분)은 이보다 길다
    @SchedulerLock(name = "couponPosSync", lockAtMostFor = "PT12M")
    public void run() {
        int handled = couponPosSyncService.runOnce(Instant.now());
        if (handled > 0) {
            log.info("쿠폰 POS 등록 · 확인 {}건 처리", handled);
        }
    }
}
