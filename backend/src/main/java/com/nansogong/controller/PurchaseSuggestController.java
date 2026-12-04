package com.nansogong.controller;

import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.PurchaseDecisionRequest;
import com.nansogong.dto.PurchaseDecisionResponse;
import com.nansogong.dto.PurchaseEditRequest;
import com.nansogong.dto.PurchaseSuggestStartRequest;
import com.nansogong.dto.PurchaseSuggestStartResponse;
import com.nansogong.service.PurchaseApprovalService;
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
 * AI 발주 제안 시작 (구현-3-8 · 3-9, UF-12, #305) · 추천안 직접 수정 · 재생성 · 승인 · 보류 · 반려 (구현-3-10 · 3-11, #400).
 * 진행 · 결과는 공통 API 로 본다: GET /api/stores/{storeId}/agent/jobs/{jobId} → SUCCEEDED 면 suggestionId 로 /agent/suggestions/{suggestionId}
 */
@RestController
@RequestMapping("/api/stores/{storeId}/purchase-orders")
@RequiredArgsConstructor
public class PurchaseSuggestController {

    private final PurchaseSuggestService purchaseSuggestService;
    private final PurchaseApprovalService purchaseApprovalService;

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

    @PostMapping("/suggestions/{suggestionId}/edits")
    @Operation(summary = "발주 추천안 직접 수정",
            description = "남길 품목과 수량(items), 고친 이유(reason, OTHER 면 reasonText 필수)를 보내면 새 버전(OWNER_EDITED · PENDING)을 201 로 줍니다. "
                    + "보내지 않은 품목은 뺍니다 (일부만 승인할 때도 이것으로). 상품 · 거래처는 바꿀 수 없습니다 (재생성). 금액은 서버가 다시 계산합니다. "
                    + "추천안에 없는 품목 · 바뀐 것 없음은 400, 최신 버전의 검토 대기 · 보류가 아니거나 AI 재추천 중이면 409.")
    public ResponseEntity<AgentSuggestionResponse> edit(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                        @PathVariable Long suggestionId, @Valid @RequestBody PurchaseEditRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(purchaseSuggestService.edit(Long.valueOf(jwt.getSubject()), storeId, suggestionId, request));
    }

    @PostMapping("/suggestions/{suggestionId}/regenerations")
    @Operation(summary = "발주 추천안 재생성 요청",
            description = "이 추천안의 거래처 · 품목으로 AI 가 다시 추천합니다 (새 버전 REGENERATE_REQUESTED). 시작하면 202. "
                    + "같은 업무로 AI 작업이 진행 중이거나, 최신 버전의 검토 대기 · 보류가 아니거나, 이미 끝난 추천 흐름이면 409.")
    public ResponseEntity<AgentJobResponse> regenerate(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                       @PathVariable Long suggestionId) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(purchaseSuggestService.regenerate(Long.valueOf(jwt.getSubject()), storeId, suggestionId));
    }

    @PostMapping("/suggestions/{suggestionId}/decisions")
    @Operation(summary = "발주 추천안 승인 · 보류 · 반려",
            description = "새로 결정하면 201, 같은 결정을 다시 보내면 처음 결과를 200. 승인하면 승인 범위를 남기고 발주(READY_TO_SEND, 보내기 전)를 만듭니다. "
                    + "최신 버전의 검토 대기 · 보류만 결정할 수 있습니다 (아니면 409). 거래처가 없어졌거나 단골 가게로 바뀌었거나, "
                    + "사용 중지된 품목이 있거나, 추천안 내용을 읽을 수 없으면 승인 409.")
    public ResponseEntity<PurchaseDecisionResponse> decide(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                           @PathVariable Long suggestionId, @Valid @RequestBody PurchaseDecisionRequest request) {
        PurchaseApprovalService.Decided decided = purchaseApprovalService.decide(Long.valueOf(jwt.getSubject()), storeId, suggestionId, request);
        return ResponseEntity.status(decided.created() ? HttpStatus.CREATED : HttpStatus.OK).body(decided.response());
    }
}
