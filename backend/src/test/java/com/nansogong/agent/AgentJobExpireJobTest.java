package com.nansogong.agent;

import com.nansogong.TestcontainersConfig;
import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.AgentJobExpireJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 기한이 지난 AI 작업 정리 (#113): 진행 중 + 기한 지남 → FAILED · TIMED_OUT. 나머지는 그대로.
 * 작업을 직접 부른다 (정리 쿼리가 테스트 트랜잭션에 묶여서 끝나면 지워진다).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class AgentJobExpireJobTest {

    @Autowired AgentJobExpireJob expireJob;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired AgentJobRepository agentJobRepository;
    @Autowired JdbcTemplate jdbc;

    Long memberId, storeId;
    Instant now;

    @BeforeEach
    void setUp() {
        memberId = memberRepository.save(Member.create("expire-owner", "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "1230000093", "내카페", "사장", LocalDate.of(2023, 1, 1))).getId();
        // 기준 시각을 하루 전으로: 다른 테스트가 커밋해 둔 작업(기한 = 그때 + 5분)이 기한을 넘겨도 여기 수에 섞이지 않게
        now = Instant.now().minus(Duration.ofDays(1));
    }

    @Test
    void 기한이_지난_진행_중_작업은_TIMED_OUT으로_닫힌다() {
        Long pending = job(AgentJobType.RECIPE_DRAFT, "recipe-draft:menu:1", now.minusSeconds(60));
        Long running = job(AgentJobType.COUPON_SUGGEST, "coupon:1", now.minusSeconds(1));
        status(running, "RUNNING", 1);
        Long waiting = job(AgentJobType.PURCHASE_SUGGEST, "purchase:1", now.minusSeconds(5));
        status(waiting, "WAITING_AUTH", 2);

        assertThat(expireJob.expireOverdue(now)).isEqualTo(3);
        for (Long id : new Long[]{pending, running, waiting}) {
            assertThat(row(id)).containsEntry("status", "FAILED").containsEntry("error_code", "TIMED_OUT")
                    .containsEntry("finished", true);
        }
        assertThat(expireJob.expireOverdue(now)).isZero();   // 다시 돌려도 그대로
    }

    @Test
    void 기한_전_끝난_작업은_그대로_주문서_작업도_기한이_지나면_닫는다() {
        Long notYet = job(AgentJobType.RECIPE_DRAFT, "recipe-draft:menu:1", now.plusSeconds(60));
        Long done = job(AgentJobType.RECIPE_DRAFT, "recipe-draft:menu:2", now.minusSeconds(60));
        jdbc.update("UPDATE ai_job SET status = 'SUCCEEDED', finished_at = now() WHERE ai_job_id = ?", done);
        Long execute = job(AgentJobType.PURCHASE_EXECUTE, "purchase-checkout:1", now.minusSeconds(60));

        assertThat(expireJob.expireOverdue(now)).isEqualTo(1);
        assertThat(row(notYet)).containsEntry("status", "PENDING");
        assertThat(row(done)).containsEntry("status", "SUCCEEDED").containsEntry("error_code", null);
        // 주문서 AI 작업은 결제하지 않으므로(#408 · #457) 다른 작업처럼 시간 초과로 닫는다. 주문서 결과는 실행기 보고가 기준
        assertThat(row(execute)).containsEntry("status", "FAILED").containsEntry("error_code", "TIMED_OUT");
    }

    @Test
    void 한_번에_정해진_수만큼_기한이_오래된_것부터_닫는다() {
        Long oldest = job(AgentJobType.RECIPE_DRAFT, "recipe-draft:menu:1", now.minusSeconds(300));
        Long middle = job(AgentJobType.RECIPE_DRAFT, "recipe-draft:menu:2", now.minusSeconds(200));
        Long newest = job(AgentJobType.RECIPE_DRAFT, "recipe-draft:menu:3", now.minusSeconds(100));

        assertThat(agentJobRepository.expireOverdue(now, 2)).isEqualTo(2);
        assertThat(row(oldest)).containsEntry("status", "FAILED");
        assertThat(row(middle)).containsEntry("status", "FAILED");
        assertThat(row(newest)).containsEntry("status", "PENDING");
        assertThat(agentJobRepository.expireOverdue(now, 2)).isEqualTo(1);
    }

    @Test
    void 닫은_뒤에는_같은_업무를_다시_시작할_수_있다() {
        job(AgentJobType.RECIPE_DRAFT, "recipe-draft:menu:1", now.minusSeconds(60));
        expireJob.expireOverdue(now);
        // 진행 중 유일 인덱스(uq_ai_job_active_workflow)가 풀려서 같은 업무 키로 새 작업이 들어간다
        Long next = job(AgentJobType.RECIPE_DRAFT, "recipe-draft:menu:1", now.plusSeconds(300));
        assertThat(row(next)).containsEntry("status", "PENDING");
    }

    // ---- 도우미 ----

    private Long job(AgentJobType type, String workflowKey, Instant expiresAt) {
        Long id = agentJobRepository.save(AgentJob.create(storeId, memberId, type, workflowKey, Map.of(), expiresAt)).getId();
        agentJobRepository.flush();
        return id;
    }

    private void status(Long jobId, String status, int seq) {
        jdbc.update("UPDATE ai_job SET status = ?, last_report_seq = ?, started_at = now() WHERE ai_job_id = ?", status, seq, jobId);
    }

    private Map<String, Object> row(Long jobId) {
        return jdbc.queryForMap("SELECT status, error_code, finished_at IS NOT NULL AS finished FROM ai_job WHERE ai_job_id = ?", jobId);
    }
}
