package com.nansogong.dto;

import com.nansogong.model.Execution;
import com.nansogong.model.ExecutionOperation;
import com.nansogong.model.ExecutionStatus;

import java.time.Instant;
import java.util.Map;

/**
 * 승인 뒤 외부 실행 한 건 (execution 행, 에이전트 · 승인 도메인 #227). 쿠폰 · 발주 쪽이 실행 · 결과 반영 · 화면 조회에 쓴다.
 *
 * @param requestBody 외부로 보낼 본문 (승인할 때 만든 그대로)
 * @param errorMsg    실패 · 확인 필요 사유 (사장님에게 보여 줄 수 있는 문장)
 * @param checkCount  결과를 모를 때(CHECKING) 외부에 조회한 횟수
 */
public record ApprovalExecution(Long executionId, Long storeId, Long couponId, ExecutionOperation operation, String idempotencyKey,
                                Map<String, Object> requestBody, ExecutionStatus status, String externalRef, String errorMsg, int checkCount,
                                Instant executedAt, Instant lastCheckedAt, Instant resolvedAt) {

    public static ApprovalExecution from(Execution e) {
        return new ApprovalExecution(e.getId(), e.getStoreId(), e.getCouponId(), e.getOperation(), e.getIdempotencyKey(), e.getRequestBody(),
                e.getStatus(), e.getExternalRef(), e.getErrorMsg(), e.checkCount(), e.getExecutedAt(), e.getLastCheckedAt(), e.getResolvedAt());
    }
}
