package com.nansogong.service;

import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.ApprovalRecord;
import com.nansogong.dto.CouponConditionRequest;
import com.nansogong.dto.CouponDecisionRequest;
import com.nansogong.dto.CouponDecisionResponse;
import com.nansogong.dto.CouponResponse;
import com.nansogong.dto.CouponValidateResponse;
import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.exception.CouponEditRejectedException;
import com.nansogong.exception.CouponException;
import com.nansogong.model.ApprovalDecision;
import com.nansogong.model.Coupon;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.CouponRepository;
import lombok.RequiredArgsConstructor;
import jakarta.validation.Validator;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 쿠폰 추천안 승인 · 보류 · 반려 (구현-2-8 ①, #226). UF-07 5단계 · UF-19.
 * 한 트랜잭션: 업무 키 잠금 · 결정 가능 확인(에이전트) → 승인이면 POS 연동 · 현재 조건 재검증 → 결정 기록(에이전트) → 쿠폰 · 실행 요청.
 * - 승인 · POS 반영 · 실제 사용은 다른 상태다. 승인하면 쿠폰은 PENDING(반영 대기)이고, POS 등록은 CouponPosSyncService 가 실행한다 (#227)
 * - 같은 결정을 두 번 보내면(동시 포함) 처음 결과를 돌려준다 (업무 키 잠금 뒤 확인 · coupon.workflow_key · execution.idempotency_key UNIQUE)
 * - POS 연동이 없는 매장은 승인 전에 409 (coupon.integration_id 가 NOT NULL, UF-07 "연결되지 않은 경우 사유와 보완 경로 안내").
 *   #226 "정해야 할 것" (가)안으로 만들었다 — 결정이 바뀌면 여기를 고친다
 */
@Service
@RequiredArgsConstructor
public class CouponApprovalService {

    private final StoreService storeService;
    private final ApprovalService approvalService;               // 결정 · 실행 요청은 에이전트 · 승인 쪽 service 로만
    private final IntegrationService integrationService;         // POS 연동은 연동 쪽 service 로만
    private final CouponSuggestService couponSuggestService;
    private final CouponRepository couponRepository;
    private final JsonMapper jsonMapper;
    private final Validator validator;

    /** @return 결정 결과와, 이번 요청이 새로 결정했는지(false = 같은 결정을 다시 보냄) */
    public record Decided(CouponDecisionResponse response, boolean created) {}

    @Transactional
    public Decided decide(Long memberId, Long storeId, Long suggestionId, CouponDecisionRequest request) {
        storeService.checkOwner(memberId, storeId);
        ApprovalDecision decision = request.decision();
        if (decision == ApprovalDecision.APPROVED) couponRepository.lockOwnerRequest(storeId, "manage");
        // 이 트랜잭션에서 제안을 처음 읽는 호출이어야 한다 (잠근 뒤의 상태를 보려고)
        ApprovalService.Decidable target = approvalService.lockForDecision(storeId, suggestionId, SuggestionType.COUPON, decision);
        AgentSuggestionResponse suggestion = target.suggestion();
        if (target.repeated() != null) {
            return new Decided(response(suggestion.suggestionId(), target.repeated(), couponOf(decision, suggestion.workflowKey())), false);
        }
        String reason = request.reason() == null || request.reason().isBlank() ? null : request.reason().strip();
        if (decision != ApprovalDecision.APPROVED) {
            ApprovalRecord record = approvalService.record(storeId, suggestionId, memberId, decision, reason, null);
            return new Decided(response(suggestionId, record, null), true);
        }

        Long integrationId = posIntegration(storeId);
        CouponConditionRequest condition = conditionOf(suggestion);
        // 승인 시점의 현재 조건으로 다시 검증 (UF-19: 지난 시작일 · 그사이 다른 쿠폰 승인으로 예산 초과 등)
        CouponValidateResponse validation = couponSuggestService.validate(memberId, storeId, condition);
        if (!validation.valid()) {
            throw new CouponEditRejectedException(validation, "지금 조건으로는 승인할 수 없어요. 표시된 항목을 고치거나 새로 추천받아 주세요");
        }

        ApprovalRecord record = approvalService.record(storeId, suggestionId, memberId, decision, reason, suggestion.payload());
        Map<String, Object> conditions = new LinkedHashMap<>(suggestion.payload());
        conditions.put("maxDiscountAmount", validation.calculated().maxDiscountAmount());   // #150 예산 사용액이 읽는다
        Coupon coupon = couponRepository.save(Coupon.approved(storeId, record.approvalId(), integrationId, condition.name(),
                jsonMapper.writeValueAsString(conditions), condition.validFrom(), condition.validTo(), condition.issueQty(),
                condition.usageLimitQty(), suggestion.workflowKey()));
        Map<String, Object> body = new LinkedHashMap<>(conditions);
        body.put("couponId", coupon.getId());
        body.put("integrationId", integrationId);
        approvalService.createCouponExecution(storeId, record.approvalId(), coupon.getId(), "COUPON_CREATE:" + suggestion.workflowKey(), body);
        return new Decided(response(suggestionId, record, CouponResponse.from(coupon)), true);
    }

    /** 이 매장의 연결된 POS 연동 (토스플레이스). 여럿이면 번호가 가장 작은 것. 없으면 409 */
    private Long posIntegration(Long storeId) {
        return integrationService.getConnections(storeId, IntegrationProvider.TOSS_PLACE).stream()
                .filter(c -> c.status() == IntegrationStatus.CONNECTED)
                .map(IntegrationConnectionResponse::integrationId)
                .min(Comparator.naturalOrder())
                .orElseThrow(() -> new CouponException(HttpStatus.CONFLICT, "COUPON_POS_NOT_CONNECTED",
                        "POS 가 연결되지 않아 쿠폰을 등록할 수 없어요. POS 연동을 먼저 해 주세요"));
    }

    /**
     * 제안 payload(검증 요청과 같은 모양) → 조건. 읽을 수 없거나 형식 규칙(@NotBlank · @Size 등, 검증 API 의 @Valid 와 같은 규칙)에
     * 맞지 않으면 승인할 수 없다 (#226 리뷰: convertValue 는 Bean Validation 을 거치지 않는다)
     */
    private CouponConditionRequest conditionOf(AgentSuggestionResponse suggestion) {
        CouponConditionRequest condition;
        try {
            condition = jsonMapper.convertValue(suggestion.payload(), CouponConditionRequest.class);
        } catch (RuntimeException e) {
            throw notApprovable();
        }
        if (condition == null || !validator.validate(condition).isEmpty()) {
            throw notApprovable();
        }
        return condition;
    }

    private static CouponException notApprovable() {
        return new CouponException(HttpStatus.CONFLICT, "COUPON_SUGGESTION_NOT_APPROVABLE",
                "추천안 조건을 읽을 수 없어 승인할 수 없어요. 새로 추천받아 주세요");
    }

    private CouponResponse couponOf(ApprovalDecision decision, String workflowKey) {
        return decision == ApprovalDecision.APPROVED ? couponRepository.findByWorkflowKey(workflowKey).map(CouponResponse::from).orElse(null) : null;
    }

    private static CouponDecisionResponse response(Long suggestionId, ApprovalRecord record, CouponResponse coupon) {
        return new CouponDecisionResponse(suggestionId, record.decision(), record.decision().suggestionStatus(), record.approvalId(),
                record.reason(), record.decidedAt(), coupon);
    }
}
