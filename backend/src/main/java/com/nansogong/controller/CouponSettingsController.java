package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.CouponSettingsRequest;
import com.nansogong.dto.CouponSettingsResponse;
import com.nansogong.service.CouponSettingsService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 쿠폰(프로모션) 운영 설정 — 목표 · 월 예산 · 제외 메뉴 · 제외 시간대 · 재조정 한도 (UF-07 1단계, #149) */
@RestController
@RequestMapping("/api/stores/{storeId}/coupons/settings")
@RequiredArgsConstructor
public class CouponSettingsController {
    private final CouponSettingsService couponSettingsService;

    @GetMapping
    @Operation(summary = "쿠폰 운영 설정 조회", description = "저장한 적이 없으면 configured=false 와 기본값(재조정 한도 2)을 줍니다.")
    public CouponSettingsResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return couponSettingsService.get(LoginMember.id(jwt), storeId);
    }

    @PutMapping
    @Operation(summary = "쿠폰 운영 설정 저장", description = "통째로 바꿉니다. 다음 AI 쿠폰 추천부터 이 기준을 씁니다.")
    public CouponSettingsResponse update(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                         @Valid @RequestBody CouponSettingsRequest request) {
        return couponSettingsService.update(LoginMember.id(jwt), storeId, request);
    }
}
