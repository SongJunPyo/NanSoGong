package com.nansogong.service;

import com.nansogong.repository.AgentJobRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;

/**
 * 기한이 지난 AI 작업 정리 (#113, db.md "AI 작업 기록 (ai_job)" 기한).
 * Python 장애 · 워커 중단으로 보고가 끊긴 작업이 진행 중(RUNNING 등)에 멈추지 않게 1분마다 FAILED · TIMED_OUT 으로 닫는다.
 * 닫으면 진행 중 유일 인덱스가 풀려서 같은 업무를 다시 시작할 수 있다.
 * <ul>
 *   <li>발주 실행(PURCHASE_EXECUTE)은 닫지 않는다: 주문이 나갔을 수 있어서 결과 확인(CHECKING)이 먼저다 (발주 실행을 만들 때 따로)</li>
 *   <li>늦게 온 보고와 겹쳐도 한쪽만 반영된다 (조건부 갱신 · SKIP LOCKED, AgentJobRepository.expireOverdue)</li>
 *   <li>1분 사이의 틈은 화면 조회가 기한을 보고 TIMED_OUT 으로 보여 준다 (AgentJobResponse.from(job, now))</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentJobExpireJob {

    /** 한 번에 닫는 최대 수. 남으면 같은 회차에 이어서 (최대 MAX_BATCHES 번) */
    static final int BATCH_SIZE = 100;
    static final int MAX_BATCHES = 10;

    private final AgentJobRepository agentJobRepository;
    private final PlatformTransactionManager transactionManager;

    @Scheduled(cron = "15 * * * * *", zone = "Asia/Seoul")   // 판매 차감(매분 0초)과 겹치지 않게 15초
    @SchedulerLock(name = "agentJobExpire", lockAtMostFor = "PT5M")
    public void expireOverdue() {
        int total = expireOverdue(Instant.now());
        if (total > 0) {
            log.info("기한이 지난 AI 작업 {}건을 TIMED_OUT 으로 닫음", total);
        }
    }

    /** now 기준으로 기한이 지난 진행 중 작업을 닫는다. 묶음마다 따로 커밋한다 (테스트가 시각을 정해 부른다) */
    public int expireOverdue(Instant now) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);   // 부르는 쪽 트랜잭션이 있으면 거기에 묶인다 (테스트)
        int total = 0;
        for (int i = 0; i < MAX_BATCHES; i++) {
            Integer closed = tx.execute(s -> agentJobRepository.expireOverdue(now, BATCH_SIZE));
            total += closed == null ? 0 : closed;
            if (closed == null || closed < BATCH_SIZE) {
                break;
            }
        }
        return total;
    }
}
