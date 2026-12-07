package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.CouponPosSyncResponse;
import com.nansogong.service.CouponPosSyncService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 승인한 쿠폰의 POS 반영 결과 · 재시도 (구현-2-8 ②, #227 · #393 · UF-07 7 · UF-20). 반영 전 확인은 1분마다 도는 작업이, 반영은 POS 플러그인이 받아 가면서 한다 */
@RestController
@RequestMapping("/api/stores/{storeId}/coupons/{couponId}")
@RequiredArgsConstructor
public class CouponPosSyncController {

    private final CouponPosSyncService couponPosSyncService;

    @GetMapping("/pos-sync")
    @Operation(summary = "쿠폰 POS 반영 결과",
            description = "PENDING 반영 대기(executionStatus CHECKING 이면 POS 플러그인이 받아 가기를 기다림) · SYNCED 완료(플러그인이 받아 감) · "
                    + "FAILED 실패(retryable). CHECKING · UNSUPPORTED 는 예전 POS 등록 방식에서 남은 값.")
    public CouponPosSyncResponse status(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long couponId) {
        return couponPosSyncService.status(LoginMember.id(jwt), storeId, couponId);
    }

    @PostMapping("/sync-retries")
    @Operation(summary = "쿠폰 POS 등록 재시도",
            description = "다시 보낼 만한 실패(FAILED)만 같은 실행으로 다시 확인합니다 (다음 작업 회차, 202). 아니면 409: "
                    + "COUPON_POS_CHECKING(플러그인 대기) · COUPON_POS_ALREADY_SYNCED · COUPON_POS_ALREADY_PENDING · COUPON_POS_UNSUPPORTED · COUPON_POS_NOT_RETRYABLE(기간 만료 · 조건 변경).")
    public ResponseEntity<CouponPosSyncResponse> retry(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long couponId) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(couponPosSyncService.retry(LoginMember.id(jwt), storeId, couponId));
    }
}
