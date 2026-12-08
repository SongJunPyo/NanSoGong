package com.nansogong.service;

import com.nansogong.dto.AgentJobReportRequest;
import com.nansogong.dto.CouponConditionRequest;
import com.nansogong.dto.CouponContextResponse;
import com.nansogong.dto.CouponValidateResponse;
import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentJobReportResponse;
import com.nansogong.dto.MenuImproveContextResponse;
import com.nansogong.dto.MenuSuggestContextResponse;
import com.nansogong.dto.MenuSuggestTrendRequest;
import com.nansogong.dto.MenuSuggestTrendResponse;
import com.nansogong.dto.PurchaseContextResponse;
import com.nansogong.dto.PurchaseLookupRequest;
import com.nansogong.dto.PurchaseLookupResponse;
import com.nansogong.dto.PurchasePlanRequest;
import com.nansogong.dto.PurchaseValidateResponse;
import com.nansogong.dto.RecipeContextResponse;
import com.nansogong.dto.RecipeDraftValidateRequest;
import com.nansogong.dto.RecipeDraftValidateResponse;
import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobStatus;
import com.nansogong.model.AgentJobType;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.dto.PurchaseCheckoutExecution;
import com.nansogong.dto.PurchaseCommandTokenResponse;
import com.nansogong.exception.PurchaseCommandFinishedException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * AI 작업 기록 (ai_job) — Python 내부 호출 쪽 (#34 ②, #35) · 화면의 진행 조회 (#82).
 * 내부 API 는 사용자 JWT 가 아니라 내부 토큰으로 들어오므로 checkOwner 대신 ai_job 행의 매장 · 요청자를 기준으로 삼는다.
 * 규칙: docs/rules/db.md "AI 작업 기록 (ai_job)".
 */
@Service
@RequiredArgsConstructor
public class AgentJobService {

    /** 보고가 오면 이만큼 기한을 연장한다 (작업 종류별) */
    static Duration timeoutOf(AgentJobType type) {
        return switch (type) {
            case RECIPE_DRAFT, NEW_MENU_SUGGEST, MENU_IMPROVE_SUGGEST -> Duration.ofMinutes(5);
            case COUPON_SUGGEST, OPERATIONS_ANALYSIS -> Duration.ofMinutes(10);
            case PURCHASE_SUGGEST, PURCHASE_EXECUTE -> Duration.ofMinutes(15);
        };
    }

    /** 인증 대기(WAITING_AUTH) 기한. 대기 중에는 보고가 오지 않는다 */
    static final Duration AUTH_WAIT = Duration.ofMinutes(30);

    /** Python 이 보고할 수 있는 상태. PENDING(접수) · CANCELED · SUPERSEDED 는 Spring 이 정한다 */
    private static final Set<AgentJobStatus> REPORTABLE = EnumSet.of(
            AgentJobStatus.RUNNING, AgentJobStatus.WAITING_AUTH, AgentJobStatus.SUCCEEDED, AgentJobStatus.FAILED);

    private static final Set<AgentJobType> RECIPE_JOBS = EnumSet.of(AgentJobType.RECIPE_DRAFT, AgentJobType.NEW_MENU_SUGGEST);

    private final AgentJobRepository agentJobRepository;
    private final RecipeDraftService recipeDraftService;   // 메뉴 도메인은 service 로만 부른다
    private final MenuSuggestService menuSuggestService;
    private final MenuImproveTargetService menuImproveTargetService;
    private final StoreService storeService;
    private final CouponSuggestService couponSuggestService;   // 쿠폰은 service 로만 부른다
    private final PurchasePlanService purchasePlanService;     // 발주는 service 로만 부른다 (#305)
    private final ApprovalService approvalService;               // 주문서 실행 기록 (#408)
    private final PurchaseCommandTokenService commandTokens;     // 명령 전용 토큰은 발주 쪽 service 로만 (#408)

    // ---- 쇼핑몰 주문서 AI 작업 (#408, contracts/purchase-execute) ----

    /**
     * AI 워커가 명령 토큰을 받는다: 진행 중인 주문서 작업(PURCHASE_EXECUTE)이고 그 작업의 명령이어야 한다 (아니면 404).
     * 실행기 결과를 이미 받은 명령 · 토큰 유효 시간이 지난 명령은 409 COMMAND_FINISHED. 실행기가 받은 것과 같은 토큰을 준다
     * (실행기는 명령과 함께 받은 토큰으로만 브라우저 도구를 연다. 원문은 Redis 암호문, PurchaseCommandTokenService).
     */
    @Transactional(readOnly = true)
    public PurchaseCommandTokenResponse commandTokenFor(Long jobId, UUID commandId) {
        AgentJob job = agentJobRepository.findById(jobId)
                .filter(j -> j.getJobType() == AgentJobType.PURCHASE_EXECUTE && j.isActive() && j.getExecutionId() != null
                        && commandId.toString().equals(String.valueOf(j.getRequestParams().get("commandId"))))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "이 작업의 명령이 아닙니다"));
        if (commandTokens.isFinished(commandId)) {
            throw new PurchaseCommandFinishedException();
        }
        PurchaseCheckoutExecution execution = approvalService.purchaseCheckout(job.getExecutionId())
                .filter(e -> e.storeId().equals(job.getStoreId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주문서 실행을 찾을 수 없습니다"));
        Map<String, Object> entry = PurchaseCheckoutCommands.findCommand(execution.runtimeContext(), commandId);
        if (entry == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "이 작업의 명령이 아닙니다");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> command = (Map<String, Object>) entry.get("command");
        Instant expiresAt = PurchaseCheckoutCommands.instant(entry.get("expiresAt"));
        String mallKey = execution.requestBody() == null ? null : (String) execution.requestBody().get("mallKey");
        try {
            String token = commandTokens.issue(commandId, execution.storeId(), mallKey, (String) entry.get("type"), execution.executionId(), expiresAt);
            return new PurchaseCommandTokenResponse(commandId, token, expiresAt.plus(PurchaseCommandTokenService.GRACE), command);
        } catch (IllegalArgumentException e) {
            throw new PurchaseCommandFinishedException();   // 토큰을 쓸 수 있는 시간(명령 만료 + 10분)이 지났다
        }
    }

    /** 실행기가 주문서 결과를 보고하면 그 명령의 주문서 작업을 끝낸다 (진행 중일 때만). 다음 주문서 작업이 유일 인덱스에 막히지 않게 */
    @Transactional
    public void closePurchaseExecute(Long storeId, UUID commandId, boolean succeeded, String errorCode, Instant now) {
        agentJobRepository.findActiveForUpdate(storeId, AgentJobType.PURCHASE_EXECUTE, "purchase-checkout:" + commandId)
                .ifPresent(job -> job.closeByServer(succeeded, errorCode, now));
    }

    /** 화면의 작업 진행 조회 (#82). 내 매장의 작업만. 다른 매장의 작업 번호는 없는 작업처럼 404 */
    @Transactional(readOnly = true)
    public AgentJobResponse get(Long memberId, Long storeId, Long jobId) {
        storeService.checkOwner(memberId, storeId);
        return agentJobRepository.findById(jobId)
                .filter(job -> job.getStoreId().equals(storeId))
                .map(job -> AgentJobResponse.from(job, Instant.now()))   // 기한이 지난 진행 중 작업은 TIMED_OUT 으로 보인다
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "AI 작업을 찾을 수 없어요"));
    }

    /** #35 ① 레시피 초안 맥락: 작업의 매장 · 요청자로 조회한다 */
    @Transactional(readOnly = true)
    public RecipeContextResponse recipeContext(Long jobId) {
        AgentJob job = requireRecipeJob(jobId);
        return recipeDraftService.context(job.getRequestedByMemberId(), job.getStoreId(), draftMenuIdOf(job));
    }

    /** #35 ② 레시피 초안 검증 */
    @Transactional(readOnly = true)
    public RecipeDraftValidateResponse validateRecipeDraft(Long jobId, RecipeDraftValidateRequest request) {
        AgentJob job = requireRecipeJob(jobId);
        return recipeDraftService.validate(job.getRequestedByMemberId(), job.getStoreId(), draftMenuIdOf(job), request);
    }

    /**
     * #34 ② 진행 · 결과 보고. 작업 행을 잠근 뒤 순번을 비교한다.
     * - 순번이 같으면 중복이라 반영하지 않고 그대로 돌려준다 (applied = false). 끝난 작업이어도 같다 (마지막 보고의 응답 유실 후 재시도)
     * - 끝난 작업(완료 · 실패 · 취소 · 대체)에 온 새 보고는 거절 (409)
     * - 순번이 작으면 순서가 뒤바뀐 보고라 거절 (409)
     * - 제안을 만드는 작업은 제안을 저장하기 전에 완료(SUCCEEDED)로 끝낼 수 없다 (409)
     * - 분석 작업(OPERATIONS_ANALYSIS)도 결과(ai_job.result)를 저장하기 전에 완료로 끝낼 수 없다 (409, #247)
     */
    @Transactional
    public AgentJobReportResponse report(Long jobId, AgentJobReportRequest request) {
        AgentJob job = agentJobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "AI 작업을 찾을 수 없습니다"));
        if (!REPORTABLE.contains(request.status())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "보고할 수 없는 상태입니다: " + request.status());
        }
        if (request.status() == AgentJobStatus.FAILED && (request.errorCode() == null || request.errorCode().isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "실패 보고에는 errorCode 가 필요합니다");
        }
        int seq = request.seq();
        if (seq == job.getLastReportSeq()) {
            return toResponse(job, false);   // 재시도로 같은 보고가 다시 옴 (끝난 작업의 마지막 보고 포함)
        }
        if (!job.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 끝난 작업입니다: " + job.getStatus());
        }
        if (seq < job.getLastReportSeq()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "순서가 뒤바뀐 보고입니다 (마지막 순번 " + job.getLastReportSeq() + ")");
        }
        if (request.status() == AgentJobStatus.SUCCEEDED && job.getJobType().suggestionType() != null && job.getSuggestionId() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "제안을 먼저 저장해 주세요 (제안 없이 완료할 수 없는 작업)");
        }
        if (request.status() == AgentJobStatus.SUCCEEDED && job.getJobType().savesResult() && !job.hasResult()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "분석 결과를 먼저 저장해 주세요 (결과 없이 완료할 수 없는 작업)");
        }
        Instant now = Instant.now();
        Duration extend = request.status() == AgentJobStatus.WAITING_AUTH ? AUTH_WAIT : timeoutOf(job.getJobType());
        job.applyReport(seq, request.step(), request.status(), request.errorCode(), request.langsmithTraceId(), now, now.plus(extend));
        return toResponse(job, true);
    }

    /** #133 신메뉴 추천 맥락: 신메뉴 추천 작업만 */
    @Transactional(readOnly = true)
    public MenuSuggestContextResponse menuSuggestContext(Long jobId) {
        AgentJob job = requireNewMenuJob(jobId);
        return menuSuggestService.context(job.getRequestedByMemberId(), job.getStoreId());
    }

    /** #133 신메뉴 후보 키워드 트렌드: 외부 호출이라 트랜잭션을 걸지 않는다 (작업 확인만 짧게 읽는다) */
    public MenuSuggestTrendResponse menuSuggestTrends(Long jobId, MenuSuggestTrendRequest request) {
        AgentJob job = requireNewMenuJob(jobId);
        return menuSuggestService.trends(job.getRequestedByMemberId(), job.getStoreId(), request);
    }

    /** #150 쿠폰 제안 맥락 (contracts/coupon-suggest/context.response.json): 쿠폰 제안 작업만 */
    @Transactional(readOnly = true)
    public CouponContextResponse couponContext(Long jobId) {
        AgentJob job = requireCouponJob(jobId);
        Regeneration regeneration = regenerationOf(job);
        return couponSuggestService.context(job.getRequestedByMemberId(), job.getStoreId(), job.getWorkflowKey(),
                regeneration == null ? null : regeneration.baseSuggestionId());
    }

    /** #150 쿠폰 조건 후보 검증 (contracts/coupon-suggest/validate.*.json). 저장하지 않는다 */
    @Transactional(readOnly = true)
    public CouponValidateResponse validateCouponCondition(Long jobId, CouponConditionRequest request) {
        AgentJob job = requireCouponJob(jobId);
        return couponSuggestService.validate(job.getRequestedByMemberId(), job.getStoreId(), request);
    }

    /** 쿠폰 제안 작업이고, 진행 중이고, 요청한 사장님이 있어야 한다 (사장님이 화면에서 시작한다, #151) */
    private AgentJob requireCouponJob(Long jobId) {
        AgentJob job = agentJobRepository.findById(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "AI 작업을 찾을 수 없습니다"));
        if (job.getJobType() != AgentJobType.COUPON_SUGGEST) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "쿠폰 제안 작업이 아닙니다: " + job.getJobType());
        }
        if (!job.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 끝난 작업입니다: " + job.getStatus());
        }
        if (job.getRequestedByMemberId() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "요청한 사용자가 없는 쿠폰 제안 작업입니다");
        }
        return job;
    }

    /** #305 발주 제안 맥락 (contracts/purchase-suggest/context.response.json). 거래처 · 품목은 작업 행(request_params)에서 */
    public PurchaseContextResponse purchaseContext(Long jobId) {
        AgentJob job = requirePurchaseJob(jobId);
        PurchaseTarget target = purchaseTargetOf(job);
        return purchasePlanService.context(job.getStoreId(), target.supplierId(), target.itemIds(), target.alternatives());
    }

    /** #305 발주 제안 상품 확인 (응답 = 실행기 결과 모양). 외부 조회가 있어 트랜잭션을 걸지 않는다 */
    public PurchaseLookupResponse purchaseLookup(Long jobId, PurchaseLookupRequest request) {
        AgentJob job = requirePurchaseJob(jobId);
        PurchaseTarget target = purchaseTargetOf(job);
        return purchasePlanService.lookup(job.getId(), job.getStoreId(), target.supplierId(), target.alternatives(), request);
    }

    /** #305 발주 계획 검증 (contracts/purchase-suggest/validate.*.json). 저장하지 않는다 */
    public PurchaseValidateResponse validatePurchasePlan(Long jobId, PurchasePlanRequest request) {
        AgentJob job = requirePurchaseJob(jobId);
        PurchaseTarget target = purchaseTargetOf(job);
        return purchasePlanService.validate(job.getId(), job.getStoreId(), target.supplierId(), target.itemIds(), target.alternatives(), request);
    }

    /**
     * #305 발주 제안 작업이 맡은 품목 번호 (작업 행 request_params.itemIds). 시작 요청이 진행 중인 작업을 돌려받았을 때
     * 그 작업에 없는 품목을 알리려고 발주 쪽이 부른다. 끝난 작업이어도 준다. 없거나 발주 제안 작업이 아니면 빈 목록
     */
    @Transactional(readOnly = true)
    public List<Long> purchaseItemIdsOf(Long jobId) {
        return agentJobRepository.findById(jobId)
                .filter(job -> job.getJobType() == AgentJobType.PURCHASE_SUGGEST)
                .map(job -> purchaseTargetOf(job).itemIds())
                .orElse(List.of());
    }

    /** 발주 제안 작업이고 진행 중이어야 한다 */
    private AgentJob requirePurchaseJob(Long jobId) {
        AgentJob job = agentJobRepository.findById(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "AI 작업을 찾을 수 없습니다"));
        if (job.getJobType() != AgentJobType.PURCHASE_SUGGEST) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "발주 제안 작업이 아닙니다: " + job.getJobType());
        }
        if (!job.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 끝난 작업입니다: " + job.getStatus());
        }
        return job;
    }

    /**
     * 발주 제안 작업의 거래처 · 품목 (Spring 이 시작할 때 request_params 에 넣는다, PurchaseSuggestService.start).
     * alternatives = 단골 가게 "대안 탐색" 작업 (#423, request_params.alternatives = true · baseSuggestionId = 기준 제안)
     */
    record PurchaseTarget(Long supplierId, List<Long> itemIds, boolean alternatives) {}

    static PurchaseTarget purchaseTargetOf(AgentJob job) {
        Map<String, Object> params = job.getRequestParams();
        if (params == null || !(params.get("supplierId") instanceof Number supplierId) || !(params.get("itemIds") instanceof List<?> ids)
                || ids.isEmpty() || !ids.stream().allMatch(Number.class::isInstance)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "발주 제안 작업 입력(거래처 · 품목)이 올바르지 않습니다");
        }
        return new PurchaseTarget(supplierId.longValue(), ids.stream().map(id -> ((Number) id).longValue()).toList(),
                Boolean.TRUE.equals(params.get("alternatives")));
    }

    private AgentJob requireNewMenuJob(Long jobId) {
        AgentJob job = requireRecipeJob(jobId);
        if (job.getJobType() != AgentJobType.NEW_MENU_SUGGEST) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "신메뉴 추천 작업이 아닙니다: " + job.getJobType());
        }
        return job;
    }

    /** 레시피 작업이고, 진행 중이고, 요청한 사장님이 있어야 한다 */
    private AgentJob requireRecipeJob(Long jobId) {
        AgentJob job = agentJobRepository.findById(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "AI 작업을 찾을 수 없습니다"));
        if (!RECIPE_JOBS.contains(job.getJobType())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "레시피 작업이 아닙니다: " + job.getJobType());
        }
        if (!job.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 끝난 작업입니다: " + job.getStatus());
        }
        if (job.getRequestedByMemberId() == null) {
            // 레시피 초안 · 신메뉴 추천은 사장님이 화면에서 시작하는 작업이라 요청자가 있어야 한다
            throw new ResponseStatusException(HttpStatus.CONFLICT, "요청한 사용자가 없는 레시피 작업입니다");
        }
        return job;
    }

    /** #185 메뉴 개선 추천 맥락 (contracts/menu-improve/context.response.json). 대상 메뉴는 작업 입력의 menuId */
    @Transactional(readOnly = true)
    public MenuImproveContextResponse menuImproveContext(Long jobId) {
        AgentJob job = agentJobRepository.findById(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "AI 작업을 찾을 수 없습니다"));
        if (job.getJobType() != AgentJobType.MENU_IMPROVE_SUGGEST) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "메뉴 개선 추천 작업이 아닙니다: " + job.getJobType());
        }
        if (!job.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 끝난 작업입니다: " + job.getStatus());
        }
        // 정기 자동 추천(#193)은 요청자가 없다. 매장은 작업 행으로 정한다
        return menuImproveTargetService.context(job.getStoreId(), menuIdOf(job));
    }

    /** 레시피 초안 작업의 대상 메뉴 (옵션이면 옵션 모드, #220). 신메뉴 추천 작업 · 메뉴 번호가 없는 예전 작업은 null */
    static Long draftMenuIdOf(AgentJob job) {
        Object value = job.getJobType() != AgentJobType.RECIPE_DRAFT || job.getRequestParams() == null
                ? null : job.getRequestParams().get("menuId");
        return value instanceof Number number ? number.longValue() : null;
    }

    /** 메뉴 개선 추천 작업의 대상 메뉴 (작업 입력 request_params.menuId, Spring 이 시작할 때 넣는다) */
    static Long menuIdOf(AgentJob job) {
        Object value = job.getRequestParams() == null ? null : job.getRequestParams().get("menuId");
        if (value instanceof Number number) {
            return number.longValue();
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT, "작업 입력에 메뉴 번호가 없습니다");
    }

    /**
     * 추천안 재생성 작업의 입력. Spring 이 시작할 때 request_params 에 넣는다.
     * 쿠폰(#195)은 요청 문구가 있고, 발주(#400)는 요청 문구 없이 기준 추천안만 있다 (request = null)
     */
    record Regeneration(Long baseSuggestionId, String request) {}

    /**
     * 재생성 작업이면 그 입력, 아니면 null. 쿠폰 · 발주 제안 작업에서만 읽는다 (다른 작업이 같은 이름의 키를 넣어도 재생성으로 보지 않게)
     */
    static Regeneration regenerationOf(AgentJob job) {
        Map<String, Object> params = job.getRequestParams();
        if (params == null || params.get("baseSuggestionId") == null) {
            return null;
        }
        if (job.getJobType() == AgentJobType.PURCHASE_SUGGEST) {
            if (!(params.get("baseSuggestionId") instanceof Number id)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "재생성 작업 입력이 올바르지 않습니다");
            }
            return new Regeneration(id.longValue(), null);
        }
        if (job.getJobType() != AgentJobType.COUPON_SUGGEST) {
            return null;
        }
        if (!(params.get("baseSuggestionId") instanceof Number id) || !(params.get("request") instanceof String request)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "재생성 작업 입력이 올바르지 않습니다");
        }
        return new Regeneration(id.longValue(), request);
    }

    private AgentJobReportResponse toResponse(AgentJob job, boolean applied) {
        return new AgentJobReportResponse(job.getId(), applied, job.getStatus(), job.getLastReportSeq());
    }
}
