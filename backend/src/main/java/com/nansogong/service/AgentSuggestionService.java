package com.nansogong.service;

import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.AgentSuggestionSaveRequest;
import com.nansogong.dto.AgentSuggestionSavedResponse;
import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.ApprovalDecision;
import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionChangeSource;
import com.nansogong.model.SuggestionStatus;
import com.nansogong.model.SuggestionType;
import com.nansogong.model.SuggestionUrgency;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.SuggestionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 운영 제안 (suggestion) — AI 작업 결과 저장 (#35 ③) · 화면의 제안 한 건 조회 (#82) · 사장님 제안 목록 · 재고 부족 알림 저장 · 만료 (#142).
 * 승인 · 보류 · 반려는 다음 이슈에서 이 서비스에 추가한다.
 */
@Service
@RequiredArgsConstructor
public class AgentSuggestionService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    /** AI 제안의 기본 표시 순서 (같은 긴급도 안). 우선순위 계산 규칙이 정해지면 바꾼다 */
    static final int DEFAULT_PRIORITY = 100;

    /** 사장님 제안 목록 한 페이지의 최대 개수 */
    static final int MAX_PAGE_SIZE = 100;

    /** 재고 부족 알림의 업무 키 앞부분. 품목마다 하나의 업무 (STOCK_ALERT:{itemId}) */
    static final String STOCK_ALERT_KEY_PREFIX = "STOCK_ALERT:";
    /** 사장님이 재고 알림에 내릴 수 있는 결정 (#404): 확인 · 반려 */
    static final EnumSet<SuggestionStatus> STOCK_ALERT_DECIDED = EnumSet.of(SuggestionStatus.ACKNOWLEDGED, SuggestionStatus.REJECTED);

    /** 주간 재고 정비 알림의 업무 키 앞부분. 주마다 하나의 업무 (STOCK_COUNT:{그 주 월요일}) */
    static final String STOCK_COUNT_KEY_PREFIX = "STOCK_COUNT:";

    private static final EnumSet<SuggestionStatus> UNDECIDED =
            EnumSet.of(SuggestionStatus.PENDING, SuggestionStatus.ON_HOLD, SuggestionStatus.NEEDS_FIX);

    /** 재생성을 요청할 수 있는 상태 (#195). 사장님 보류는 결정이 아니라서 직접 수정(#194)과 같이 넣는다 */
    private static final EnumSet<SuggestionStatus> REGENERABLE = UNDECIDED;

    private final AgentJobRepository agentJobRepository;
    private final SuggestionRepository suggestionRepository;
    private final StoreService storeService;
    private final RecipeDraftService recipeDraftService;   // 메뉴 도메인은 service 로만 (신메뉴 제안 저장 전 확인)
    private final MenuImproveCheckService menuImproveCheckService;   // 메뉴 개선 추천 제안 저장 전 확인 (#185)
    // 발주 제안 저장 전 확인 (#305). 발주는 service 로만. 순환(재고 → 메뉴 원가 → 레시피 → 이 클래스 → 발주 필요량 → 재고)을 피해 쓸 때 꺼낸다
    private final ObjectProvider<PurchasePlanService> purchasePlanService;

    /**
     * 다른 도메인이 저장 결과에 제안을 연결한다 (#83 레시피 저장). 트랜잭션은 부르는 쪽에 묶인다.
     * 없거나 다른 매장 제안 · 유형이 다름 · 업무 키가 다름(다른 대상의 제안)이면 400. 최신 버전인지는 보지 않는다
     * (화면이 보여 준 버전으로 저장한다, #78 결정). 결정 전 버전이면 확인 완료(ACKNOWLEDGED)로 바꾼다: 메뉴 제안은 승인 대기가 없어서
     * 쓰고 나면 홈 · 제안 목록 · 알림의 검토 대기에서 빠져야 한다. 업무 키를 먼저 잠그고 읽는다 (AI 저장의 대체 처리와 겹쳐도 덮어쓰지 않게)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void linkSaved(Long storeId, Long suggestionId, SuggestionType type, String workflowKey) {
        suggestionRepository.lockWorkflow(storeId, workflowKey);   // 다른 업무 키의 제안이면 아래에서 400 (잠근 키는 상관없는 키)
        Suggestion s = suggestionRepository.findById(suggestionId)
                .filter(found -> found.getStoreId().equals(storeId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "제안을 찾을 수 없어요"));
        if (s.getSuggestionType() != type) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "연결할 수 없는 종류의 제안이에요: " + s.getSuggestionType());
        }
        if (!s.getWorkflowKey().equals(workflowKey)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "다른 대상의 제안이에요");
        }
        s.acknowledgeIfUndecided();
    }

    /**
     * 같은 업무 키 · 유형의 제안 버전 전부 (최근 것부터, #133 신메뉴 추천 목록). 매장 권한은 부르는 쪽이 확인한다.
     * 신메뉴 추천은 버전마다 다른 후보라서 대체됨(SUPERSEDED) 버전도 넣는다.
     */
    @Transactional(readOnly = true)
    public List<AgentSuggestionResponse> findByWorkflow(Long storeId, String workflowKey, SuggestionType type) {
        return suggestionRepository.findByStoreIdAndWorkflowKeyAndSuggestionTypeOrderByIdDesc(storeId, workflowKey, type).stream()
                .map(AgentSuggestionResponse::from)
                .toList();
    }

    /**
     * 메뉴 추가 전에 제안 행을 잠그고 돌려준다 (#133). 같은 제안으로 동시에 추가해도 앞의 추가가 끝날 때까지 기다린다.
     * 없거나 다른 매장 · 다른 업무 키 · 다른 유형이면 404. 부르는 쪽 트랜잭션에 묶인다 (밖이면 IllegalTransactionStateException).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public AgentSuggestionResponse lockForMenuAdd(Long storeId, Long suggestionId, String workflowKey, SuggestionType type) {
        // 제안 행보다 업무 키를 먼저 잠근다 (AI 저장 saveFromJob 과 같은 "업무 키 → 제안 행" 순서).
        // 뒤의 레시피 저장은 메뉴 행 → 업무 키(linkSaved, 이미 잡은 잠금이라 바로 통과) 순서지만, 메뉴 행은 방금 만든 새 메뉴라 다른 쪽과 겹치지 않는다
        suggestionRepository.lockWorkflow(storeId, workflowKey);
        return suggestionRepository.findByIdForUpdate(suggestionId)
                .filter(s -> s.getStoreId().equals(storeId) && s.getWorkflowKey().equals(workflowKey) && s.getSuggestionType() == type)
                .map(AgentSuggestionResponse::from)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "추천을 찾을 수 없어요"));
    }

    /** 제안으로 추가한 메뉴를 기록한다 (#133, suggestion.added_menu_id). lockForMenuAdd 와 같은 트랜잭션에서 부른다. 이미 있으면 409 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void markMenuAdded(Long storeId, Long suggestionId, Long menuId) {
        Suggestion s = suggestionRepository.findById(suggestionId)
                .filter(found -> found.getStoreId().equals(storeId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "추천을 찾을 수 없어요"));
        if (s.getAddedMenuId() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 메뉴로 추가한 추천이에요");
        }
        s.markMenuAdded(menuId);
    }

    /** 화면의 제안 조회 (#82). 내 매장의 제안만. 다른 매장의 제안 번호는 없는 제안처럼 404 */
    @Transactional(readOnly = true)
    public AgentSuggestionResponse get(Long memberId, Long storeId, Long suggestionId) {
        storeService.checkOwner(memberId, storeId);
        return suggestionRepository.findById(suggestionId)
                .filter(s -> s.getStoreId().equals(storeId))
                .map(AgentSuggestionResponse::from)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "제안을 찾을 수 없어요"));
    }

    /**
     * 사장님 제안 목록 (#142, 홈 알림 · 제안 전체보기). 내 매장 제안만, 긴급도 → 표시 순서 → 최근 순.
     * - types 가 비면 모든 유형
     * - statuses 가 비면 대체된 옛 버전(SUPERSEDED)만 빼고 모두. 옛 버전은 한 건 조회로 본다
     * - 정렬은 고정이다 (화면의 sort 요청은 쓰지 않고 페이지 번호 · 크기만 쓴다)
     * - 한 번에 최대 MAX_PAGE_SIZE 개 (더 큰 size 는 이 값으로 줄인다, 비용 목록과 같음)
     */
    @Transactional(readOnly = true)
    public Page<AgentSuggestionResponse> list(Long memberId, Long storeId, Collection<SuggestionType> types,
                                              Collection<SuggestionStatus> statuses, Pageable pageable) {
        storeService.checkOwner(memberId, storeId);
        Collection<SuggestionType> typeFilter = types == null || types.isEmpty() ? EnumSet.allOf(SuggestionType.class) : types;
        Collection<SuggestionStatus> statusFilter = statuses == null || statuses.isEmpty()
                ? EnumSet.complementOf(EnumSet.of(SuggestionStatus.SUPERSEDED)) : statuses;
        return suggestionRepository.findForOwner(storeId, typeFilter, statusFilter, MenuImproveCheckService.WORKFLOW_KEY_PREFIX,
                        PageRequest.of(pageable.getPageNumber(), Math.min(pageable.getPageSize(), MAX_PAGE_SIZE)))
                .map(AgentSuggestionResponse::from);
    }

    /**
     * AI 작업 결과를 새 제안 버전으로 저장한다.
     * - 매장 · 업무 키는 ai_job 행 기준 (요청 본문의 값은 작업과 같은지만 본다)
     * - 이 작업이 이미 제안을 저장했으면 새 버전을 만들지 않고 그 제안을 돌려준다 (응답 유실 후 재시도 대비)
     * - 같은 업무의 결정 전 버전은 대체됨(SUPERSEDED)으로 바꾼다
     * - 버전은 매장 · 업무 키마다 센다. 셀 때 (store_id, workflow_key) 로 잠근다
     */
    @Transactional
    public AgentSuggestionSavedResponse saveFromJob(Long jobId, AgentSuggestionSaveRequest request) {
        AgentJob job = agentJobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "AI 작업을 찾을 수 없습니다"));

        if (job.getSuggestionId() != null) {
            Suggestion saved = suggestionRepository.findById(job.getSuggestionId()).orElseThrow();
            return new AgentSuggestionSavedResponse(saved.getId(), saved.getVersion());
        }
        if (!job.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 끝난 작업입니다: " + job.getStatus());
        }
        SuggestionType expected = job.getJobType().suggestionType();
        if (expected == null || expected != request.suggestionType()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "작업 종류(" + job.getJobType() + ")에 맞지 않는 제안 유형입니다: " + request.suggestionType());
        }
        if (!job.getWorkflowKey().equals(request.workflowKey())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "작업의 업무 키와 다릅니다");
        }
        SuggestionStatus status = request.status() == null ? SuggestionStatus.PENDING : request.status();
        checkSaveStatus(job.getJobType(), status, request);
        if (job.getJobType() == AgentJobType.NEW_MENU_SUGGEST) {
            // 새 재료 개수 · 매장 품목 사용 · 기존 메뉴 이름 중복 (#133) · 고른 재료 사용 (#480). Python 이 먼저 고치고, 여기는 마지막 안전장치
            recipeDraftService.checkNewMenuSuggestion(job.getRequestedByMemberId(), job.getStoreId(), job.getRequestParams(), request.payload());
        }
        if (job.getJobType() == AgentJobType.MENU_IMPROVE_SUGGEST) {
            // 작업의 메뉴와 같은지 · 개선 방향 · 새 이름 중복 (#185). Python 이 먼저 고치고, 여기는 마지막 안전장치
            menuImproveCheckService.checkSuggestion(job.getStoreId(), AgentJobService.menuIdOf(job), request.payload());
        }
        Long storeId = job.getStoreId();
        String workflowKey = job.getWorkflowKey();
        suggestionRepository.lockWorkflow(storeId, workflowKey);   // 다른 작업이 같은 업무 키로 동시에 저장하면 버전이 겹친다

        Map<String, Object> payload = request.payload();
        Map<String, Object> evidence = request.evidence();
        if (job.getJobType() == AgentJobType.PURCHASE_SUGGEST) {
            // 발주 계획을 다시 검증하고 금액이 서버 계산과 같은지 (#305). 검증 실패 계획은 승인할 수 있는 제안이 되면 안 된다.
            // 저장은 발주 쪽이 돌려준 payload 로 한다: 후보를 서버 계산 총액 순으로 놓고 후보 번호를 붙인 것 (#463)
            AgentJobService.PurchaseTarget target = AgentJobService.purchaseTargetOf(job);
            // 단골 가게 "대안 탐색"(#423)은 기준 제안의 단골 가게 줄과 합친다. 기준은 그 업무의 최신 · 결정 전 버전이어야 한다.
            // 업무 키를 잠근 뒤에 읽는다 (승인 · 수정과 같은 "잠금 → 읽기"): 그사이 승인 · 수정된 기준으로 새 버전을 만들지 않는다
            Map<String, Object> basePayload = target.alternatives() ? alternativesBase(job).getPayload() : null;
            payload = purchasePlanService.getObject().checkSuggestion(job.getId(), storeId, target.supplierId(), target.itemIds(),
                    payload, basePayload);
            // 자동 대안 제안이면 지정 상품을 쓰지 못한 근거(Spring 조회 기록)를 더한다 (#615 화면 안내).
            // 이 키는 Spring 조회 기록만 쓴다: Python 이 보낸 값은 덮어쓰고, 자동 대안 제안이 아니면 지운다
            Map<String, Object> designatedCheck = purchasePlanService.getObject().designatedCheck(job.getId(), payload);
            if (designatedCheck != null || (evidence != null && evidence.containsKey("designatedCheck"))) {
                Map<String, Object> merged = new LinkedHashMap<>(evidence == null ? Map.of() : evidence);
                if (designatedCheck != null) {
                    merged.put("designatedCheck", designatedCheck);
                } else {
                    merged.remove("designatedCheck");
                }
                evidence = merged;
            }
        }
        Optional<Suggestion> latest = suggestionRepository.findFirstByStoreIdAndWorkflowKeyOrderByVersionDesc(storeId, workflowKey);
        // 재생성 작업(#195)이면 부모는 기준 제안, 아니면 최신 버전. 재생성 정보는 Python 요청이 아니라 작업 행(request_params)에서 읽는다
        AgentJobService.Regeneration regeneration = AgentJobService.regenerationOf(job);
        Long parentId = latest.map(Suggestion::getId).orElse(null);
        if (regeneration != null) {
            parentId = suggestionRepository.findById(regeneration.baseSuggestionId())
                    .filter(base -> base.getStoreId().equals(storeId) && base.getWorkflowKey().equals(workflowKey)
                            && base.getSuggestionType() == expected)
                    .map(Suggestion::getId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "재생성 기준 제안이 이 작업의 업무와 다릅니다"));
        }
        suggestionRepository.findByStoreIdAndWorkflowKeyAndStatusIn(storeId, workflowKey,
                        EnumSet.of(SuggestionStatus.PENDING, SuggestionStatus.ON_HOLD, SuggestionStatus.NEEDS_FIX))
                .forEach(Suggestion::supersedeIfUndecided);

        Suggestion suggestion = suggestionRepository.save(Suggestion.createByAi(
                storeId, workflowKey,
                latest.map(s -> s.getVersion() + 1).orElse(1),
                parentId,
                expected, DEFAULT_PRIORITY, request.title(), request.summary(),
                payload, evidence, request.generationContext(),
                LocalDate.now(KST), request.langsmithTraceId()));
        if (regeneration != null) {
            suggestion.markRegenerated(regeneration.request());
        }
        if (status == SuggestionStatus.NEEDS_FIX) {
            suggestion.markNeedsFix();
        }
        job.linkSuggestion(suggestion.getId());
        return new AgentSuggestionSavedResponse(suggestion.getId(), suggestion.getVersion());
    }

    /** 대안 탐색 작업의 기준 제안: 같은 매장 · 업무 키의 최신 버전이고 결정 전(검토 대기 · 보류)이어야 한다. 아니면 409 (그사이 바뀌었거나 결정됨). 업무 키를 잠근 뒤에 부른다 */
    private Suggestion alternativesBase(AgentJob job) {
        AgentJobService.Regeneration regeneration = AgentJobService.regenerationOf(job);
        Suggestion base = regeneration == null ? null : suggestionRepository.findById(regeneration.baseSuggestionId())
                .filter(s -> s.getStoreId().equals(job.getStoreId()) && s.getWorkflowKey().equals(job.getWorkflowKey())
                        && s.getSuggestionType() == SuggestionType.PURCHASE)
                .orElse(null);
        if (base == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "대안 탐색 기준 제안이 이 작업의 업무와 다릅니다");
        }
        Optional<Suggestion> latest = suggestionRepository.findFirstByStoreIdAndWorkflowKeyOrderByVersionDesc(job.getStoreId(), job.getWorkflowKey());
        if (latest.isEmpty() || !latest.get().getId().equals(base.getId())
                || (base.getStatus() != SuggestionStatus.PENDING && base.getStatus() != SuggestionStatus.ON_HOLD)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "그사이 발주 제안이 바뀌었거나 결정됐어요");
        }
        return base;
    }

    /**
     * 저장 상태 확인 (#151). PENDING(기본) · NEEDS_FIX 만 받는다.
     * NEEDS_FIX 는 쿠폰 제안 보류만: evidence.stage 가 PRECHECK(조건 없음 → payload 비어 있음) 또는 VALIDATION 이어야 한다
     */
    private static void checkSaveStatus(AgentJobType jobType, SuggestionStatus status, AgentSuggestionSaveRequest request) {
        if (status != SuggestionStatus.PENDING && status != SuggestionStatus.NEEDS_FIX) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "저장 상태는 PENDING · NEEDS_FIX 만 보낼 수 있습니다: " + status);
        }
        if (status != SuggestionStatus.NEEDS_FIX) {
            return;
        }
        if (jobType != AgentJobType.COUPON_SUGGEST) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "보완 필요(NEEDS_FIX) 저장은 쿠폰 제안만 할 수 있습니다: " + jobType);
        }
        Object stage = request.evidence().get("stage");
        if (!"PRECHECK".equals(stage) && !"VALIDATION".equals(stage)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "보완 필요 제안은 evidence.stage 가 PRECHECK · VALIDATION 이어야 합니다");
        }
        if ("PRECHECK".equals(stage) && !request.payload().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "사전 점검 보류는 조건이 없어 payload 가 비어 있어야 합니다");
        }
    }

    /**
     * 사장님이 직접 고친 내용을 새 버전으로 저장한다 (#194 쿠폰 추천안 수정). 부르는 쪽이 매장 권한 · 내용 검증을 마쳤다.
     * 업무 키를 잠근 뒤 다시 확인한다 (동시에 고치거나 · AI 재추천이 저장되거나 · 승인되는 경우):
     * - 고친 버전이 그 업무의 최신 버전이어야 한다 (아니면 409)
     * - 상태가 검토 대기 · 보완 필요 · 사장님 보류여야 한다 (승인 · 반려 · 대체 · 만료는 409). 보류는 결정이 아니다 (#192)
     * - 같은 업무 키로 AI 작업(재추천)이 도는 중이면 409 (뒤에 저장되는 AI 결과가 고친 버전을 대체하므로, #194 리뷰)
     * - 같은 업무 키에 승인된 버전이 있으면 409 (승인 쿠폰과 키가 겹친다, #151 리뷰)
     * 통과하면 이전 결정 전 버전을 대체됨으로 바꾸고 새 버전(OWNER_EDITED · PENDING, 부모 = 고친 버전)을 저장한다
     */
    @Transactional
    public AgentSuggestionResponse saveOwnerEdit(Long storeId, Long baseSuggestionId, SuggestionType type, String title, String summary,
                                                 Map<String, Object> payload, Map<String, Object> evidence, String changeReason) {
        // 업무 키를 먼저 잠그고 나서 제안을 읽는다 (AI 저장 saveFromJob 과 같은 잠금 순서 → 교착 없음, 잠근 뒤의 상태를 본다)
        String workflowKey = suggestionRepository.findWorkflowKey(baseSuggestionId, storeId, type)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "제안을 찾을 수 없어요"));
        suggestionRepository.lockWorkflow(storeId, workflowKey);
        Suggestion latest = suggestionRepository.findFirstByStoreIdAndWorkflowKeyOrderByVersionDesc(storeId, workflowKey).orElseThrow();
        Suggestion current = suggestionRepository.findById(baseSuggestionId).orElseThrow();
        if (!latest.getId().equals(current.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "더 새로운 버전이 있어요. 최신 추천안을 고쳐 주세요");
        }
        if (current.getStatus() != SuggestionStatus.PENDING && current.getStatus() != SuggestionStatus.NEEDS_FIX
                && current.getStatus() != SuggestionStatus.ON_HOLD) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "검토 대기 · 보완 필요 · 보류인 추천안만 고칠 수 있어요: " + current.getStatus());
        }
        for (AgentJobType jobType : AgentJobType.values()) {
            if (jobType.suggestionType() == type && agentJobRepository.existsActive(storeId, jobType, workflowKey)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "AI 가 다시 추천하는 중이에요. 끝난 뒤 고쳐 주세요");
            }
        }
        if (!suggestionRepository.findByStoreIdAndWorkflowKeyAndStatusIn(storeId, workflowKey, EnumSet.of(SuggestionStatus.APPROVED)).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 승인한 추천안이 있어요. 새로 추천받아 주세요");
        }
        suggestionRepository.findByStoreIdAndWorkflowKeyAndStatusIn(storeId, workflowKey,
                        EnumSet.of(SuggestionStatus.PENDING, SuggestionStatus.ON_HOLD, SuggestionStatus.NEEDS_FIX))
                .forEach(Suggestion::supersedeIfUndecided);
        Suggestion saved = suggestionRepository.save(Suggestion.createByOwner(storeId, workflowKey, latest.getVersion() + 1, current.getId(),
                type, current.getPriority(), title, summary, payload, evidence, LocalDate.now(KST), changeReason));
        return AgentSuggestionResponse.from(saved);
    }

    /**
     * AI 없이 서버가 계산한 내용을 제안 버전으로 저장한다 (단골 가게 발주 제안, #423). 부르는 쪽이 매장 권한 · 내용 검증을 마쳤다.
     * 업무 키를 잠근 뒤 다시 확인한다 (AI 저장 · 사장님 수정과 같은 잠금):
     * - baseSuggestionId 가 없으면(처음 만들기): 그 업무에 결정 전 버전이 이미 있으면 새로 만들지 않고 그 버전을 돌려준다 (두 번 눌러도 하나).
     *   같은 업무 키에 승인된 버전이 있으면 409
     * - 있으면(재생성): 기준이 그 업무의 최신 버전 · 검토 대기 · 보완 필요 · 보류여야 하고 승인 버전이 없어야 한다 (아니면 409).
     *   새 버전은 REGENERATE_REQUESTED · 부모 = 기준
     * 통과하면 결정 전 버전을 대체됨으로 바꾸고 새 버전(PENDING)을 저장한다
     */
    @Transactional
    public AgentSuggestionResponse saveBySystem(Long storeId, String workflowKey, SuggestionType type, String title, String summary,
                                                Map<String, Object> payload, Map<String, Object> evidence, Long baseSuggestionId) {
        suggestionRepository.lockWorkflow(storeId, workflowKey);
        Optional<Suggestion> latest = suggestionRepository.findFirstByStoreIdAndWorkflowKeyOrderByVersionDesc(storeId, workflowKey);
        if (!suggestionRepository.findByStoreIdAndWorkflowKeyAndStatusIn(storeId, workflowKey, EnumSet.of(SuggestionStatus.APPROVED)).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 승인한 추천안이 있어요. 새로 발주 신청해 주세요");
        }
        if (baseSuggestionId == null) {
            Optional<Suggestion> open = latest.filter(s -> s.getSuggestionType() == type && UNDECIDED.contains(s.getStatus()));
            if (open.isPresent()) {
                return AgentSuggestionResponse.from(open.get());
            }
        } else if (latest.isEmpty() || !latest.get().getId().equals(baseSuggestionId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "더 새로운 버전이 있어요. 최신 추천안으로 다시 요청해 주세요");
        } else if (!REGENERABLE.contains(latest.get().getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "검토 대기 · 보완 필요 · 보류인 추천안만 다시 계산할 수 있어요: " + latest.get().getStatus());
        }
        suggestionRepository.findByStoreIdAndWorkflowKeyAndStatusIn(storeId, workflowKey, UNDECIDED)
                .forEach(Suggestion::supersedeIfUndecided);
        Suggestion saved = suggestionRepository.save(Suggestion.createBySystem(storeId, workflowKey,
                latest.map(s -> s.getVersion() + 1).orElse(1), latest.map(Suggestion::getId).orElse(null),
                type, DEFAULT_PRIORITY, title, summary, payload, evidence, LocalDate.now(KST), baseSuggestionId != null));
        return AgentSuggestionResponse.from(saved);
    }

    /**
     * 재생성(#195)할 수 있는 제안인지 본다. 매장 권한은 부르는 쪽이 확인한다. 통과하면 그 제안의 업무 키를 돌려준다.
     * - 없거나 다른 매장 · 다른 유형이면 404
     * - 그 업무의 최신 버전이 아니면 409 (옛 버전으로 다시 만들지 않는다)
     * - 검토 대기 · 보완 필요 · 보류만 (승인 · 반려 · 대체 · 만료는 409)
     * 잠그지 않는다: 작업이 도는 사이 결정되거나 고쳐지면 저장(saveFromJob)이 결정 전 버전을 대체한다
     */
    @Transactional(readOnly = true)
    public String checkRegenerable(Long storeId, Long suggestionId, SuggestionType type) {
        Suggestion s = suggestionRepository.findById(suggestionId)
                .filter(found -> found.getStoreId().equals(storeId) && found.getSuggestionType() == type)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "제안을 찾을 수 없어요"));
        Suggestion latest = suggestionRepository.findFirstByStoreIdAndWorkflowKeyOrderByVersionDesc(storeId, s.getWorkflowKey()).orElseThrow();
        if (!latest.getId().equals(s.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "더 새로운 버전이 있어요. 최신 추천안으로 다시 요청해 주세요");
        }
        if (!REGENERABLE.contains(s.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "검토 대기 · 보완 필요 · 보류인 추천안만 다시 추천받을 수 있어요: " + s.getStatus());
        }
        return s.getWorkflowKey();
    }

    /** 같은 매장 · 업무 키 · 유형의 제안 한 버전 (재생성 맥락의 기준 제안, #195). 없거나 다르면 빈 값. 매장 권한은 부르는 쪽이 확인한다 */
    @Transactional(readOnly = true)
    public Optional<AgentSuggestionResponse> findInWorkflow(Long storeId, Long suggestionId, String workflowKey, SuggestionType type) {
        return suggestionRepository.findById(suggestionId)
                .filter(s -> s.getStoreId().equals(storeId) && s.getWorkflowKey().equals(workflowKey) && s.getSuggestionType() == type)
                .map(AgentSuggestionResponse::from);
    }

    /**
     * 이 유형에서 AI 작업이 새로 만든(AI_GENERATED, 상태와 상관없이) 가장 최근 제안. 없으면 빈 값 (쿠폰 새 추천 업무 키).
     * 다시 추천(REGENERATE_REQUESTED) · 직접 수정(OWNER_EDITED) 버전은 보지 않는다. 매장 권한은 부르는 쪽이 확인한다
     */
    @Transactional(readOnly = true)
    public Optional<AgentSuggestionResponse> latestAiGenerated(Long storeId, SuggestionType type) {
        return suggestionRepository.findFirstByStoreIdAndSuggestionTypeAndChangeSourceOrderByIdDesc(storeId, type,
                        SuggestionChangeSource.AI_GENERATED)
                .map(AgentSuggestionResponse::from);
    }

    /**
     * 업무 키가 workflowKeyPrefix 로 시작하는 제안 가운데 가장 최근에 결정된(승인 · 반려) 번호. 없으면 빈 값.
     * 발주 제안은 품목마다 업무 키를 따로 세운다 (purchase:store:{매장}:item:{품목}:, #305 · #463). 매장 권한은 부르는 쪽이 확인한다
     */
    @Transactional(readOnly = true)
    public Optional<Long> latestDecidedId(Long storeId, SuggestionType type, String workflowKeyPrefix) {
        return suggestionRepository.findFirstByStoreIdAndSuggestionTypeAndStatusInAndWorkflowKeyStartingWithOrderByIdDesc(storeId, type,
                        EnumSet.of(SuggestionStatus.APPROVED, SuggestionStatus.REJECTED), workflowKeyPrefix)
                .map(Suggestion::getId);
    }

    /**
     * 재고 부족 알림 저장 (#142). AI 작업 없이 서버 규칙(InventoryStockAlertJob: 10분마다 · 서버 시작 때)이 부른다. 트랜잭션은 부르는 쪽에 묶인다.
     * - 업무 키 STOCK_ALERT:{itemId}. 버전 · 잠금 · 결정 전 이전 버전 대체(SUPERSEDED)는 saveFromJob 과 같다
     * - 결정 전 최신 알림과 긴급도가 같고 소진 예상일(payload.expectedDepletionDate)이 당겨지지 않았으면 새 버전을 만들지 않고 그 알림을 둔다
     *   (매일 · 10분마다 같은 알림이 쌓이지 않게). 추정 재고 숫자만 바뀐 것 · 소진일이 미뤄진 것은 새 버전 사유가 아니다.
     *   소진 예상일이 앞당겨졌거나 처음 생기면 새 버전이다 (#118). 최신 재고는 재고 현황이 보여 준다
     * - 최신이 확인(ACKNOWLEDGED) · 반려(REJECTED)면 같은 부족 구간이라 다시 알리지 않는다. 긴급도가 오를 때(WARNING → URGENT)만 새 버전이다 (#404).
     *   부족이 풀리면 expireStockAlert 가 만료 버전을 하나 덧붙여 구간을 닫는다
     * - 최신이 만료(EXPIRED) · 승인된 버전이면 새 부족으로 보고 새 버전을 만든다
     *
     * @return 지금 유효한 알림 번호 (새로 만들었거나 그대로 둔 것)
     */
    @Transactional
    public Long saveStockAlert(Long storeId, Long itemId, SuggestionUrgency urgency, String title, String summary,
                               Map<String, Object> payload, Map<String, Object> evidence) {
        String workflowKey = STOCK_ALERT_KEY_PREFIX + itemId;
        suggestionRepository.lockWorkflow(storeId, workflowKey);
        Optional<Suggestion> latest = suggestionRepository.findFirstByStoreIdAndWorkflowKeyOrderByVersionDesc(storeId, workflowKey);
        if (latest.isPresent() && UNDECIDED.contains(latest.get().getStatus()) && latest.get().getUrgency() == urgency
                && !depletionMovedEarlier(latest.get().getPayload(), payload)) {
            return latest.get().getId();
        }
        // SuggestionUrgency 는 급한 순서(URGENT, WARNING, NORMAL)라 순번이 작을수록 급하다
        if (latest.isPresent() && STOCK_ALERT_DECIDED.contains(latest.get().getStatus())
                && urgency.ordinal() >= latest.get().getUrgency().ordinal()) {
            return latest.get().getId();
        }
        suggestionRepository.findByStoreIdAndWorkflowKeyAndStatusIn(storeId, workflowKey, UNDECIDED)
                .forEach(Suggestion::supersedeIfUndecided);
        return suggestionRepository.save(Suggestion.createByRule(
                storeId, workflowKey,
                latest.map(s -> s.getVersion() + 1).orElse(1),
                latest.map(Suggestion::getId).orElse(null),
                SuggestionType.STOCK_ALERT, urgency, DEFAULT_PRIORITY, title, summary, payload, evidence,
                LocalDate.now(KST))).getId();
    }

    /** 재고 부족 알림의 소진 예상일(YYYY-MM-DD 글자)이 이전 버전보다 앞당겨졌거나 새로 생겼나 */
    private static boolean depletionMovedEarlier(Map<String, Object> before, Map<String, Object> after) {
        Object next = after == null ? null : after.get("expectedDepletionDate");
        if (next == null) {
            return false;
        }
        Object previous = before == null ? null : before.get("expectedDepletionDate");
        return previous == null || next.toString().compareTo(previous.toString()) < 0;
    }

    /**
     * 주간 재고 정비 알림 저장 (UF-11 1단계). 서버 규칙(InventoryCountReminderJob: 매주 월요일 09:00 · 서버 시작 때)이 부른다.
     * 재고 부족 알림과 같은 STOCK_ALERT 유형이고 긴급도는 NORMAL 이다. 트랜잭션은 부르는 쪽에 묶인다.
     * - 업무 키 STOCK_COUNT:{그 주 월요일}. 그 주 알림이 이미 있으면(상태와 관계없이) 만들지 않는다: 한 주에 한 번 고정
     * - 새로 만들면 지난주들의 결정 전 정비 알림을 만료(EXPIRED)로 닫는다. 지난주 업무 키도 하나씩 잠근 뒤 읽어서 닫는다
     *
     * @return 새로 만들었으면 true, 그 주 알림이 이미 있으면 false
     */
    @Transactional
    public boolean saveCountReminder(Long storeId, LocalDate weekStart, String title, String summary,
                                     Map<String, Object> payload, Map<String, Object> evidence) {
        String workflowKey = STOCK_COUNT_KEY_PREFIX + weekStart;
        suggestionRepository.lockWorkflow(storeId, workflowKey);
        if (suggestionRepository.findFirstByStoreIdAndWorkflowKeyOrderByVersionDesc(storeId, workflowKey).isPresent()) {
            return false;
        }
        // 지난주 알림도 업무 키마다 먼저 잠그고 읽어서 닫는다 (expireStockAlert · 승인과 같은 순서: 사장님 결정과 겹쳐도 덮어쓰지 않게).
        // 키만 먼저 읽어서 잠그기 전의 옛 상태가 영속성 컨텍스트에 남지 않게 한다. 잠금 순서는 이번 주 → 지난주들(이름 순)
        for (String oldKey : suggestionRepository.findWorkflowKeysByPrefix(storeId, SuggestionType.STOCK_ALERT, UNDECIDED, STOCK_COUNT_KEY_PREFIX)) {
            suggestionRepository.lockWorkflow(storeId, oldKey);
            suggestionRepository.findByStoreIdAndWorkflowKeyAndStatusIn(storeId, oldKey, UNDECIDED)
                    .forEach(Suggestion::expireIfUndecided);
        }
        suggestionRepository.save(Suggestion.createByRule(storeId, workflowKey, 1, null, SuggestionType.STOCK_ALERT,
                SuggestionUrgency.NORMAL, DEFAULT_PRIORITY, title, summary, payload, evidence, weekStart));
        return true;
    }

    /**
     * 결정 전이거나 확인 · 반려한 재고 부족 알림이 걸린 품목 번호들 (#142 · #404). 재고 알림 작업이 부족이 풀린 품목을 찾을 때 쓴다.
     * 업무 키가 STOCK_ALERT:{itemId} 가 아닌 알림(데모 데이터에 손으로 넣은 것 등)은 뺀다.
     * shortcut: 지난 구간의 확인 · 반려 버전도 걸려서 그 품목은 회차마다 expireStockAlert 가 한 번씩 잠그고 본다. 알림이 많아지면 최신 버전만 고르는 조회로 바꾼다
     */
    @Transactional(readOnly = true)
    public Set<Long> openStockAlertItemIds(Long storeId) {
        EnumSet<SuggestionStatus> open = EnumSet.copyOf(UNDECIDED);
        open.addAll(STOCK_ALERT_DECIDED);
        return suggestionRepository.findByStoreIdAndSuggestionTypeAndStatusIn(storeId, SuggestionType.STOCK_ALERT, open).stream()
                .map(Suggestion::getWorkflowKey)
                .filter(key -> key.matches(STOCK_ALERT_KEY_PREFIX + "\\d{1,18}"))
                .map(key -> Long.valueOf(key.substring(STOCK_ALERT_KEY_PREFIX.length())))
                .collect(Collectors.toSet());
    }

    /**
     * 부족이 풀린 품목의 결정 전 알림을 만료(EXPIRED)로 닫는다 (#142). 결정된 알림은 그대로 둔다. 트랜잭션은 부르는 쪽에 묶인다.
     * 최신이 확인 · 반려한 알림이면 그 뒤에 만료 버전을 하나 덧붙여 부족 구간을 닫는다 (#404: 다시 부족해지면 새 알림)
     *
     * @return 닫은 알림 수 (없으면 0)
     */
    @Transactional
    public int expireStockAlert(Long storeId, Long itemId) {
        String workflowKey = STOCK_ALERT_KEY_PREFIX + itemId;
        suggestionRepository.lockWorkflow(storeId, workflowKey);
        Optional<Suggestion> latest = suggestionRepository.findFirstByStoreIdAndWorkflowKeyOrderByVersionDesc(storeId, workflowKey);
        if (latest.isPresent() && STOCK_ALERT_DECIDED.contains(latest.get().getStatus())) {
            Suggestion decided = latest.get();
            Suggestion closed = Suggestion.createByRule(storeId, workflowKey, decided.getVersion() + 1, decided.getId(),
                    SuggestionType.STOCK_ALERT, decided.getUrgency(), DEFAULT_PRIORITY, decided.getTitle(), decided.getSummary(),
                    decided.getPayload(), decided.getEvidence(), LocalDate.now(KST));
            closed.expireIfUndecided();
            suggestionRepository.save(closed);
            return 1;
        }
        List<Suggestion> open = suggestionRepository.findByStoreIdAndWorkflowKeyAndStatusIn(storeId, workflowKey, UNDECIDED);
        open.forEach(Suggestion::expireIfUndecided);
        return open.size();
    }

    /**
     * 재고 알림(부족 · 주간 정비) 확인 · 반려 (#404). 승인 기록(approval)은 남기지 않는다: approval.decision 에 확인이 없다.
     * 업무 키를 먼저 잠그고 읽는다 (saveStockAlert · expireStockAlert 와 같은 순서). 매장 권한은 부르는 쪽이 확인한다.
     * - 같은 결정을 다시 보내면 지금 상태를 그대로 돌려준다
     * - 없거나 다른 매장 · 다른 유형 404, 최신 버전이 아니거나 검토 대기 · 보류가 아니면 409, 확인 · 반려가 아니면 400
     */
    @Transactional
    public AgentSuggestionResponse decideStockAlert(Long storeId, Long suggestionId, SuggestionStatus decision) {
        if (!STOCK_ALERT_DECIDED.contains(decision)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "알림은 확인(ACKNOWLEDGED) · 반려(REJECTED)만 할 수 있어요");
        }
        String workflowKey = suggestionRepository.findWorkflowKey(suggestionId, storeId, SuggestionType.STOCK_ALERT)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "알림을 찾을 수 없어요"));
        suggestionRepository.lockWorkflow(storeId, workflowKey);
        Suggestion current = suggestionRepository.findById(suggestionId).orElseThrow();
        if (current.getStatus() == decision) {
            return AgentSuggestionResponse.from(current);
        }
        Suggestion latest = suggestionRepository.findFirstByStoreIdAndWorkflowKeyOrderByVersionDesc(storeId, workflowKey).orElseThrow();
        if (!latest.getId().equals(current.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "더 새로운 알림이 있어요. 최신 알림으로 처리해 주세요");
        }
        if (current.getStatus() != SuggestionStatus.PENDING && current.getStatus() != SuggestionStatus.ON_HOLD) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "처리 전 알림만 확인 · 반려할 수 있어요: " + current.getStatus());
        }
        if (decision == SuggestionStatus.ACKNOWLEDGED) {
            current.acknowledge();
        } else {
            current.decide(ApprovalDecision.REJECTED);
        }
        return AgentSuggestionResponse.from(current);
    }
}
