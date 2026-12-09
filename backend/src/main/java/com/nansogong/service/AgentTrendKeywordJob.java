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
 * 카페 트렌드 키워드 정기 작업 (#441): 매일 05:30 (한국 시간). 보관된 결과가 없거나 14일 이상 지났을 때만 Python 을 부른다 (AgentTrendKeywordService.refreshIfStale).
 * <ul>
 *   <li>응답이 몇 분 걸릴 수 있어 <b>전용 스레드</b>에서 돈다. 다른 @Scheduled 작업이 밀리지 않게 05:30 에는 일만 넘기고 돌아온다 (AgentForecastJob 과 같은 방식)</li>
 *   <li>부를 때마다 요금이 나가서 서버가 여러 대여도 한 대에서만, 같은 회차는 한 번만 돈다 (ShedLock)</li>
 * </ul>
 * app.trend-keyword.auto-job-enabled=true 일 때만 등록한다. 로컬(application.yml)은 false, dev 서버(application-dev.yml) · 운영(application-prod.yml)은 true:
 * 로컬 Redis 는 팀원마다 따로라 켜 두면 PC 마다 Claude 를 불러 각자 요금이 나간다.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.trend-keyword.auto-job-enabled", havingValue = "true")
public class AgentTrendKeywordJob implements DisposableBean {

    static final String LOCK_NAME = "agentTrendKeyword";
    /** 응답 대기 10분 · 최소 유지 시간보다 길게. 서버가 죽어도 이보다 오래 쥐지 않는다 */
    static final Duration LOCK_AT_MOST = Duration.ofMinutes(50);
    /** 일이 일찍 끝나도 이만큼은 잠금을 유지한다 (시계가 조금 늦은 다른 서버의 같은 회차 재실행 방지) */
    static final Duration LOCK_AT_LEAST = Duration.ofMinutes(30);

    private final AgentTrendKeywordService service;
    private final LockingTaskExecutor locking;
    private final String lockName;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "agent-trend-keyword");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean running = new AtomicBoolean();

    @Autowired
    public AgentTrendKeywordJob(AgentTrendKeywordService service, LockProvider lockProvider) {
        this(service, lockProvider, LOCK_NAME);
    }

    /** 잠금 이름을 따로 쓸 때 (테스트: 같은 DB 의 다른 테스트와 잠금이 섞이지 않게) */
    public AgentTrendKeywordJob(AgentTrendKeywordService service, LockProvider lockProvider, String lockName) {
        this.service = service;
        this.locking = new DefaultLockingTaskExecutor(lockProvider);
        this.lockName = lockName;
    }

    @Scheduled(cron = "0 30 5 * * *", zone = "Asia/Seoul")
    public void trigger() {
        if (!running.compareAndSet(false, true)) {
            log.warn("트렌드 키워드: 앞 회차가 아직 돌고 있어 이번 회차는 건너뜀");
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
            log.warn("트렌드 키워드 작업을 시작하지 못함 (내일 다시 한다)", e);
        }
    }

    /** @return 이번에 돌았으면 결과, 잠금 때문에 돌지 않았거나 실패했으면 빈 값 */
    public Optional<AgentTrendKeywordService.Refresh> runLocked() {
        try {
            LockingTaskExecutor.TaskResult<AgentTrendKeywordService.Refresh> result = locking.executeWithLock(
                    () -> service.refreshIfStale(Clock.systemUTC()),
                    new LockConfiguration(Instant.now(), lockName, LOCK_AT_MOST, LOCK_AT_LEAST));
            if (!result.wasExecuted()) {
                log.info("트렌드 키워드: 다른 서버가 이미 이번 회차를 맡아 건너뜀");
                return Optional.empty();
            }
            AgentTrendKeywordService.Refresh done = result.getResult();
            log.info("트렌드 키워드: 호출 {}, 보관 {}", done.called(), done.saved());
            return Optional.of(done);
        } catch (Throwable e) {
            log.warn("트렌드 키워드 작업 실패 (내일 다시 한다)", e);
            return Optional.empty();
        }
    }

    @Override
    public void destroy() {
        worker.shutdownNow();
    }
}
