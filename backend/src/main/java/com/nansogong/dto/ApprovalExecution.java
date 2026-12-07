package com.nansogong.dto;

import com.nansogong.model.Execution;
import com.nansogong.model.ExecutionOperation;
import com.nansogong.model.ExecutionStatus;

import java.time.Instant;
import java.util.Map;

/**
 * 승인 뒤 외부 실행 한 건 (execution 행, 에이전트 · 승인 도메인 #227). 쿠폰 · 발주 쪽이 실행 · 결과 반영 · 화면 조회에 쓴다.
 *
 * @param approvedBy  승인한 회원 (보내기 직전 재검증을 그 사장님 권한으로 한다)
 * @param requestBody 외부로 보낼 본문 (승인할 때 만든 그대로)
 * @param errorMsg    실패 · 확인 필요 사유 (사장님에게 보여 줄 수 있는 문장)
 * @param checkCount  결과를 모를 때(CHECKING) 외부에 조회한 횟수
 * @param retryable   FAILED 일 때 다시 보내 볼 만한지 (기간 만료 · 조건 변경이면 false)
 * @param scopeCheck  보내기 직전 승인 범위 · 현재 조건 대조 결과 { checkedAt, valid, issues }. 아직 없으면 null
 * @param purchaseOrderId 발주 전송 대상 (발주면, #408)
 * @param resultSummary   결과 · 확인된 성공 범위 (발주면 접수 · 거절 줄). 없으면 null
 */
public record ApprovalExecution(Long executionId, Long storeId, Long couponId, Long purchaseOrderId, Long approvedBy, ExecutionOperation operation, String idempotencyKey,
                                Map<String, Object> requestBody, ExecutionStatus status, String externalRef, String errorMsg, int checkCount,
                                boolean retryable, Map<String, Object> scopeCheck, Map<String, Object> resultSummary,
                                Instant executedAt, Instant lastCheckedAt, Instant resolvedAt) {

    public static ApprovalExecution from(Execution e, Long approvedBy) {
        return new ApprovalExecution(e.getId(), e.getStoreId(), e.getCouponId(), e.getPurchaseOrderId(), approvedBy, e.getOperation(), e.getIdempotencyKey(), e.getRequestBody(),
                e.getStatus(), e.getExternalRef(), e.getErrorMsg(), e.checkCount(), e.retryable(), e.getScopeCheck(), e.getResultSummary(), e.getExecutedAt(),
                e.getLastCheckedAt(), e.getResolvedAt());
    }
}
