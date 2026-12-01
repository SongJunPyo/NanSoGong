package com.nansogong.service;

import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.ApprovalRecord;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Approval;
import com.nansogong.model.ApprovalDecision;
import com.nansogong.model.Execution;
import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionStatus;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.ApprovalRepository;
import com.nansogong.repository.ExecutionRepository;
import com.nansogong.repository.SuggestionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;

/**
 * 제안 결정(승인 · 보류 · 반려)과 승인 뒤 실행 요청 (에이전트 · 승인 도메인, #226).
 * 쿠폰 · 발주 쪽이 한 트랜잭션 안에서 차례로 부른다: lockForDecision → (각 도메인의 재검증) → record → (각 도메인 저장) → createCouponExecution.
 * 그래서 모든 메서드는 부르는 쪽 트랜잭션 안에서만 쓴다 (MANDATORY). 매장 권한은 부르는 쪽이 확인한다.
 */
@Service
@RequiredArgsConstructor
public class ApprovalService {

    private final SuggestionRepository suggestionRepository;
    private final AgentJobRepository agentJobRepository;
    private final ApprovalRepository approvalRepository;
    private final ExecutionRepository executionRepository;

    /**
     * 결정할 제안
     * @param repeated 같은 결정이 이미 끝났으면 그 결정 (같은 요청을 두 번 보냄 → 처음 결과를 돌려준다). 아니면 null
     */
    public record Decidable(AgentSuggestionResponse suggestion, ApprovalRecord repeated) {}

    /**
     * 업무 키를 먼저 잠그고 나서 제안을 읽어 결정할 수 있는지 확인한다 (#194 수정과 같은 잠금 순서 → AI 저장과 교착 없음).
     * <b>이 트랜잭션에서 제안을 처음 읽는 호출이어야 한다</b> (먼저 읽은 제안이 영속성 컨텍스트에 남으면 잠근 뒤 상태를 못 본다).
     * - 없거나 다른 매장 · 다른 유형: 404
     * - 이미 같은 결정을 했으면 repeated 로 돌려준다
     * - 최신 버전 · 검토 대기 또는 보류가 아니면 409, 승인인데 같은 업무 키에 승인 버전이 있으면 409 (#151 리뷰), AI 재추천 중이면 409
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Decidable lockForDecision(Long storeId, Long suggestionId, SuggestionType type, ApprovalDecision decision) {
        String workflowKey = suggestionRepository.findWorkflowKey(suggestionId, storeId, type)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "제안을 찾을 수 없어요"));
        suggestionRepository.lockWorkflow(storeId, workflowKey);
        Suggestion current = suggestionRepository.findById(suggestionId).orElseThrow();
        if (current.getStatus() == decision.suggestionStatus()) {
            ApprovalRecord done = approvalRepository.findFirstBySuggestionIdOrderByIdDesc(suggestionId).map(ApprovalRecord::from).orElse(null);
            if (done != null && done.decision() == decision) {
                return new Decidable(AgentSuggestionResponse.from(current), done);
            }
        }
        Suggestion latest = suggestionRepository.findFirstByStoreIdAndWorkflowKeyOrderByVersionDesc(storeId, workflowKey).orElseThrow();
        if (!latest.getId().equals(current.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "더 새로운 버전이 있어요. 최신 추천안으로 결정해 주세요");
        }
        if (current.getStatus() != SuggestionStatus.PENDING && current.getStatus() != SuggestionStatus.ON_HOLD) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "검토 대기 · 보류인 추천안만 결정할 수 있어요: " + current.getStatus());
        }
        if (decision == ApprovalDecision.APPROVED
                && !suggestionRepository.findByStoreIdAndWorkflowKeyAndStatusIn(storeId, workflowKey, EnumSet.of(SuggestionStatus.APPROVED)).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 승인한 추천안이 있어요. 새로 추천받아 주세요");
        }
        for (AgentJobType jobType : AgentJobType.values()) {
            if (jobType.suggestionType() == type && agentJobRepository.existsActive(storeId, jobType, workflowKey)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "AI 가 다시 추천하는 중이에요. 끝난 뒤 결정해 주세요");
            }
        }
        return new Decidable(AgentSuggestionResponse.from(current), null);
    }

    /** 결정을 기록하고 제안 상태를 바꾼다. lockForDecision 뒤에 같은 트랜잭션에서 부른다 */
    @Transactional(propagation = Propagation.MANDATORY)
    public ApprovalRecord record(Long storeId, Long suggestionId, Long memberId, ApprovalDecision decision, String reason,
                                 Map<String, Object> approvedScope) {
        Suggestion suggestion = suggestionRepository.findById(suggestionId).orElseThrow();
        suggestion.decide(decision);
        Approval saved = approvalRepository.save(Approval.create(storeId, suggestionId, memberId, decision, reason,
                decision == ApprovalDecision.APPROVED ? approvedScope : null, Instant.now()));
        return ApprovalRecord.from(saved);
    }

    /** 쿠폰 POS 등록 실행 요청(COUPON_CREATE · PENDING)을 만든다. 같은 키가 있으면 그 실행 번호를 돌려준다. 실행은 #227 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Long createCouponExecution(Long storeId, Long approvalId, Long couponId, String idempotencyKey, Map<String, Object> requestBody) {
        return executionRepository.findByIdempotencyKey(idempotencyKey)
                .orElseGet(() -> executionRepository.save(Execution.couponCreate(storeId, approvalId, couponId, idempotencyKey, requestBody)))
                .getId();
    }
}
