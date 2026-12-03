package com.nansogong.controller;

import com.nansogong.dto.PurchaseSuggestStartRequest;
import com.nansogong.dto.PurchaseSuggestStartResponse;
import com.nansogong.service.PurchaseSuggestService;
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
 * AI 발주 제안 시작 (구현-3-8 · 3-9, UF-12, #305). 진행 · 결과는 공통 API 로 본다:
 * GET /api/stores/{storeId}/agent/jobs/{jobId} → SUCCEEDED 면 suggestionId 로 /agent/suggestions/{suggestionId}
 */
@RestController
@RequestMapping("/api/stores/{storeId}/purchase-orders")
@RequiredArgsConstructor
public class PurchaseSuggestController {

    private final PurchaseSuggestService purchaseSuggestService;

    @PostMapping("/suggestion-jobs")
    @Operation(summary = "AI 발주 추천 시작",
            description = "거래처마다 AI 작업 하나를 시작합니다 (jobs). 본문 없이 보내면 발주 필요 목록에서 필요량이 있는 품목 전부, "
                    + "itemIds 를 보내면 그 품목만 (재고 부족 알림의 '발주 검토'). 단골 가게 · 주 거래처 없음 · 필요량 없음은 skipped 에 사유와 함께 줍니다. "
                    + "새로 시작한 작업이 하나라도 있으면 202, 모두 진행 중이거나 시작할 작업이 없으면 200. 없는 품목은 404.")
    public ResponseEntity<PurchaseSuggestStartResponse> start(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                              @Valid @RequestBody(required = false) PurchaseSuggestStartRequest request) {
        PurchaseSuggestStartResponse response = purchaseSuggestService.start(Long.valueOf(jwt.getSubject()), storeId, request);
        boolean created = response.jobs().stream().anyMatch(PurchaseSuggestStartResponse.Job::created);
        return ResponseEntity.status(created ? HttpStatus.ACCEPTED : HttpStatus.OK).body(response);
    }
}
