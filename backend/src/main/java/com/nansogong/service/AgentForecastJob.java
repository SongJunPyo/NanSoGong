package com.nansogong.service;

import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 매일 수요 예측 저장 작업 (#93 · #100): 매일 04:00 (한국 시간) 모든 매장. 규칙은 AgentForecastRunService.runAll.
 * 04:30 재고 운영 기준 산정(InventoryPolicyJob)이 새 예측을 읽도록 그 앞에 돈다.
 * <ul>
 *   <li><b>전용 스레드</b>에서 돈다. 정기 작업 스레드는 모든 @Scheduled 가 함께 쓰는 하나라서, 매장마다 Python 응답을 기다리는 동안
 *       재고 차감 같은 다른 작업이 밀리지 않게 04:00 에는 일만 넘기고 바로 돌아온다 (MenuImproveAutoJob 과 같은 방식)</li>
 *   <li>서버가 여러 대여도 한 대에서만, <b>같은 회차는 한 번만</b> 돈다. 잠금(ShedLock)을 전용 스레드 안에서 직접 걸고,
 *       일이 일찍 끝나도 {@link #LOCK_AT_LEAST} 동안 잠금을 유지해 시계가 조금 늦은 다른 서버가 같은 날 다시 돌지 않게 한다</li>
 *   <li>한 서버 안에서 앞 회차가 아직 돌고 있으면 새 회차를 넘기지 않는다</li>
 * </ul>
 * 실패한 매장은 마지막 예측을 유지하고 다음 날 다시 한다. app.forecast.auto-job-enabled=false 면 등록하지 않는다
 * (기본 true: application.yml, 테스트는 src/test/resources/config/application.yml 에서 끈다).
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.forecast.auto-job-enabled", havingValue = "true", matchIfMissing = true)
public class AgentForecastJob implements DisposableBean {

    static final String LOCK_NAME = "agentForecast";
    /** 잠금을 이보다 오래 쥐지 않는다 (서버가 죽어도 다음 날에는 풀린다) */
    static final Duration LOCK_AT_MOST = Duration.ofMinutes(50);
    /** 일이 일찍 끝나도 이만큼은 잠금을 유지한다 (다른 서버의 같은 회차 재실행 방지) */
    static final Duration LOCK_AT_LEAST = Duration.ofMinutes(30);

    private final AgentForecastRunService runService;
    private final LockingTaskExecutor locking;
    private final String lockName;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "agent-forecast");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean running = new AtomicBoolean();

    @Autowired
    public AgentForecastJob(AgentForecastRunService runService, LockProvider lockProvider) {
        this(runService, lockProvider, LOCK_NAME);
    }

    /** 잠금 이름을 따로 쓸 때 (테스트: 같은 DB 의 다른 테스트와 잠금이 섞이지 않게) */
    public AgentForecastJob(AgentForecastRunService runService, LockProvider lockProvider, String lockName) {
        this.runService = runService;
        this.locking = new DefaultLockingTaskExecutor(lockProvider);
        this.lockName = lockName;
    }

    /** 04:00 에 전용 스레드로 일을 넘기고 바로 돌아온다. 앞 회차가 아직 돌고 있으면 넘기지 않는다 */
    @Scheduled(cron = "0 0 4 * * *", zone = "Asia/Seoul")
    public void trigger() {
        if (!running.compareAndSet(false, true)) {
            log.warn("수요 예측: 앞 회차가 아직 돌고 있어 이번 회차는 건너뜀");
            return;
        }
        try {
            worker.execute(() -> {
                try {
                    runLocked();
                } finally {
                    running.set(false);
                }
            });
        } catch (RuntimeException e) {
            running.set(false);
            log.warn("수요 예측을 시작하지 못함 (내일 다시 한다)", e);
        }
    }

    /**
     * 잠금을 잡고 한 회차를 돈다. 다른 서버(또는 같은 회차의 앞 실행)가 잠금을 쥐고 있으면 돌지 않는다.
     *
     * @return 이번에 돌았으면 결과, 잠금 때문에 돌지 않았으면 빈 값
     */
    public Optional<AgentForecastRunService.RunAllResult> runLocked() {
        try {
            LockingTaskExecutor.TaskResult<AgentForecastRunService.RunAllResult> result = locking.executeWithLock(
                    () -> runService.runAll(Clock.systemUTC()),
                    new LockConfiguration(Instant.now(), lockName, LOCK_AT_MOST, LOCK_AT_LEAST));
            if (!result.wasExecuted()) {
                log.info("수요 예측: 다른 서버가 이미 이번 회차를 맡아 건너뜀");
                return Optional.empty();
            }
            AgentForecastRunService.RunAllResult done = result.getResult();
            log.info("수요 예측: 매장 {}곳, 저장 {}곳, 실패 {}곳", done.stores(), done.saved(), done.failed());
            return Optional.of(done);
        } catch (Throwable e) {
            log.warn("수요 예측 작업 실패 (내일 다시 한다)", e);
            return Optional.empty();
        }
    }

    @Override
    public void destroy() {
        worker.shutdownNow();
    }
}
