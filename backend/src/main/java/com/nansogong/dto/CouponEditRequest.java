package com.nansogong.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 쿠폰 추천안 직접 수정 (POST /api/stores/{storeId}/coupons/suggestions/{suggestionId}/edits, #194)
 *
 * @param condition    고친 조건 전체 (검증 요청 · 제안 payload 와 같은 모양)
 * @param changeReason 수정 이유 (선택). 새 버전의 change_reason
 */
public record CouponEditRequest(
        @NotNull @Valid CouponConditionRequest condition,
        @Size(max = 500) String changeReason
) {}
