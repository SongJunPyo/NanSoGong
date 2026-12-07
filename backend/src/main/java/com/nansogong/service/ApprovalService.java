package com.nansogong.service;

import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.ApprovalRecord;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Approval;
import com.nansogong.model.ApprovalDecision;
import com.nansogong.model.Execution;
import com.nansogong.model.ExecutionStatus;
import com.nansogong.model.ExecutionOperation;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.dto.ApprovalExecution;
import com.nansogong.dto.PurchaseCheckoutExecution;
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
import java.time.LocalDate;
import java.util.Optional;
import java.util.List;
import java.util.EnumSet;
import java.util.Map;
import java.util.function.Function;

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

    /** 사장님의 직접 쿠폰 등록·변경·종료 확인. AI 제안을 가짜로 만들지 않는다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public ApprovalRecord recordOwnerCoupon(Long storeId, Long memberId, Map<String, Object> scope, String reason) {
        return ApprovalRecord.from(approvalRepository.save(Approval.create(storeId, null, memberId,
                ApprovalDecision.APPROVED, reason, scope, Instant.now())));
    }

    /** 쿠폰 POS 등록 실행 요청(COUPON_CREATE · PENDING)을 만든다. 같은 키가 있으면 그 실행 번호를 돌려준다. 실행은 CouponPosSyncService (#227) */
    @Transactional(propagation = Propagation.MANDATORY)
    public Long createCouponExecution(Long storeId, Long approvalId, Long couponId, String idempotencyKey, Map<String, Object> requestBody) {
        return executionRepository.findByIdempotencyKey(idempotencyKey)
                .orElseGet(() -> executionRepository.save(Execution.couponCreate(storeId, approvalId, couponId, idempotencyKey, requestBody)))
                .getId();
    }

    // ---- 쿠폰 POS 등록 실행 (#227). 쿠폰 쪽(CouponPosSyncService)이 부른다 ----
    // 결과 반영 메서드는 실행 행을 잠근 뒤 지금 상태를 보고, 이미 다른 회차 · 서버가 끝낸 실행이면 바꾸지 않고 false 를 돌려준다
    // (서버가 여러 대일 때 한쪽이 보내는 중인 실행을 다른 쪽이 조회해 SUCCEEDED 를 FAILED 로 덮지 않게, #294 리뷰)

    /** 보낼 쿠폰 POS 등록(PENDING)을 잡아 RUNNING 으로 바꾼다. 커밋 뒤에 외부를 부른다 (다른 회차 · 서버가 다시 집지 않게) */
    @Transactional
    public List<ApprovalExecution> claimCouponCreates(int limit, Instant now) {
        List<Execution> picked = executionRepository.lockPendingCouponCreates(limit);
        picked.forEach(e -> e.start(now));
        return picked.stream().map(this::view).toList();
    }

    /**
     * 보내기 직전 확인 중 서버가 멈춰 RUNNING 인 채로 startedBefore 보다 오래된 쿠폰 POS 반영 → 다시 시도할 수 있는 FAILED.
     * 부르는 쪽 트랜잭션 안에서 바꿔 쿠폰 상태와 같이 커밋한다 (중간에 CHECKING = 플러그인 대기로 남지 않게, #393 리뷰)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<ApprovalExecution> failStuckCouponCreates(Instant startedBefore, int limit, String message, Instant now) {
        List<Execution> picked = executionRepository.lockStuckCouponCreates(startedBefore, limit);
        picked.forEach(e -> e.fail(message, now, true));
        return picked.stream().map(this::view).toList();
    }

    /** 플러그인을 기다리던 중 쿠폰 운영 기간이 끝난 쿠폰 POS 반영 → 다시 보내도 같은 FAILED (#393). 부르는 쪽 트랜잭션 안에서 */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<ApprovalExecution> failExpiredCouponCreateWaits(LocalDate today, int limit, String message, Instant now) {
        List<Execution> picked = executionRepository.lockExpiredCouponCreateWaits(today, limit);
        picked.forEach(e -> e.fail(message, now, false));
        return picked.stream().map(this::view).toList();
    }

    /** 보내기 직전 대조 결과를 남긴다 (RUNNING 일 때만). @return 남겼는지 */
    @Transactional
    public boolean recordScopeCheck(Long executionId, Map<String, Object> result) {
        Execution e = lock(executionId);
        if (e.getStatus() != ExecutionStatus.RUNNING) return false;
        e.recordScopeCheck(result);
        return true;
    }

    /** 외부 등록 확인 → SUCCEEDED (RUNNING · CHECKING 일 때만). @return 바꿨는지 */
    @Transactional
    public boolean succeedExecution(Long executionId, String externalRef, Instant now) {
        Execution e = lock(executionId);
        if (!inFlight(e)) return false;
        e.succeed(externalRef, now);
        return true;
    }

    /** 등록되지 않은 것이 확실한 실패 → FAILED (RUNNING · CHECKING 일 때만). retryable = false 면 다시 보내도 같은 결과. @return 바꿨는지 */
    @Transactional
    public boolean failExecution(Long executionId, String message, Instant now, boolean retryable) {
        Execution e = lock(executionId);
        if (!inFlight(e)) return false;
        e.fail(message, now, retryable);
        return true;
    }

    /** 결과를 모름 → CHECKING (RUNNING · CHECKING 일 때만). @return 바꿨는지 */
    @Transactional
    public boolean markExecutionChecking(Long executionId, String message) {
        Execution e = lock(executionId);
        if (!inFlight(e)) return false;
        e.markChecking(message);
        return true;
    }

    /** 이 쿠폰의 POS 등록 실행 (없으면 빈 값). 매장 권한은 부르는 쪽이 확인한다 */
    @Transactional(readOnly = true)
    public Optional<ApprovalExecution> couponCreateOf(Long storeId, Long couponId) {
        return executionRepository.findFirstByStoreIdAndCouponIdAndOperationOrderByIdDesc(storeId, couponId, ExecutionOperation.COUPON_CREATE)
                .map(this::view);
    }

    /**
     * 실패한 쿠폰 POS 등록을 같은 실행 · 같은 키로 다시 보낼 수 있게 PENDING 으로 되돌린다. 부르는 쪽 트랜잭션 안에서만 (쿠폰 상태와 같이 바꾼다).
     * 상태별 안내 · 코드는 부르는 쪽이 미리 나눈다. 여기는 잠근 뒤 다시 확인한다: 실행이 없으면 404, 다시 보낼 수 있는 FAILED 가 아니면 409
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ApprovalExecution retryCouponCreate(Long storeId, Long couponId) {
        Execution e = lockCouponCreate(storeId, couponId);
        if (e.getStatus() != ExecutionStatus.FAILED || !e.retryable()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "다시 보낼 수 없는 상태예요: " + e.getStatus());
        }
        e.retry();
        return view(e);
    }

    private Execution lockCouponCreate(Long storeId, Long couponId) {
        Long id = executionRepository.findFirstByStoreIdAndCouponIdAndOperationOrderByIdDesc(storeId, couponId, ExecutionOperation.COUPON_CREATE)
                .map(Execution::getId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "POS 등록 요청을 찾을 수 없어요"));
        return lock(id);
    }

    // ---- 쇼핑몰 주문서 실행 (#408). 발주 쪽(PurchaseCheckoutService · PurchaseCheckoutResultService)이 부른다 ----
    // 명령 기록 · 결제 확인은 runtime_context 에 둔다. 바꿀 때는 실행 행을 잠근 뒤 지금 값을 보고 바꾼다 (잠금 순서 실행 → 발주)

    /** 주문서 실행에서 바꿀 것. null 인 칸은 그대로 둔다 (message 는 changeMessage 가 true 일 때만) */
    public record CheckoutChange(Map<String, Object> runtimeContext, ExecutionStatus status, Map<String, Object> resultSummary,
                                 String externalRef, String message, boolean changeMessage) {
        /** message 가 null 이 아니면 안내를 바꾼다 */
        public CheckoutChange(Map<String, Object> runtimeContext, ExecutionStatus status, Map<String, Object> resultSummary,
                              String externalRef, String message) {
            this(runtimeContext, status, resultSummary, externalRef, message, message != null);
        }
    }

    /** 승인의 승인 범위 (#408 주문서 명령 재료). 없거나 다른 매장 · 승인이 아니면 빈 값 */
    @Transactional(readOnly = true)
    public Optional<Map<String, Object>> approvedScopeOf(Long storeId, Long approvalId) {
        return approvalRepository.findById(approvalId)
                .filter(a -> a.getStoreId().equals(storeId) && a.getDecision() == ApprovalDecision.APPROVED && a.getApprovedScope() != null)
                .map(Approval::getApprovedScope);
    }

    /** 주문서 실행(PURCHASE_CHECKOUT · RUNNING)을 만든다. 같은 키가 있으면 그 실행 번호. 부르는 쪽 트랜잭션(발주 잠금) 안에서만 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Long createPurchaseCheckout(Long storeId, Long approvalId, Long purchaseOrderId, String idempotencyKey,
                                       Map<String, Object> requestBody) {
        return executionRepository.findByIdempotencyKey(idempotencyKey)
                .orElseGet(() -> executionRepository.saveAndFlush(
                        Execution.purchaseCheckout(storeId, approvalId, purchaseOrderId, idempotencyKey, requestBody, Instant.now())))
                .getId();
    }

    /** 이 발주의 마지막 주문서 실행 (없으면 빈 값). 매장 권한은 부르는 쪽이 확인한다 */
    @Transactional(readOnly = true)
    public Optional<PurchaseCheckoutExecution> latestPurchaseCheckout(Long storeId, Long purchaseOrderId) {
        return executionRepository.findFirstByStoreIdAndPurchaseOrderIdAndOperationOrderByIdDesc(storeId, purchaseOrderId, ExecutionOperation.PURCHASE_CHECKOUT)
                .map(ApprovalService::checkoutView);
    }

    /** 이 발주에서 만든 주문서 실행 수 (멱등 키의 회차) */
    @Transactional(readOnly = true)
    public int purchaseCheckoutCount(Long storeId, Long purchaseOrderId) {
        return (int) executionRepository.countByStoreIdAndPurchaseOrderIdAndOperation(storeId, purchaseOrderId, ExecutionOperation.PURCHASE_CHECKOUT);
    }

    @Transactional(readOnly = true)
    public Optional<PurchaseCheckoutExecution> purchaseCheckout(Long executionId) {
        return executionRepository.findById(executionId)
                .filter(e -> e.getOperation() == ExecutionOperation.PURCHASE_CHECKOUT)
                .map(ApprovalService::checkoutView);
    }

    /** 주문서 번호로 그 매장의 주문서 실행 (없으면 빈 값) */
    @Transactional(readOnly = true)
    public Optional<PurchaseCheckoutExecution> purchaseCheckoutByCheckoutId(Long storeId, String checkoutId) {
        return executionRepository.findPurchaseCheckoutByCheckoutId(storeId, checkoutId).map(ApprovalService::checkoutView);
    }

    /** 그 매장의 결제 기다리는 주문서 실행 (최근 것부터). 매장 권한은 부르는 쪽이 확인한다 */
    @Transactional(readOnly = true)
    public List<PurchaseCheckoutExecution> awaitingPurchaseCheckouts(Long storeId) {
        return executionRepository.findAwaitingPurchaseCheckouts(storeId).stream().map(ApprovalService::checkoutView).toList();
    }

    /** 30초 작업이 볼 주문서 실행 번호 (만드는 중 · 결제 기다림) */
    @Transactional(readOnly = true)
    public List<Long> purchaseCheckoutsNeedingWork(Instant now, int limit) {
        return executionRepository.findPurchaseCheckoutsNeedingWork(limit);
    }

    /**
     * 주문서 실행 행을 잠그고 change 가 정한 대로 바꾼다 (부르는 쪽 트랜잭션이 있으면 그 안에서, 없으면 새로).
     * change 가 null 을 주면 바꾸지 않는다. @return 바꾼 뒤(또는 그대로)의 값. 주문서 실행이 아니면 404
     */
    @Transactional
    public PurchaseCheckoutExecution updatePurchaseCheckout(Long executionId, Function<PurchaseCheckoutExecution, CheckoutChange> change) {
        Execution e = lock(executionId);
        if (e.getOperation() != ExecutionOperation.PURCHASE_CHECKOUT) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "주문서 실행이 아닙니다: " + executionId);
        }
        CheckoutChange c = change.apply(checkoutView(e));
        if (c == null) {
            return checkoutView(e);
        }
        Instant now = Instant.now();
        if (c.runtimeContext() != null) {
            e.replaceRuntimeContext(c.runtimeContext());
        }
        if (c.status() == ExecutionStatus.SUCCEEDED && e.getStatus() != ExecutionStatus.SUCCEEDED) {
            e.succeed(c.externalRef(), now);
        } else if (c.status() == ExecutionStatus.FAILED && e.getStatus() != ExecutionStatus.FAILED) {
            Map<String, Object> keep = e.getRuntimeContext();
            e.fail(c.message(), now, false);
            if (c.runtimeContext() != null || keep != null) {
                e.replaceRuntimeContext(c.runtimeContext() != null ? c.runtimeContext() : keep);   // fail 이 넣는 retryable 대신 주문서 기록을 그대로 둔다
            }
        }
        if (c.resultSummary() != null || c.externalRef() != null || c.changeMessage()) {
            e.recordCheckoutOutcome(c.resultSummary(), c.externalRef(), c.changeMessage() ? c.message() : e.getErrorMsg());
        }
        executionRepository.flush();
        return checkoutView(e);
    }

    private static PurchaseCheckoutExecution checkoutView(Execution e) {
        return new PurchaseCheckoutExecution(e.getId(), e.getStoreId(), e.getPurchaseOrderId(), e.getStatus(), e.getRequestBody(),
                e.getRuntimeContext(), e.getResultSummary(), e.getErrorMsg(), e.getCreatedAt());
    }

    // ---- 발주 전송 실행 (#408). 발주 쪽(PurchaseApprovalService · PurchaseOrderSendService · PurchaseOrderService)이 부른다 ----
    // 쿠폰과 같이 결과 반영은 실행 행을 잠근 뒤 지금 상태를 보고 바꾼다. 쿠폰과 달리 멈춘 RUNNING 은 실패가 아니라 확인(CHECKING)이다
    // (거래처에 이미 주문이 나갔을 수 있다)

    /** 발주 전송 실행 요청(PURCHASE_ORDER_SEND · PENDING)을 만든다. 같은 키가 있으면 그 실행 번호. lockForDecision 뒤 같은 트랜잭션에서만 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Long createPurchaseOrderExecution(Long storeId, Long approvalId, Long purchaseOrderId, String idempotencyKey,
                                             Map<String, Object> requestBody) {
        return executionRepository.findByIdempotencyKey(idempotencyKey)
                .orElseGet(() -> executionRepository.save(Execution.purchaseOrderSend(storeId, approvalId, purchaseOrderId, idempotencyKey, requestBody)))
                .getId();
    }

    /** 보낼 발주 전송(PENDING, 주문 방식이 orderMethod 인 발주)을 잡아 RUNNING 으로 바꾼다. 커밋 뒤에 외부를 부른다 */
    @Transactional
    public List<ApprovalExecution> claimPurchaseOrderSends(PurchaseOrderChannel orderMethod, int limit, Instant now) {
        List<Execution> picked = executionRepository.lockPendingPurchaseOrderSends(orderMethod.name(), limit);
        picked.forEach(e -> e.start(now));
        return picked.stream().map(this::view).toList();
    }

    /** 보내는 중 서버가 멈춰 RUNNING 으로 남은 발주 전송 → CHECKING (주문이 나갔을 수 있다). 부르는 쪽 트랜잭션 안에서 (발주 상태와 같이 바꾼다) */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<ApprovalExecution> checkStuckPurchaseOrderSends(PurchaseOrderChannel orderMethod, Instant startedBefore, int limit, String message) {
        List<Execution> picked = executionRepository.lockStuckPurchaseOrderSends(orderMethod.name(), startedBefore, limit);
        picked.forEach(e -> e.markChecking(message));
        return picked.stream().map(this::view).toList();
    }

    /**
     * 결과를 확인할 발주 전송(CHECKING, 확인 간격이 지났고 조회 횟수가 maxChecks 미만)을 잡아 조회 한 번으로 센다 (횟수 + 1 · 조회 시각).
     * 커밋 뒤에 외부에 조회하고, 결과는 succeedExecution 등으로 반영한다
     */
    @Transactional
    public List<ApprovalExecution> purchaseOrderSendsToCheck(PurchaseOrderChannel orderMethod, Instant checkedBefore, int maxChecks, int limit, Instant now) {
        List<Execution> picked = executionRepository.lockPurchaseOrderSendsToCheck(orderMethod.name(), checkedBefore, maxChecks, limit);
        picked.forEach(e -> e.recordCheck(now, null));
        return picked.stream().map(this::view).toList();
    }

    /** 외부 접수 확인 → SUCCEEDED + 결과 요약 (RUNNING · CHECKING 일 때만). @return 바꿨는지 */
    @Transactional
    public boolean succeedExecution(Long executionId, String externalRef, Map<String, Object> summary, Instant now) {
        Execution e = lock(executionId);
        if (!inFlight(e)) return false;
        e.succeed(externalRef, now);
        e.recordResult(summary);
        return true;
    }

    /** 일부만 접수 → PARTIALLY_SUCCEEDED + 확인된 성공 범위 (RUNNING · CHECKING 일 때만). @return 바꿨는지 */
    @Transactional
    public boolean partiallySucceedExecution(Long executionId, String externalRef, Map<String, Object> summary, Instant now) {
        Execution e = lock(executionId);
        if (!inFlight(e)) return false;
        e.partiallySucceed(externalRef, summary, now);
        return true;
    }

    /** 이 발주의 전송 실행 (없으면 빈 값). 매장 권한은 부르는 쪽이 확인한다 */
    @Transactional(readOnly = true)
    public Optional<ApprovalExecution> purchaseOrderSendOf(Long storeId, Long purchaseOrderId) {
        return executionRepository.findFirstByStoreIdAndPurchaseOrderIdAndOperationOrderByIdDesc(storeId, purchaseOrderId, ExecutionOperation.PURCHASE_ORDER_SEND)
                .map(this::view);
    }

    /** 다시 보낼 만한 실패(FAILED · retryable)를 같은 실행 · 같은 키로 PENDING 으로 되돌린다. 부르는 쪽 트랜잭션 안에서만. 실행 없음 404, 아니면 409 */
    @Transactional(propagation = Propagation.MANDATORY)
    public ApprovalExecution retryPurchaseOrderSend(Long storeId, Long purchaseOrderId) {
        Execution e = lockPurchaseOrderSend(storeId, purchaseOrderId);
        if (e.getStatus() != ExecutionStatus.FAILED || !e.retryable()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "다시 보낼 수 없는 상태예요: " + e.getStatus());
        }
        e.retry();
        return view(e);
    }

    /** 결과 확인(CHECKING)을 처음부터 다시 한다 (조회 횟수 0, 안내 = message). 부르는 쪽 트랜잭션 안에서만. 실행 없음 404, CHECKING 이 아니면 409 */
    @Transactional(propagation = Propagation.MANDATORY)
    public ApprovalExecution recheckPurchaseOrderSend(Long storeId, Long purchaseOrderId, String message) {
        Execution e = lockPurchaseOrderSend(storeId, purchaseOrderId);
        if (e.getStatus() != ExecutionStatus.CHECKING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "결과를 확인하는 중인 주문이 아니에요: " + e.getStatus());
        }
        e.resetChecks(message);
        return view(e);
    }

    /** 결과를 모르는(CHECKING) 전송을 사장님이 확인한 결과로 끝낸다 → MANUALLY_CLOSED. 부르는 쪽 트랜잭션 안에서만. 실행 없음 404, CHECKING 이 아니면 409 */
    @Transactional(propagation = Propagation.MANDATORY)
    public ApprovalExecution closePurchaseOrderSend(Long storeId, Long purchaseOrderId, String externalRef, String message, Instant now) {
        Execution e = lockPurchaseOrderSend(storeId, purchaseOrderId);
        if (e.getStatus() != ExecutionStatus.CHECKING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "결과를 확인하는 중인 주문이 아니에요: " + e.getStatus());
        }
        e.closeManually(externalRef, message, now);
        return view(e);
    }

    /**
     * 발주를 취소할 때 전송을 멈춘다. 부르는 쪽 트랜잭션 안에서만, <b>발주 행보다 먼저</b> 부른다 (잠금 순서 실행 → 발주: 보내기 작업과 같다, #411 리뷰 3).
     * - PENDING · FAILED → 다시 보내지 않는 FAILED (true)
     * - 보내는 중(RUNNING) · 결과 확인 중(CHECKING) → 409
     * - 이미 끝난 전송(SUCCEEDED · PARTIALLY_SUCCEEDED · MANUALLY_CLOSED) · 전송 실행이 없는 발주 → 바꾸지 않음 (false). 취소할 수 있는지는 발주 상태로 부르는 쪽이 정한다
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean stopPurchaseOrderSend(Long storeId, Long purchaseOrderId, String message, Instant now) {
        Optional<Execution> found = executionRepository.lockLatestPurchaseOrderSend(storeId, purchaseOrderId);
        if (found.isEmpty()) return false;
        Execution e = found.get();
        switch (e.getStatus()) {
            case PENDING, FAILED -> {
                e.fail(message, now, false);
                return true;
            }
            case RUNNING, CHECKING, WAITING_AUTH ->
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "주문을 보내는 중이거나 결과를 확인하는 중인 발주예요: " + e.getStatus());
            default -> {
                return false;
            }
        }
    }

    /** 잠그며 읽는다 (잠근 뒤의 상태를 보게, #411 리뷰 1). 실행 없음 404 */
    private Execution lockPurchaseOrderSend(Long storeId, Long purchaseOrderId) {
        return executionRepository.lockLatestPurchaseOrderSend(storeId, purchaseOrderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주문 보내기 요청을 찾을 수 없어요"));
    }

    private static boolean inFlight(Execution e) {
        return e.getStatus() == ExecutionStatus.RUNNING || e.getStatus() == ExecutionStatus.CHECKING;
    }

    private ApprovalExecution view(Execution e) {
        Long approvedBy = approvalRepository.findById(e.getApprovalId()).map(Approval::getDecidedByMemberId).orElse(null);
        return ApprovalExecution.from(e, approvedBy);
    }

    private Execution lock(Long executionId) {
        return executionRepository.findByIdForUpdate(executionId).orElseThrow();
    }
}
