package com.nansogong.dto;

import com.nansogong.model.ApprovalDecision;
import com.nansogong.model.SuggestionStatus;

import java.time.Instant;

/**
 * 발주 추천안 결정 결과 (#400 · #463)
 * @param purchaseOrder   승인이면 만든 발주 (READY_TO_SEND), 보류 · 반려면 null
 * @param supplierCreated 이번 승인이 등록 안 된 제휴 쇼핑몰 거래처(DISCOVERED)를 새로 만들었는지 → 화면이 쇼핑몰 연결을 안내한다
 */
public record PurchaseDecisionResponse(Long suggestionId, ApprovalDecision decision, SuggestionStatus suggestionStatus, Long approvalId,
                                       String reason, Instant decidedAt, PurchaseOrderResponse purchaseOrder, boolean supplierCreated) {}
