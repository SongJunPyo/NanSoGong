package com.nansogong.dto;

import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobStatus;
import com.nansogong.model.AgentJobType;

import java.time.Instant;

/**
 * AI 작업 진행 (화면용). 화면은 이 응답만 보고 진행 · 결과를 보여 준다 (Python 작업 등록부를 직접 보지 않는다).
 *
 * @param currentStep  Python 이 마지막으로 보고한 단계 (아직 시작 전이면 null)
 * @param errorCode    FAILED 일 때 원인 코드 (예: TIMED_OUT)
 * @param suggestionId 작업 결과로 저장된 제안. 끝나기 전이거나 제안을 만들지 않는 작업이면 null
 * @param expiresAt    이때까지 보고가 없으면 서버가 FAILED(TIMED_OUT)로 정리한다. 보고가 오면 늘어난다
 */
public record AgentJobResponse(
        Long jobId,
        AgentJobType jobType,
        AgentJobStatus status,
        String currentStep,
        String errorCode,
        Long suggestionId,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt,
        Instant expiresAt
) {
    public static AgentJobResponse from(AgentJob job) {
        return new AgentJobResponse(job.getId(), job.getJobType(), job.getStatus(), job.getCurrentStep(), job.getErrorCode(),
                job.getSuggestionId(), job.getCreatedAt(), job.getStartedAt(), job.getFinishedAt(), job.getExpiresAt());
    }
}
