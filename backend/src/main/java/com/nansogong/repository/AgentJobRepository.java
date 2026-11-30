package com.nansogong.repository;

import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobType;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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
     * 같은 매장 · 작업 종류 · 업무 키로 진행 중인 작업 (잠금). 진행 중인 작업은 유일 인덱스(uq_ai_job_active_workflow)로 하나뿐이다.
     * 발주 실행(PURCHASE_EXECUTE)은 매장당 하나라 이 메서드로 찾지 않는다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from AgentJob j where j.storeId = :storeId and j.jobType = :jobType and j.workflowKey = :workflowKey"
            + " and j.status in (com.nansogong.model.AgentJobStatus.PENDING, com.nansogong.model.AgentJobStatus.RUNNING,"
            + " com.nansogong.model.AgentJobStatus.WAITING_AUTH)")
    Optional<AgentJob> findActiveForUpdate(@Param("storeId") Long storeId, @Param("jobType") AgentJobType jobType,
                                           @Param("workflowKey") String workflowKey);
}
