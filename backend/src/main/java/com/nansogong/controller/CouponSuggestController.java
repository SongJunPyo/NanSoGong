package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentRunningJobResponse;
import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.CouponDecisionRequest;
import com.nansogong.dto.CouponDecisionResponse;
import com.nansogong.dto.CouponEditRequest;
import com.nansogong.dto.CouponRegenerateRequest;
import com.nansogong.service.AgentJobStartService;
import com.nansogong.service.CouponApprovalService;
import com.nansogong.service.CouponSuggestService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 쿠폰(프로모션) 제안 — 시작 (구현-2-6 ③, #151) · 직접 수정 (구현-2-7 ①, #194) · 재생성 요청 (구현-2-7 ②, #195) · 승인 · 보류 · 반려 (구현-2-8 ①, #226). 진행 · 결과는 공통 API 로 본다:
 * GET /api/stores/{storeId}/agent/jobs/{jobId} → SUCCEEDED 면 suggestionId 로 /agent/suggestions/{suggestionId}
 */
@RestController
@RequestMapping("/api/stores/{storeId}/coupons")
@RequiredArgsConstructor
public class CouponSuggestController {
    private final CouponSuggestService couponSuggestService;
    private final CouponApprovalService couponApprovalService;

    @PostMapping("/suggestion-jobs")
    @Operation(summary = "AI 쿠폰 제안 시작",
            description = "새로 시작하면 202, 같은 업무가 진행 중이면 그 작업을 200 으로 줍니다. 결과 제안은 PENDING(승인 가능) 또는 NEEDS_FIX(보류: evidence.issues 가 사유 · 보완 항목)입니다.")
    public ResponseEntity<AgentJobResponse> start(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        AgentJobStartService.Started started = couponSuggestService.start(LoginMember.id(jwt), storeId);
        return ResponseEntity.status(started.created() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(started.job());
    }

    @GetMapping("/suggestion-jobs/running-job")
    @Operation(summary = "진행 중인 AI 쿠폰 제안 작업",
            description = "suggestionId 가 없으면 새 추천 작업, 있으면 그 추천의 업무로 도는 작업(다시 추천)을 runningJob 으로 줍니다. 없으면 null. "
                    + "없거나 다른 매장 · 쿠폰이 아닌 추천 번호는 404. 진행 상태는 GET …/agent/jobs/{jobId} 로 봅니다.")
    public AgentRunningJobResponse running(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                           @RequestParam(required = false) Long suggestionId) {
        return couponSuggestService.running(LoginMember.id(jwt), storeId, suggestionId);
    }

    @PostMapping("/suggestions/{suggestionId}/edits")
    @Operation(summary = "쿠폰 추천안 조건 직접 수정",
            description = "고친 조건을 다시 검증해 통과하면 새 버전(OWNER_EDITED · PENDING)을 201 로 줍니다. 실패하면 저장하지 않고 422 + validation. "
                    + "최신 버전의 검토 대기 · 보완 필요(VALIDATION)만 고칠 수 있습니다 (아니면 409).")
    public ResponseEntity<AgentSuggestionResponse> edit(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                        @PathVariable Long suggestionId, @Valid @RequestBody CouponEditRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(couponSuggestService.edit(LoginMember.id(jwt), storeId, suggestionId, request));
    }

    @PostMapping("/suggestions/{suggestionId}/regenerations")
    @Operation(summary = "쿠폰 추천안 재생성 요청",
            description = "바꾸고 싶은 점(request, 1 ~ 300자)과 이 추천안으로 AI 가 새 버전(REGENERATE_REQUESTED)을 만듭니다. 시작하면 202. "
                    + "같은 업무로 AI 작업이 진행 중이면 409(COUPON_SUGGESTION_JOB_RUNNING). 최신 버전의 검토 대기 · 보완 필요 · 보류만 요청할 수 있습니다 (아니면 409).")
    public ResponseEntity<AgentJobResponse> regenerate(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                       @PathVariable Long suggestionId, @Valid @RequestBody CouponRegenerateRequest request) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(couponSuggestService.regenerate(LoginMember.id(jwt), storeId, suggestionId, request.request()));
    }

    @PostMapping("/suggestions/{suggestionId}/decisions")
    @Operation(summary = "쿠폰 추천안 승인 · 보류 · 반려",
            description = "새로 결정하면 201, 같은 결정을 다시 보내면 처음 결과를 200. 승인하면 현재 조건으로 다시 검증하고(실패 422 + validation) "
                    + "쿠폰을 POS 반영 대기(PENDING)로 만듭니다. 최신 버전의 검토 대기 · 보류만 결정할 수 있습니다 (아니면 409). POS 연동이 없으면 409.")
    public ResponseEntity<CouponDecisionResponse> decide(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                         @PathVariable Long suggestionId, @Valid @RequestBody CouponDecisionRequest request) {
        CouponApprovalService.Decided decided = couponApprovalService.decide(LoginMember.id(jwt), storeId, suggestionId, request);
        return ResponseEntity.status(decided.created() ? HttpStatus.CREATED : HttpStatus.OK).body(decided.response());
    }
}
