package com.nansogong.model;

/** 사장님 결정 (approval.decision) — 승인 · 보류 · 반려 */
public enum ApprovalDecision {
    APPROVED, ON_HOLD, REJECTED;

    /** 결정 뒤 제안 상태 */
    public SuggestionStatus suggestionStatus() {
        return switch (this) {
            case APPROVED -> SuggestionStatus.APPROVED;
            case ON_HOLD -> SuggestionStatus.ON_HOLD;
            case REJECTED -> SuggestionStatus.REJECTED;
        };
    }
}
