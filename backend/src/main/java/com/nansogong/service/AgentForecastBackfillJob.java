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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 과거 기준일 수요 예측 백필 작업 (#356): 서버 시작 1분 뒤, 그 뒤 앞 회차가 끝나고 1시간마다 빠진 날만 채운다 (AgentForecastBackfillService).
 * 매일 예측 작업(AgentForecastJob)과 같은 설정(app.forecast.auto-job-enabled)으로 켜고 끈다.
 * Python 응답을 기다리는 동안 다른 정기 작업(재고 차감 등)이 밀리지 않게 전용 스레드에서 돈다. 서버가 여러 대여도 한 대에서만 돈다.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.forecast.auto-job-enabled", havingValue = "true", matchIfMissing = true)
public class AgentForecastBackfillJob implements DisposableBean {

    static final String LOCK_NAME = "agentForecastBackfill";
    static final Duration LOCK_AT_MOST = Duration.ofMinutes(50);

    private final AgentForecastBackfillService backfillService;
    private final LockingTaskExecutor locking;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "agent-forecast-backfill");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean running = new AtomicBoolean();

    public AgentForecastBackfillJob(AgentForecastBackfillService backfillService, LockProvider lockProvider) {
        this.backfillService = backfillService;
        this.locking = new DefaultLockingTaskExecutor(lockProvider);
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1H")
    public void trigger() {
        if (!running.compareAndSet(false, true)) {
            return;   // 앞 회차가 아직 돈다
        }
        try {
            worker.execute(() -> {
                try {
                    locking.executeWithLock((Runnable) () -> {
                        int saved = backfillService.backfillAll(Clock.systemUTC());
                        if (saved > 0) {
                            log.info("수요 예측 백필: 실행 {}개 저장", saved);
                        }
                    }, new LockConfiguration(Instant.now(), LOCK_NAME, LOCK_AT_MOST, Duration.ZERO));
                } catch (Throwable e) {
                    log.warn("수요 예측 백필 작업 실패 (다음 회차에 다시 한다)", e);
                } finally {
                    running.set(false);
                }
            });
        } catch (RuntimeException e) {
            running.set(false);
            log.warn("수요 예측 백필을 시작하지 못함 (다음 회차에 다시 한다)", e);
        }
    }

    @Override
    public void destroy() {
        worker.shutdownNow();
    }
}
