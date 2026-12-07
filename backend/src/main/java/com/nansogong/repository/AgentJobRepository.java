package com.nansogong.repository;

import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobStatus;
import com.nansogong.model.AgentJobType;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.Optional;

public interface AgentJobRepository extends JpaRepository<AgentJob, Long> {

    /**
     * 작업 행을 잠그고 가져온다 (SELECT ... FOR UPDATE).
     * 같은 작업의 보고 · 제안 저장이 동시에 와도 순번 비교와 갱신이 한 번에 하나씩만 일어난다 (db.md "조건부 갱신"과 같은 효과).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from AgentJob j where j.id = :jobId")
    Optional<AgentJob> findByIdForUpdate(@Param("jobId") Long jobId);

    /**
     * 같은 매장 · 작업 종류 · 업무 키로 진행 중인 작업이 있는지 (잠그지 않는다, #194 후속: 재추천 중 사장님 수정 막기).
     * 제안 업무 키 잠금을 잡은 채 부르므로 작업 행을 잠그지 않는다 (AI 저장은 작업 행 → 업무 키 순서로 잠근다)
     */
    @Query("select count(j) > 0 from AgentJob j where j.storeId = :storeId and j.jobType = :jobType and j.workflowKey = :workflowKey"
            + " and j.status in (com.nansogong.model.AgentJobStatus.PENDING, com.nansogong.model.AgentJobStatus.RUNNING,"
            + " com.nansogong.model.AgentJobStatus.WAITING_AUTH)")
    boolean existsActive(@Param("storeId") Long storeId, @Param("jobType") AgentJobType jobType, @Param("workflowKey") String workflowKey);

    /**
     * 같은 매장 · 작업 종류 · 업무 키로 진행 중인 작업 (잠금). 진행 중인 작업은 유일 인덱스(uq_ai_job_active_workflow)로 하나뿐이다.
     * 발주 실행(PURCHASE_EXECUTE)은 매장당 하나라 이 메서드로 찾지 않는다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from AgentJob j where j.storeId = :storeId and j.jobType = :jobType and j.workflowKey = :workflowKey"
            + " and j.status in (com.nansogong.model.AgentJobStatus.PENDING, com.nansogong.model.AgentJobStatus.RUNNING,"
            + " com.nansogong.model.AgentJobStatus.WAITING_AUTH)")
    Optional<AgentJob> findActiveForUpdate(@Param("storeId") Long storeId, @Param("jobType") AgentJobType jobType,
                                           @Param("workflowKey") String workflowKey);

    /** 같은 매장 · 작업 종류 · 업무 키에서 이 상태들 중 가장 최근 작업 (잠그지 않는다, #247 분석 결과 조회) */
    Optional<AgentJob> findFirstByStoreIdAndJobTypeAndWorkflowKeyAndStatusInOrderByIdDesc(
            Long storeId, AgentJobType jobType, String workflowKey, Collection<AgentJobStatus> statuses);

    /**
     * 같은 매장 · 작업 종류 · 업무 키의 작업 시작을 한 번에 하나씩 하도록 잠근다 (트랜잭션이 끝나면 저절로 풀림, #165 PR #308 리뷰).
     * 상태와 상관없이 "작업이 없을 때만 시작"을 확인할 때 쓴다. 잠글 행이 없을 수 있어 advisory lock 을 쓴다.
     * 제안 업무 키 잠금(SuggestionRepository.lockWorkflow)과 겹치지 않게 'AI_JOB:' 과 작업 종류를 앞에 붙인다.
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended('AI_JOB:' || :jobType || ':' || CAST(:storeId AS text)"
            + " || ':' || :workflowKey, 0))) AS l", nativeQuery = true)
    Integer lockWorkflow(@Param("storeId") Long storeId, @Param("jobType") String jobType, @Param("workflowKey") String workflowKey);

    /** 같은 매장 · 작업 종류 · 업무 키의 작업이 상태와 상관없이 하나라도 있는지 (#165 홈 분석: 하루 한 번만 자동 시작) */
    boolean existsByStoreIdAndJobTypeAndWorkflowKey(Long storeId, AgentJobType jobType, String workflowKey);

