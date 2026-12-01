package com.nansogong.controller;

import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.CouponEditRequest;
import com.nansogong.service.AgentJobStartService;
import com.nansogong.service.CouponSuggestService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 쿠폰(프로모션) 제안 — 시작 (구현-2-6 ③, #151) · 직접 수정 (구현-2-7 ①, #194). 진행 · 결과는 공통 API 로 본다:
 * GET /api/stores/{storeId}/agent/jobs/{jobId} → SUCCEEDED 면 suggestionId 로 /agent/suggestions/{suggestionId}
 */
@RestController
@RequestMapping("/api/stores/{storeId}/coupons")
@RequiredArgsConstructor
public class CouponSuggestController {
    private final CouponSuggestService couponSuggestService;

    @PostMapping("/suggestion-jobs")
    @Operation(summary = "AI 쿠폰 제안 시작",
            description = "새로 시작하면 202, 같은 업무가 진행 중이면 그 작업을 200 으로 줍니다. 결과 제안은 PENDING(승인 가능) 또는 NEEDS_FIX(보류: evidence.issues 가 사유 · 보완 항목)입니다.")
    public ResponseEntity<AgentJobResponse> start(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        AgentJobStartService.Started started = couponSuggestService.start(Long.valueOf(jwt.getSubject()), storeId);
        return ResponseEntity.status(started.created() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(started.job());
    }

    @PostMapping("/suggestions/{suggestionId}/edits")
    @Operation(summary = "쿠폰 추천안 조건 직접 수정",
            description = "고친 조건을 다시 검증해 통과하면 새 버전(OWNER_EDITED · PENDING)을 201 로 줍니다. 실패하면 저장하지 않고 422 + validation. "
                    + "최신 버전의 검토 대기 · 보완 필요(VALIDATION)만 고칠 수 있습니다 (아니면 409).")
    public ResponseEntity<AgentSuggestionResponse> edit(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                        @PathVariable Long suggestionId, @Valid @RequestBody CouponEditRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(couponSuggestService.edit(Long.valueOf(jwt.getSubject()), storeId, suggestionId, request));
    }
}
