package com.nansogong.service;

import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** 매일 03:00 전날까지의 토스 판매를 조회한다. 다른 정기 작업을 막지 않도록 전용 스레드에서 실행한다. */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.sales.pos-sync-job-enabled", havingValue = "true", matchIfMissing = true)
public class PosSalesSyncJob implements DisposableBean {
    private final PosSalesSyncService service;
    private final LockingTaskExecutor locking;
    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "pos-sales-sync");
        thread.setDaemon(true);
        return thread;
    });

    public PosSalesSyncJob(PosSalesSyncService service, LockProvider lockProvider) {
        this.service = service;
        this.locking = new DefaultLockingTaskExecutor(lockProvider);
    }

    @Scheduled(cron = "0 0 3 * * *", zone = "Asia/Seoul")
    public void trigger() {
        if (!running.compareAndSet(false, true)) return;
        try {
            worker.execute(() -> {
                try {
                    locking.executeWithLock((Runnable) service::syncAll,
                            new LockConfiguration(Instant.now(), "posSalesSync", Duration.ofHours(2), Duration.ofMinutes(30)));
                } catch (RuntimeException e) {
                    log.warn("토스 판매 정기 수집 실패: error={}", e.getClass().getSimpleName());
                } finally {
                    running.set(false);
                }
            });
        } catch (RuntimeException e) {
            running.set(false);
            throw e;
        }
    }

    @Override
    public void destroy() {
        worker.shutdownNow();
    }
}
