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
 * POS 메뉴 정기 불러오기 (#312): 매일 03:40 (한국 시간) 해제하지 않은 모든 POS 연동. 규칙은 PosMenuMappingService.syncAll.
 * <ul>
 *   <li><b>전용 스레드</b>에서 돈다. 정기 작업 스레드는 모든 @Scheduled 가 함께 쓰는 하나라서, 연동마다 POS 응답을 기다리는 동안
 *       재고 차감 같은 다른 작업이 밀리지 않게 03:40 에는 일만 넘기고 바로 돌아온다 (MenuImproveAutoJob 과 같은 방식)</li>
 *   <li>서버가 여러 대여도 한 대에서만, 같은 회차는 한 번만 돈다 (ShedLock, 일찍 끝나도 {@link #LOCK_AT_LEAST} 동안 잠금 유지)</li>
 *   <li>한 서버 안에서 앞 회차가 아직 돌고 있으면 새 회차를 넘기지 않는다</li>
 * </ul>
 * 카탈로그 웹훅의 다시 불러오기 요청도 1분마다 같은 스레드에서 처리한다 ({@link #triggerRequested}).
 * 실패해도 다음 날 다시 한다. app.menu.pos-sync-job-enabled=false 면 등록하지 않는다 (기본 true: application.yml,
 * 테스트는 src/test/resources/config/application.yml 에서 끈다).
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.menu.pos-sync-job-enabled", havingValue = "true", matchIfMissing = true)
public class PosMenuSyncJob implements DisposableBean {

    static final String LOCK_NAME = "posMenuSync";
    /** 카탈로그 웹훅 요청 회차의 잠금. 정기 회차와 이름을 따로 둔다: 같으면 정기 회차의 최소 30분 잠금이 요청 회차를 막고,
     *  03:40 에 요청 회차가 잠금을 쥐고 있으면 그날 정기 회차를 건너뛴다 */
    static final String REQUESTED_LOCK_SUFFIX = "Requested";
    /** 요청 회차 잠금을 이보다 오래 쥐지 않는다 */
    static final Duration REQUESTED_LOCK_AT_MOST = Duration.ofMinutes(10);
    /** 잠금을 이보다 오래 쥐지 않는다 (서버가 죽어도 다음 날에는 풀린다) */
    static final Duration LOCK_AT_MOST = Duration.ofMinutes(50);
    /** 일이 일찍 끝나도 이만큼은 잠금을 유지한다 (다른 서버의 같은 회차 재실행 방지) */
    static final Duration LOCK_AT_LEAST = Duration.ofMinutes(30);

    private final PosMenuMappingService posMenuMappingService;
    private final LockingTaskExecutor locking;
    private final String lockName;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "pos-menu-sync");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean running = new AtomicBoolean();
    /** 카탈로그 웹훅 요청 회차가 돌고 있는지 (정기 회차와 따로: 정기 회차를 건너뛰지 않게) */
    private final AtomicBoolean requestedRunning = new AtomicBoolean();

    @Autowired
    public PosMenuSyncJob(PosMenuMappingService posMenuMappingService, LockProvider lockProvider) {
        this(posMenuMappingService, lockProvider, LOCK_NAME);
    }

    /** 잠금 이름을 따로 쓸 때 (테스트: 같은 DB 의 다른 테스트와 잠금이 섞이지 않게) */
    public PosMenuSyncJob(PosMenuMappingService posMenuMappingService, LockProvider lockProvider, String lockName) {
        this.posMenuMappingService = posMenuMappingService;
        this.locking = new DefaultLockingTaskExecutor(lockProvider);
        this.lockName = lockName;
    }

    /** 03:40 에 전용 스레드로 일을 넘기고 바로 돌아온다 (03:30 NEEDS_FIX 재시도 · 04:00 수요 예측과 겹치지 않게) */
    @Scheduled(cron = "0 40 3 * * *", zone = "Asia/Seoul")
    public void trigger() {
        if (!running.compareAndSet(false, true)) {
            log.warn("POS 메뉴 정기 불러오기: 앞 회차가 아직 돌고 있어 이번 회차는 건너뜀");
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
            log.warn("POS 메뉴 정기 불러오기를 시작하지 못함 (내일 다시 한다)", e);
        }
    }

    /**
     * 카탈로그 웹훅이 남긴 다시 불러오기 요청을 1분마다 처리한다 (#353, PosMenuMappingService.syncRequested).
     * 정기 회차와 같은 전용 스레드에서 차례로 돈다. 앞 요청 회차가 아직 돌고 있으면 건너뛴다 (요청은 남아 있다).
     * 서버가 여러 대여도 한 대만 돈다 ({@link #runRequestedLocked}, 잠금은 @SchedulerLock 대신 정기 회차처럼 작업 스레드에서 잡는다)
     */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void triggerRequested() {
        if (!requestedRunning.compareAndSet(false, true)) return;
        try {
            worker.execute(() -> {
                try {
                    runRequestedLocked();
                } finally {
                    requestedRunning.set(false);
                }
            });
        } catch (RuntimeException e) {
            requestedRunning.set(false);
            log.warn("POS 메뉴 웹훅 요청 불러오기를 시작하지 못함", e);
        }
    }

    /**
     * 요청 회차 잠금을 잡고 남은 요청을 처리한다. 다른 서버가 쥐고 있으면 요청을 건드리지 않고 건너뛴다.
     *
     * @return 이번에 돌았으면 결과, 잠금 때문에 돌지 않았거나 실패했으면 빈 값
     */
    public Optional<PosMenuMappingService.SyncAllResult> runRequestedLocked() {
        try {
            LockingTaskExecutor.TaskResult<PosMenuMappingService.SyncAllResult> result = locking.executeWithLock(
                    posMenuMappingService::syncRequested,
                    new LockConfiguration(Instant.now(), lockName + REQUESTED_LOCK_SUFFIX, REQUESTED_LOCK_AT_MOST, Duration.ZERO));
            if (!result.wasExecuted()) return Optional.empty();
            PosMenuMappingService.SyncAllResult done = result.getResult();
            if (done.integrations() > 0) {
                log.info("POS 메뉴 웹훅 요청 불러오기: 연동 {}곳, 성공 {}곳, 실패 {}곳", done.integrations(), done.synced(), done.failed());
            }
            return Optional.of(done);
        } catch (Throwable e) {
            log.warn("POS 메뉴 웹훅 요청 불러오기 실패 (맡은 요청은 다음 회차에 다시 한다)", e);
            return Optional.empty();
        }
    }

    /**
     * 잠금을 잡고 한 회차를 돈다. 다른 서버(또는 같은 회차의 앞 실행)가 잠금을 쥐고 있으면 돌지 않는다.
     *
     * @return 이번에 돌았으면 결과, 잠금 때문에 돌지 않았으면 빈 값
     */
    public Optional<PosMenuMappingService.SyncAllResult> runLocked() {
        try {
            LockingTaskExecutor.TaskResult<PosMenuMappingService.SyncAllResult> result = locking.executeWithLock(
                    posMenuMappingService::syncAll, new LockConfiguration(Instant.now(), lockName, LOCK_AT_MOST, LOCK_AT_LEAST));
            if (!result.wasExecuted()) {
                log.info("POS 메뉴 정기 불러오기: 다른 서버가 이미 이번 회차를 맡아 건너뜀");
                return Optional.empty();
            }
            PosMenuMappingService.SyncAllResult done = result.getResult();
            log.info("POS 메뉴 정기 불러오기: 연동 {}곳, 성공 {}곳, 실패 {}곳", done.integrations(), done.synced(), done.failed());
            return Optional.of(done);
        } catch (Throwable e) {
            log.warn("POS 메뉴 정기 불러오기 실패 (내일 다시 한다)", e);
            return Optional.empty();
        }
    }

    @Override
    public void destroy() {
        worker.shutdownNow();
    }
}
