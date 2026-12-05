package com.nansogong.dto;

import com.nansogong.model.ApprovalDecision;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 발주 추천안 결정 (POST /api/stores/{storeId}/purchase-orders/suggestions/{suggestionId}/decisions, #400 · #463). 쿠폰 결정(#226)과 같은 모양
 * + 승인할 후보. 버전은 경로의 suggestionId(그 버전의 제안 번호)로 정해진다.
 * @param reason      보류 · 반려 이유 (선택). 승인에도 남길 수 있다
 * @param candidateId 승인할 후보 (payload candidates[].candidateId). 승인이면 필수 (없으면 400), 보류 · 반려면 보지 않는다
 */
public record PurchaseDecisionRequest(@NotNull ApprovalDecision decision, @Size(max = 500) String reason,
                                      @Size(max = 20) String candidateId) {}