    /** 업무 키가 이 접두사로 시작하는 작업 중 이 상태들의 가장 최근 작업 (#165 홈 분석: 날짜와 상관없이 마지막 결과) */
    Optional<AgentJob> findFirstByStoreIdAndJobTypeAndWorkflowKeyStartingWithAndStatusInOrderByIdDesc(
            Long storeId, AgentJobType jobType, String workflowKeyPrefix, Collection<AgentJobStatus> statuses);

    long countByStoreIdAndJobTypeAndWorkflowKey(Long storeId, AgentJobType jobType, String workflowKey);

    Optional<AgentJob> findFirstByStoreIdAndJobTypeAndWorkflowKeyOrderByIdDesc(
            Long storeId, AgentJobType jobType, String workflowKey);

    /** 과거 월~일·직전 주 비교 COMBINED 성공만. 단계별 진단이나 임의 기간 결과와 섞지 않는다. */
    @Query(value = """
            SELECT * FROM ai_job WHERE store_id = :storeId AND job_type = 'OPERATIONS_ANALYSIS'
              AND status = 'SUCCEEDED' AND result IS NOT NULL AND request_params->>'scope' = 'SALES'
              AND COALESCE(request_params->>'stage', 'COMBINED') = 'COMBINED'
              AND EXTRACT(ISODOW FROM CAST(request_params->>'from' AS date)) = 1
              AND CAST(request_params->>'to' AS date) = CAST(request_params->>'from' AS date) + 6
              AND CAST(request_params->>'compareFrom' AS date) = CAST(request_params->>'from' AS date) - 7
              AND CAST(request_params->>'compareTo' AS date) = CAST(request_params->>'from' AS date) - 1
              AND CAST(request_params->>'from' AS date) < :before
            ORDER BY request_params->>'from' DESC, ai_job_id DESC LIMIT 1
            """, nativeQuery = true)
    Optional<AgentJob> findPreviousWeeklySuccess(@Param("storeId") Long storeId, @Param("before") java.time.LocalDate before);

    /**
     * 기한이 지난 진행 중 작업을 FAILED · TIMED_OUT 으로 닫는다 (#113, 기한이 오래된 것부터 limit 개).
     * 조건부 갱신이라 늦게 온 보고와 동시에 와도 한쪽만 반영된다 (db.md): 보고가 행을 잠그고 있으면 건너뛰고(SKIP LOCKED),
     * 보고가 기한을 늘렸으면 바깥 조건에서 빠진다. 주문서 AI 작업(PURCHASE_EXECUTE)도 닫는다 (#408: 실행기 · AI 는 결제하지 않아
     * 주문이 나갔을 수 있는 경우가 없다. 주문서 결과는 실행기 보고가 기준이다).
     * 엔티티를 거치지 않아서 updated_at 을 직접 넣는다.
     * 고를 행을 MATERIALIZED CTE 로 한 번만 뽑는다: UPDATE … WHERE id IN (SELECT … LIMIT … FOR UPDATE SKIP LOCKED) 는
     * 안쪽 SELECT 가 다시 실행돼 limit 보다 많이 바뀔 수 있다 (테스트에서 2개 제한에 3개가 바뀜).
     *
     * @return 닫은 작업 수
     */
    @Modifying(clearAutomatically = true)
    @Query(value = """
            WITH picked AS MATERIALIZED (
                SELECT ai_job_id FROM ai_job
                WHERE status IN ('PENDING', 'RUNNING', 'WAITING_AUTH') AND expires_at <= :now
                ORDER BY expires_at, ai_job_id
                LIMIT :limit
                FOR UPDATE SKIP LOCKED)
            UPDATE ai_job j SET status = 'FAILED', error_code = 'TIMED_OUT', finished_at = :now, updated_at = :now
            FROM picked
            WHERE j.ai_job_id = picked.ai_job_id
            """, nativeQuery = true)
    int expireOverdue(@Param("now") Instant now, @Param("limit") int limit);
}
