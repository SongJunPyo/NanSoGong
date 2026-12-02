package com.nansogong.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 쿠폰 추천안 재생성 요청 (POST /api/stores/{storeId}/coupons/suggestions/{suggestionId}/regenerations, #195)
 *
 * @param request 사장님이 바꾸고 싶은 점 (자연어). AI 작업 입력과 새 버전의 change_reason 에 들어간다
 */
public record CouponRegenerateRequest(
        @NotBlank @Size(max = 300) String request
) {}
