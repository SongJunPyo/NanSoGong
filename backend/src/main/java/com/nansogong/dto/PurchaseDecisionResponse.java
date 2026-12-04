package com.nansogong.dto;

import com.nansogong.model.ApprovalDecision;
import com.nansogong.model.SuggestionStatus;

import java.time.Instant;

/**
 * 발주 추천안 결정 결과 (#400)
 * @param purchaseOrder 승인이면 만든 발주 (READY_TO_SEND, 보내기는 P5), 보류 · 반려면 null
 */
public record PurchaseDecisionResponse(Long suggestionId, ApprovalDecision decision, SuggestionStatus suggestionStatus, Long approvalId,
                                       String reason, Instant decidedAt, PurchaseOrderResponse purchaseOrder) {}
