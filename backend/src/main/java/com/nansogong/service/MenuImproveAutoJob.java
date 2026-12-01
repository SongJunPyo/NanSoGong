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

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 메뉴 개선 추천 정기 자동 생성 작업 (#193): 매일 05:00 (한국 시간) 모든 매장. 규칙은 MenuImproveAutoService.
 * <ul>
 *   <li><b>전용 스레드</b>에서 돈다 (#200 리뷰 1). 정기 작업 스레드는 모든 @Scheduled 가 함께 쓰는 하나라서, 매장마다 AI 접수를 기다리는 동안
 *       재고 차감 · AI 작업 만료 같은 다른 작업이 밀리지 않게 05:00 에는 일만 넘기고 바로 돌아온다</li>
 *   <li>서버가 여러 대여도 한 대에서만, <b>같은 회차는 한 번만</b> 돈다 (#200 리뷰 2). 잠금(ShedLock)을 전용 스레드 안에서 직접 걸고,
 *       일이 일찍 끝나도 {@link #LOCK_AT_LEAST} 동안 잠금을 유지해 시계가 조금 늦은 다른 서버가 같은 날 다시 돌지 않게 한다</li>
 *   <li>한 서버 안에서 앞 회차가 아직 돌고 있으면 새 회차를 넘기지 않는다</li>
 * </ul>
 * 실패해도 다음 날 다시 한다. app.menu.improve-auto-job-enabled=false 면 등록하지 않는다 (기본 true: application.yml,
 * 테스트는 src/test/resources/config/application.yml 에서 끈다).
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.menu.improve-auto-job-enabled", havingValue = "true", matchIfMissing = true)
public class MenuImproveAutoJob implements DisposableBean {

    static final String LOCK_NAME = "menuImproveAuto";
    /** 잠금을 이보다 오래 쥐지 않는다 (서버가 죽어도 다음 날에는 풀린다) */
    static final Duration LOCK_AT_MOST = Duration.ofMinutes(50);
    /** 일이 일찍 끝나도 이만큼은 잠금을 유지한다 (다른 서버의 같은 회차 재실행 방지) */
    static final Duration LOCK_AT_LEAST = Duration.ofMinutes(30);

    private final MenuImproveAutoService menuImproveAutoService;
    private final LockingTaskExecutor locking;
    private final String lockName;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "menu-improve-auto");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean running = new AtomicBoolean();

    @Autowired
    public MenuImproveAutoJob(MenuImproveAutoService menuImproveAutoService, LockProvider lockProvider) {
        this(menuImproveAutoService, lockProvider, LOCK_NAME);
    }

    /** 잠금 이름을 따로 쓸 때 (테스트: 같은 DB 의 다른 테스트와 잠금이 섞이지 않게) */
    public MenuImproveAutoJob(MenuImproveAutoService menuImproveAutoService, LockProvider lockProvider, String lockName) {
        this.menuImproveAutoService = menuImproveAutoService;
        this.locking = new DefaultLockingTaskExecutor(lockProvider);
        this.lockName = lockName;
    }

    /** 05:00 에 전용 스레드로 일을 넘기고 바로 돌아온다. 앞 회차가 아직 돌고 있으면 넘기지 않는다 */
    @Scheduled(cron = "0 0 5 * * *", zone = "Asia/Seoul")
    public void trigger() {
        if (!running.compareAndSet(false, true)) {
            log.warn("메뉴 개선 자동 추천: 앞 회차가 아직 돌고 있어 이번 회차는 건너뜀");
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
            log.warn("메뉴 개선 자동 추천을 시작하지 못함 (내일 다시 한다)", e);
        }
    }

    /**
     * 잠금을 잡고 한 회차를 돈다. 다른 서버(또는 같은 회차의 앞 실행)가 잠금을 쥐고 있으면 돌지 않는다.
     *
     * @return 이번에 돌았으면 결과, 잠금 때문에 돌지 않았으면 빈 값
     */
    public Optional<MenuImproveAutoService.Result> runLocked() {
        try {
            LockingTaskExecutor.TaskResult<MenuImproveAutoService.Result> result = locking.executeWithLock(
                    menuImproveAutoService::runAll, new LockConfiguration(Instant.now(), lockName, LOCK_AT_MOST, LOCK_AT_LEAST));
            if (!result.wasExecuted()) {
                log.info("메뉴 개선 자동 추천: 다른 서버가 이미 이번 회차를 맡아 건너뜀");
                return Optional.empty();
            }
            MenuImproveAutoService.Result done = result.getResult();
            log.info("메뉴 개선 자동 추천: 매장 {}곳, 새 작업 {}건, 실패 매장 {}곳", done.stores(), done.started(), done.failed());
            return Optional.of(done);
        } catch (Throwable e) {
            log.warn("메뉴 개선 자동 추천 작업 실패 (내일 다시 한다)", e);
            return Optional.empty();
        }
    }

    @Override
    public void destroy() {
        worker.shutdownNow();
    }
}
