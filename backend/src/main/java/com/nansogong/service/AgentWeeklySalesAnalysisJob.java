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

/** 정기 작업 스레드를 막지 않으며 잠금은 실제 실행 스레드 안에서 유지한다. */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.sales.weekly-analysis-job-enabled", havingValue = "true")
public class AgentWeeklySalesAnalysisJob implements DisposableBean {
    private final AgentWeeklySalesAnalysisService service;
    private final LockingTaskExecutor locking;
    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "agent-weekly-sales");
        thread.setDaemon(true);
        return thread;
    });

    public AgentWeeklySalesAnalysisJob(AgentWeeklySalesAnalysisService service, LockProvider lockProvider) {
        this.service = service;
        locking = new DefaultLockingTaskExecutor(lockProvider);
    }

    @Scheduled(cron = "0 */5 * * * *", zone = "Asia/Seoul")
    public void trigger() {
        if (!running.compareAndSet(false, true)) return;
        try {
            worker.execute(() -> {
                try {
                    locking.executeWithLock((Runnable) () -> service.runAll(Clock.systemUTC()),
                            new LockConfiguration(Instant.now(), "agentWeeklySales", Duration.ofMinutes(25), Duration.ofSeconds(30)));
                } catch (RuntimeException e) {
                    log.warn("주간 매출 분석 회차 실패: error={}", e.getClass().getSimpleName());
                } finally { running.set(false); }
            });
        } catch (RuntimeException e) {
            running.set(false);
            throw e;
        }
    }

    @Override
    public void destroy() { worker.shutdownNow(); }
}
