package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.CouponPerformancePageResponse;
import com.nansogong.dto.CouponPerformanceResponse;
import com.nansogong.dto.CouponRedemptionPageResponse;
import com.nansogong.model.CouponPeriodStatus;
import com.nansogong.service.CouponPerformanceService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/stores/{storeId}/coupons")
@RequiredArgsConstructor
public class CouponPerformanceController {
    private final CouponPerformanceService performance;

    @GetMapping
    @Operation(summary = "혜택 사용 현황 목록", description = "운영 기간이 조회 기간과 겹치는 승인 쿠폰입니다. 사용 수치는 저장된 기록 한정이며 수집 완료가 아닙니다.")
    public CouponPerformancePageResponse list(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) CouponPeriodStatus status,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return performance.list(LoginMember.id(jwt), storeId, from, to, status, page, size);
    }

    @GetMapping("/{couponId}/performance")
    @Operation(summary = "혜택 사용 실적과 매장 매출 전후 관측 비교", description = "매장 전체 매출의 비교이며 쿠폰의 인과 효과나 대상 메뉴/시간대만의 변화가 아닙니다.")
    public CouponPerformanceResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long couponId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return performance.performance(LoginMember.id(jwt), storeId, couponId, from, to);
    }

    @GetMapping("/{couponId}/redemptions")
    @Operation(summary = "저장된 혜택 사용·취소·환불 내역", description = "이벤트 발생일 기준 최신순입니다. 사용일 코호트의 집계 건수와 다를 수 있습니다.")
    public CouponRedemptionPageResponse events(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long couponId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return performance.events(LoginMember.id(jwt), storeId, couponId, from, to, page, size);
    }
}
