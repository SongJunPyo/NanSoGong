package com.nansogong.dto;

import com.nansogong.model.ApprovalDecision;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 쿠폰 추천안 결정 (POST /api/stores/{storeId}/coupons/suggestions/{suggestionId}/decisions, #226)
 * @param reason 보류 · 반려 이유 (선택). 승인에도 남길 수 있다
 */
public record CouponDecisionRequest(@NotNull ApprovalDecision decision, @Size(max = 500) String reason) {}
