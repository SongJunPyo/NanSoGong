package com.nansogong.dto;

import com.nansogong.model.ApprovalDecision;
import com.nansogong.model.SuggestionStatus;

import java.time.Instant;

/**
 * 결정 결과 (#226)
 * @param coupon 승인이면 만든 쿠폰 (POS 반영 대기), 보류 · 반려면 null
 */
public record CouponDecisionResponse(Long suggestionId, ApprovalDecision decision, SuggestionStatus suggestionStatus, Long approvalId,
                                     String reason, Instant decidedAt, CouponResponse coupon) {}
