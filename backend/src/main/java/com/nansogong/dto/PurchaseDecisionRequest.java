package com.nansogong.dto;

import com.nansogong.model.ApprovalDecision;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 발주 추천안 결정 (POST /api/stores/{storeId}/purchase-orders/suggestions/{suggestionId}/decisions, #400). 쿠폰 결정(#226)과 같은 모양
 * @param reason 보류 · 반려 이유 (선택). 승인에도 남길 수 있다
 */
public record PurchaseDecisionRequest(@NotNull ApprovalDecision decision, @Size(max = 500) String reason) {}
