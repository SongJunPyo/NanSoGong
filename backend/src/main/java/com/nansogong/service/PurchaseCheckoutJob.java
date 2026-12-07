package com.nansogong.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * 쇼핑몰 주문서 명령 다시 보내기 · 만료 · 주문서 만료 뒤 결제 확인 (#408). 30초마다.
 * app.purchase.checkout-job-enabled = false 면 등록하지 않는다
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.purchase.checkout-job-enabled", havingValue = "true", matchIfMissing = true)
public class PurchaseCheckoutJob {

    private final PurchaseCheckoutService purchaseCheckoutService;

    @Scheduled(fixedDelay = 30_000, initialDelay = 20_000)
    @SchedulerLock(name = "purchaseCheckout", lockAtMostFor = "PT25S")
    public void run() {
        int handled = purchaseCheckoutService.runDue(Instant.now());
        if (handled > 0) {
            log.info("주문서 명령 다시 보내기 · 만료 · 결제 확인 {}건 처리", handled);
        }
    }
}
