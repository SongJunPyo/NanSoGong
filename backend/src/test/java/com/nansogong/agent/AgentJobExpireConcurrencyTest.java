package com.nansogong.agent;

import com.nansogong.TestcontainersConfig;
import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobStatus;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.AgentJobExpireJob;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 만료 정리 (#113) 와 늦게 온 보고가 겹칠 때 한쪽만 반영되는지 (실제 커밋, db.md 조건부 갱신).
 * 실제 1분 정리 작업(현재 시각 기준)이 건드리지 않게 기한은 미래로 두고, 정리는 그보다 뒤 시각으로 직접 부른다.
 * 다른 테스트가 커밋해 둔 작업도 같이 닫힐 수 있어서 닫은 수가 아니라 이 작업의 상태로 확인한다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class AgentJobExpireConcurrencyTest {

    @Autowired AgentJobExpireJob expireJob;
    @Autowired AgentJobRepository agentJobRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired PlatformTransactionManager transactionManager;

    @Test
    void 보고가_행을_잡고_기한을_늘리는_중이면_정리는_건너뛰고_작업은_계속된다() throws Exception {
        Long memberId = memberRepository.save(Member.create("e" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        Long storeId = storeRepository.save(Store.create(memberId, "%09d4".formatted(memberId), "정리카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        Instant expiresAt = Instant.now().plus(Duration.ofMinutes(10));
        Long jobId = agentJobRepository.save(AgentJob.create(storeId, memberId, AgentJobType.RECIPE_DRAFT, "recipe-draft:menu:1",
                Map.of(), expiresAt)).getId();
        Instant afterExpiry = expiresAt.plus(Duration.ofMinutes(1));   // 이 시각 기준이면 기한이 지난 작업

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            // 늦게 온 보고: 행을 잠그고(AgentJobService.report 와 같이) 기한을 늘린 뒤 커밋
            Future<?> report = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
                AgentJob job = agentJobRepository.findByIdForUpdate(jobId).orElseThrow();
                locked.countDown();
                await(release);
                job.applyReport(1, "DRAFT", AgentJobStatus.RUNNING, null, null, afterExpiry, afterExpiry.plus(Duration.ofMinutes(5)));
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

            expireJob.expireOverdue(afterExpiry);                         // 잠긴 행은 기다리지 않고 건너뛴다 (SKIP LOCKED)
            assertThat(report.isDone()).isFalse();                         // 정리가 보고를 기다리게 하지도 않았다
            release.countDown();
            report.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }

        expireJob.expireOverdue(afterExpiry);                             // 보고가 기한을 늘려서 이제 대상이 아니다
        AgentJob job = agentJobRepository.findById(jobId).orElseThrow();
        assertThat(job.getStatus()).isEqualTo(AgentJobStatus.RUNNING);
        assertThat(job.getErrorCode()).isNull();

        expireJob.expireOverdue(afterExpiry.plus(Duration.ofMinutes(10)));   // 늘어난 기한도 지나면 닫힌다
        assertThat(agentJobRepository.findById(jobId).orElseThrow().getErrorCode()).isEqualTo("TIMED_OUT");
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
