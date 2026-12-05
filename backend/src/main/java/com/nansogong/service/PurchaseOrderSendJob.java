package com.nansogong.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/** 승인한 발주를 연동 거래처에 보내고 결과를 확인하는 작업 (#408). 1분마다. app.purchase.send-job-enabled = false 면 등록하지 않는다 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.purchase.send-job-enabled", havingValue = "true", matchIfMissing = true)
public class PurchaseOrderSendJob {

    private final PurchaseOrderSendService purchaseOrderSendService;

    @Scheduled(cron = "45 * * * * *", zone = "Asia/Seoul")   // 판매 차감(0초) · AI 작업 정리(15초) · 쿠폰(30초)과 겹치지 않게 45초
    // 잠금은 한 회차 최대 시간(약 9분)보다 길게. 멈춘 실행 기준(STUCK_RUNNING 15분)은 이보다 길다
    @SchedulerLock(name = "purchaseOrderSend", lockAtMostFor = "PT12M")
    public void run() {
        int handled = purchaseOrderSendService.runOnce(Instant.now());
        if (handled > 0) {
            log.info("발주 보내기 · 결과 확인 {}건 처리", handled);
        }
    }
}
