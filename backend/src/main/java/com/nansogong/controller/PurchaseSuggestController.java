package com.nansogong.controller;

import com.nansogong.common.LoginMember;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 발주 신청 = 품목 단위 AI 발주 제안 시작 (구현-3-8 · 3-9, UF-12, #305 · #463) · 추천안 직접 수정 · 재생성 · 후보 승인 · 보류 · 반려 (구현-3-10 · 3-11, #400 · #463).
 * 진행 · 결과는 공통 API 로 본다: GET /api/stores/{storeId}/agent/jobs/{jobId} → SUCCEEDED 면 suggestionId 로 /agent/suggestions/{suggestionId}
 */
@RestController
@RequestMapping("/api/stores/{storeId}/purchase-orders")
@RequiredArgsConstructor
public class PurchaseSuggestController {

    private final PurchaseSuggestService purchaseSuggestService;
    private final PurchaseApprovalService purchaseApprovalService;

    @PostMapping("/suggestion-jobs")
    @Operation(summary = "발주 신청 (AI 발주 추천 시작)",
            description = "품목마다 AI 작업 하나를 시작합니다 (재고 부족 알림의 '발주 신청'은 그 품목 하나). 그 품목에 검토 대기 · 보류 중인 추천안이 있으면 "
                    + "새로 만들지 않고 그 추천안 번호(suggestionId)를, 작업이 진행 중이면 그 작업을 줍니다 (created = false). "
                    + "단골 가게 · 주 거래처 없음 · 필요량 없음은 skipped 에 사유와 함께 줍니다. "
                    + "새로 시작한 작업이 하나라도 있으면 202, 아니면 200. 없는 품목 · 사용 중지 품목은 404.")
    public ResponseEntity<PurchaseSuggestStartResponse> start(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                              @Valid @RequestBody PurchaseSuggestStartRequest request) {
        PurchaseSuggestStartResponse response = purchaseSuggestService.start(LoginMember.id(jwt), storeId, request);
        boolean created = response.started().stream().anyMatch(PurchaseSuggestStartResponse.Started::created);
        return ResponseEntity.status(created ? HttpStatus.ACCEPTED : HttpStatus.OK).body(response);
    }

    @PostMapping("/suggestions/{suggestionId}/edits")
    @Operation(summary = "발주 추천안 직접 수정",
            description = "남길 후보와 수량(candidates[{ candidateId, qty }]), 고친 이유(reason, OTHER 면 reasonText 필수)를 보내면 새 버전(OWNER_EDITED · PENDING)을 201 로 줍니다. "
                    + "보내지 않은 후보는 뺍니다. 상품 · 쇼핑몰은 바꿀 수 없습니다 (재생성). 금액은 서버가 다시 계산합니다. "
                    + "추천안에 없는 후보 · 바뀐 것 없음은 400, 최신 버전의 검토 대기 · 보류가 아니거나 AI 재추천 중이면 409.")
    public ResponseEntity<AgentSuggestionResponse> edit(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                        @PathVariable Long suggestionId, @Valid @RequestBody PurchaseEditRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(purchaseSuggestService.edit(LoginMember.id(jwt), storeId, suggestionId, request));
    }

    @PostMapping("/suggestions/{suggestionId}/regenerations")
    @Operation(summary = "발주 추천안 재생성 요청",
            description = "이 추천안의 품목으로 AI 가 다시 추천합니다 (새 버전 REGENERATE_REQUESTED). 시작하면 202 + AI 작업. "
                    + "단골 가게 추천안은 AI 없이 지금 필요량으로 바로 다시 계산해 201 + 새 추천안을 줍니다 (#423). "
                    + "같은 업무로 AI 작업이 진행 중이거나, 최신 버전의 검토 대기 · 보류가 아니거나, 이미 끝난 추천 흐름이면 409.")
    public ResponseEntity<Object> regenerate(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                             @PathVariable Long suggestionId) {
        PurchaseSuggestService.Regenerated regenerated = purchaseSuggestService.regenerate(LoginMember.id(jwt), storeId, suggestionId);
        return regenerated.job() != null
                ? ResponseEntity.status(HttpStatus.ACCEPTED).body(regenerated.job())
                : ResponseEntity.status(HttpStatus.CREATED).body(regenerated.suggestion());
    }

    @PostMapping("/suggestions/{suggestionId}/alternative-jobs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "단골 가게 발주 제안의 대안 탐색 (#423)",
            description = "단골 가게 제안에서 제휴 쇼핑몰 후보를 AI 가 찾아, 끝나면 단골 가게 줄 + 제휴몰 후보(최대 2개)로 새 버전을 만듭니다. 202 + AI 작업. "
                    + "단골 가게 제안이 아니거나, 최신 버전의 검토 대기 · 보류가 아니거나, 이미 끝난 추천 흐름이거나, 품목의 주 거래처가 그 가게가 아니게 됐거나, "
                    + "찾을 제휴 쇼핑몰이 없거나, 같은 업무로 AI 작업이 진행 중이면 409. 후보를 하나도 못 찾으면 작업이 새 버전 없이 끝납니다.")
    public AgentJobResponse searchAlternatives(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                               @PathVariable Long suggestionId) {
        return purchaseSuggestService.searchAlternatives(LoginMember.id(jwt), storeId, suggestionId);
    }

    @PostMapping("/suggestions/{suggestionId}/decisions")
    @Operation(summary = "발주 추천안 승인 · 보류 · 반려",
            description = "새로 결정하면 201, 같은 결정을 다시 보내면 처음 결과를 200. 승인은 후보 하나(candidateId, 필수)를 골라 승인 범위에 남기고 "
                    + "발주(READY_TO_SEND, 보내기 전)를 만듭니다. 거래처로 등록하지 않은 제휴 쇼핑몰 후보면 거래처를 만듭니다 (supplierCreated). "
                    + "최신 버전의 검토 대기 · 보류만 결정할 수 있습니다 (아니면 409). candidateId 가 없거나 추천안에 없으면 400, "
                    + "후보의 거래처가 없어졌거나 단골 가게로 바뀌었거나, 도착 예정일이 지났거나, 추천안 내용을 읽을 수 없으면 승인 409.")
    public ResponseEntity<PurchaseDecisionResponse> decide(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                           @PathVariable Long suggestionId, @Valid @RequestBody PurchaseDecisionRequest request) {
        PurchaseApprovalService.Decided decided = purchaseApprovalService.decide(LoginMember.id(jwt), storeId, suggestionId, request);
        return ResponseEntity.status(decided.created() ? HttpStatus.CREATED : HttpStatus.OK).body(decided.response());
    }
}
