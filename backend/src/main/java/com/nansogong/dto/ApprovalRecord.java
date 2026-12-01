package com.nansogong.dto;

import com.nansogong.model.Approval;
import com.nansogong.model.ApprovalDecision;

import java.time.Instant;

/** 사장님 결정 한 건 (approval 행). 다른 도메인에는 Entity 대신 이 모양으로 준다 */
public record ApprovalRecord(Long approvalId, Long suggestionId, ApprovalDecision decision, String reason, Long decidedByMemberId, Instant decidedAt) {
    public static ApprovalRecord from(Approval a) {
        return new ApprovalRecord(a.getId(), a.getSuggestionId(), a.getDecision(), a.getReason(), a.getDecidedByMemberId(), a.getDecidedAt());
    }
}
