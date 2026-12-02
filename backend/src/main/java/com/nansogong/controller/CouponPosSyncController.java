package com.nansogong.controller;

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

/** 승인한 쿠폰의 POS 반영 결과 · 재시도 (구현-2-8 ②, #227 · UF-07 7 · UF-20). 등록 자체는 1분마다 도는 작업이 한다 */
@RestController
@RequestMapping("/api/stores/{storeId}/coupons/{couponId}")
@RequiredArgsConstructor
public class CouponPosSyncController {

    private final CouponPosSyncService couponPosSyncService;

    @GetMapping("/pos-sync")
    @Operation(summary = "쿠폰 POS 반영 결과",
            description = "PENDING 반영 대기 · SYNCED 완료 · FAILED 실패(retryable) · CHECKING 결과 확인 중 · UNSUPPORTED POS 미지원. "
                    + "여러 번 확인해도 모르면 manualCheckNeeded=true (POS 에서 직접 확인).")
    public CouponPosSyncResponse status(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long couponId) {
        return couponPosSyncService.status(Long.valueOf(jwt.getSubject()), storeId, couponId);
    }

    @PostMapping("/sync-retries")
    @Operation(summary = "쿠폰 POS 등록 재시도",
            description = "실패(FAILED)한 등록만 같은 요청 · 같은 Idempotency-Key 로 다시 보냅니다 (다음 작업 회차, 202). "
                    + "확인 중(CHECKING) · 이미 등록 · 대기 중 · POS 미지원은 409.")
    public ResponseEntity<CouponPosSyncResponse> retry(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long couponId) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(couponPosSyncService.retry(Long.valueOf(jwt.getSubject()), storeId, couponId));
    }
}
