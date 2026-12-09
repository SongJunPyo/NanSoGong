package com.nansogong.service;

import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.PurchaseContextResponse;
import com.nansogong.dto.PurchaseEditRequest;
import com.nansogong.dto.PurchaseNeedResponse;
import com.nansogong.dto.PurchasePlanRequest;
import com.nansogong.dto.PurchaseSuggestStartRequest;
import com.nansogong.dto.PurchaseSuggestStartResponse;
import com.nansogong.dto.PurchaseSuggestionPayload;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.InventoryPurchaseConfig;
import com.nansogong.model.PurchaseDesignatedOutcome;
import com.nansogong.model.PurchaseEditReason;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseSuggestSkipReason;
import com.nansogong.model.SuggestionStatus;
import com.nansogong.model.SuggestionType;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 발주 신청 = AI 발주 제안 시작 (#305 · #463, 구현-3-8 · UF-12) · 추천안 직접 수정 · 재생성 (#400, 구현-3-10).
 * 품목 하나 = 작업 하나 = 제안 하나 (#452 결정 1). 제안은 후보 목록을 갖고, 사장님은 후보 하나를 골라 승인한다.
 * 작업 행 request_params = { supplierId: 그 품목의 주 거래처, itemIds: [itemId] } (에이전트 쪽 PurchaseTarget 모양 그대로), 작업 입력은 빈 객체.
 * 단골 가게(MANUAL, #423)는 AI 작업 없이 Spring 이 발주 필요량으로 바로 제안을 만든다 (온라인으로 상품 · 가격을 확인할 수 없다).
 * 주 거래처 없음 · 필요량 없음은 작업에 넣지 않고 사유를 준다.
 * Python 호출이 있어 트랜잭션을 걸지 않는다 (작업 행은 AgentJobStartService 가 따로 커밋한다).
 */
@Service
@RequiredArgsConstructor
public class PurchaseSuggestService {

    /** 열린 제안: 사장님이 아직 결정하지 않은 버전. 발주 제안은 보완 필요(NEEDS_FIX)를 만들지 않는다 */
    private static final Set<SuggestionStatus> OPEN = EnumSet.of(SuggestionStatus.PENDING, SuggestionStatus.ON_HOLD);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final StoreService storeService;
    private final PurchaseNeedService purchaseNeedService;
    private final AgentJobStartService agentJobStartService;      // AI 작업 시작은 에이전트 쪽 service 로만
    private final AgentSuggestionService agentSuggestionService;
    private final PurchasePlanService purchasePlanService;
    private final PurchaseOrderService purchaseOrderService;
    private final JsonMapper jsonMapper;
    private final Validator validator;

    /** 업무 키 앞부분: purchase:store:{매장}:item:{품목}: (끝의 ':' 까지 넣어 품목 3 과 30 이 섞이지 않게) */
    static String workflowKeyPrefix(Long storeId, Long itemId) {
        return "purchase:store:" + storeId + ":item:" + itemId + ":";
    }

    /**
     * 발주 제안 업무 키 = purchase:store:{매장}:item:{품목}:{그 품목에서 가장 최근에 결정(승인 · 반려)된 발주 제안 번호, 없으면 0} (#463).
     * 결정 전에는 키가 그대로라 다시 눌러도 진행 중인 작업 · 열린 제안 하나, 다시 추천받으면 같은 업무의 새 버전(옛 버전은 대체됨)이다.
     * 승인 · 반려하면 그 품목의 다음 추천은 새 키 → 같은 품목을 하루 두 번 발주할 수 있다. 다른 품목의 결정으로는 바뀌지 않는다
     * (매장 전체 번호를 쓰면 같은 품목에 결정 전 제안이 둘 생기고, 둘 다 승인하면 두 번 주문된다)
     */
    String workflowKey(Long storeId, Long itemId) {
        String prefix = workflowKeyPrefix(storeId, itemId);
        return prefix + agentSuggestionService.latestDecidedId(storeId, SuggestionType.PURCHASE, prefix).orElse(0L);
    }

    /**
     * 발주 신청 (요청 순서대로 품목마다). 없거나 다른 매장 · 사용 중지 품목이 하나라도 있으면 404, 남의 매장이면 403.
     * 1. 그 품목에 열린 제안(검토 대기 · 보류)이 있으면 새로 만들지 않고 그 제안 번호를 준다 (#457 결정 3)
     * 2. 필요량 없음 · 주 거래처 없음은 skipped. 단골 가게는 구매 수량을 계산하지 못했으면(포장 규격 없음) skipped
     * 3. 단골 가게는 AI 없이 바로 제안을 저장하고 그 제안 번호를 준다 (#423, job = null)
     * 4. 아니면 작업을 시작한다. 같은 업무 키 작업이 진행 중이면 그 작업을 준다 (created = false)
     * Python 에 넘기지 못하면 AgentJobStartService 가 503 · 500 을 던진다 — 그 전에 시작한 품목 작업은 남고, 다시 누르면 그 작업을 준다
     */
    public PurchaseSuggestStartResponse start(Long memberId, Long storeId, PurchaseSuggestStartRequest request) {
        storeService.checkOwner(memberId, storeId);
        List<Long> ids = List.copyOf(new LinkedHashSet<>(request.itemIds()));
        Map<Long, PurchaseNeedResponse> needs = purchaseNeedService.needsOf(storeId, ids).stream()
                .collect(Collectors.toMap(PurchaseNeedResponse::itemId, Function.identity()));
        if (needs.size() != ids.size()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "품목을 찾을 수 없어요 (사용 중지된 품목은 발주 신청할 수 없어요)");
        }

        List<PurchaseSuggestStartResponse.Started> started = new ArrayList<>();
        List<PurchaseSuggestStartResponse.Skipped> skipped = new ArrayList<>();
        for (Long itemId : ids) {
            PurchaseNeedResponse need = needs.get(itemId);
            String key = workflowKey(storeId, itemId);
            Optional<AgentSuggestionResponse> open = openSuggestion(storeId, key);
            if (open.isPresent()) {
                started.add(new PurchaseSuggestStartResponse.Started(itemId, need.name(), need.supplierId(), need.supplierName(),
                        false, null, open.get().suggestionId()));
                continue;
            }
            boolean manual = need.orderChannel() == PurchaseOrderChannel.MANUAL;
            PurchaseSuggestSkipReason reason = !positive(need.needQty()) || (manual && !positive(need.orderQty())) ? PurchaseSuggestSkipReason.NO_NEED
                    : need.supplierId() == null ? PurchaseSuggestSkipReason.NO_SUPPLIER
                    : null;
            if (reason != null) {
                skipped.add(new PurchaseSuggestStartResponse.Skipped(itemId, need.name(), reason, need.reasons()));
                continue;
            }
            if (manual) {
                AgentSuggestionResponse saved = saveManual(storeId, key, need, null);
                started.add(new PurchaseSuggestStartResponse.Started(itemId, need.name(), need.supplierId(), need.supplierName(),
                        true, null, saved.suggestionId()));
                continue;
            }
            Map<String, Object> params = Map.of("supplierId", need.supplierId(), "itemIds", List.of(itemId));
            AgentJobStartService.Started job = agentJobStartService.start(storeId, memberId, AgentJobType.PURCHASE_SUGGEST, key, params, Map.of());
            started.add(new PurchaseSuggestStartResponse.Started(itemId, need.name(), need.supplierId(), need.supplierName(),
                    job.created(), job.job(), null));
        }
        return new PurchaseSuggestStartResponse(List.copyOf(started), List.copyOf(skipped));
    }

    /** 그 업무 키의 열린 제안 (가장 높은 버전). 결정 전 버전은 하나뿐이다 (새 버전이 저장되면 옛 버전은 대체됨) */
    private Optional<AgentSuggestionResponse> openSuggestion(Long storeId, String workflowKey) {
        return agentSuggestionService.findByWorkflow(storeId, workflowKey, SuggestionType.PURCHASE).stream()
                .filter(s -> OPEN.contains(s.status()))
                .max(Comparator.comparingInt(AgentSuggestionResponse::version));
    }

    // ---- 추천안 직접 수정 · 재생성 (#400 · #463) ----

    /**
     * 사장님이 후보를 빼거나 수량을 바꾼 새 버전(OWNER_EDITED · PENDING)을 저장한다. AI · 상품 조회를 부르지 않는다.
     * - 보낸 후보만 남긴다. 추천안에 없는 후보 · 같은 후보 두 번 · 바뀐 것 없음은 400
     * - 상품 · 가격 · 배송비 · 도착일 · 후보 번호는 그대로, 줄 금액 · 총액은 서버가 다시 계산하고 총액 순으로 다시 놓는다 (첫 후보 = 가장 싼 후보).
     *   수량 = ⌈필요량 ÷ 상품 1개 양⌉ 규칙은 보지 않는다 (사장님이 이유를 남기고 바꾼다)
     * - 최신 버전 · 검토 대기 · 보류 · 같은 업무의 승인 여부 · AI 재추천 중은 에이전트 쪽(saveOwnerEdit)이 업무 키를 잠근 뒤 확인한다 (409)
     * 트랜잭션을 걸지 않는다: saveOwnerEdit 이 업무 키를 잠근 뒤 제안을 새로 읽어야 한다 (쿠폰 수정과 같음)
     */
    public AgentSuggestionResponse edit(Long memberId, Long storeId, Long suggestionId, PurchaseEditRequest request) {
        AgentSuggestionResponse base = purchaseSuggestion(memberId, storeId, suggestionId);
        PurchaseSuggestionPayload payload = PurchaseApprovalService.payloadOf(jsonMapper, validator, base.payload());
        if (request.reason() == PurchaseEditReason.OTHER && (request.reasonText() == null || request.reasonText().isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기타 이유를 적어 주세요");
        }
        Map<String, Integer> wanted = new LinkedHashMap<>();
        for (PurchaseEditRequest.Line line : request.candidates()) {
            if (wanted.putIfAbsent(line.candidateId(), line.qty()) != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "같은 후보를 두 번 보냈어요: " + line.candidateId());
            }
        }
        Set<String> inPayload = payload.candidates().stream().map(PurchaseSuggestionPayload.Candidate::candidateId).collect(Collectors.toSet());
        List<String> unknown = wanted.keySet().stream().filter(id -> !inPayload.contains(id)).toList();
        if (!unknown.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 추천안에 없는 후보예요: " + unknown);
        }

        List<PurchaseSuggestionPayload.Candidate> kept = new ArrayList<>();
        List<Map<String, Object>> changed = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        for (PurchaseSuggestionPayload.Candidate candidate : payload.candidates()) {
            Integer qty = wanted.get(candidate.candidateId());
            if (qty == null) {
                removed.add(candidate.candidateId());
                continue;
            }
            if (qty.intValue() != candidate.qty()) {
                changed.add(Map.of("candidateId", candidate.candidateId(), "fromQty", candidate.qty(), "toQty", qty));
            }
            kept.add(candidate.withQty(qty));
        }
        if (removed.isEmpty() && changed.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "바뀐 것이 없어요");
        }
        // 안정 정렬: 같으면 원래 순서. 금액을 모르는 단골 가게 줄은 뒤로.
        // 대안 추천 받기 버전(#615)은 주 거래처 줄(대안 아님)을 맨 앞에 두고 대안만 총액 순으로 (저장 때 순서와 같게)
        Comparator<PurchaseSuggestionPayload.Candidate> byTotal =
                Comparator.comparing(PurchaseSuggestionPayload.Candidate::totalAmount, Comparator.nullsLast(Comparator.naturalOrder()));
        boolean ownerRequested = kept.stream().anyMatch(PurchaseSuggestionPayload.Candidate::isOwnerRequested);
        kept.sort(ownerRequested
                ? Comparator.comparing((PurchaseSuggestionPayload.Candidate c) -> c.alternative() != null).thenComparing(byTotal)
                : byTotal);
        PurchaseSuggestionPayload edited = new PurchaseSuggestionPayload(payload.itemId(), payload.designated(), List.copyOf(kept));

        Map<String, Object> evidence = new LinkedHashMap<>(base.evidence() == null ? Map.of() : base.evidence());
        Map<String, Object> ownerEdit = new LinkedHashMap<>();
        ownerEdit.put("baseSuggestionId", suggestionId);
        ownerEdit.put("removedCandidateIds", removed);
        ownerEdit.put("changed", changed);
        evidence.put("ownerEdit", ownerEdit);   // 무엇을 바꿨는지 (AI 근거 need · dropped · validation 은 그대로 둔다)
        String text = request.reasonText() == null || request.reasonText().isBlank() ? null : request.reasonText().strip();
        String changeReason = text == null ? request.reason().name() : request.reason().name() + ": " + text;
        @SuppressWarnings("unchecked")
        Map<String, Object> payloadMap = jsonMapper.convertValue(edited, Map.class);
        return agentSuggestionService.saveOwnerEdit(storeId, suggestionId, SuggestionType.PURCHASE, base.title(),
                editedSummary(storeId, base, payload, edited), payloadMap, evidence, changeReason);
    }

    /**
     * 추천안 재생성 (#400 · #463): 그 추천안의 품목 · 주 거래처로 작업을 같은 업무 키로 다시 시작한다 → 새 버전(REGENERATE_REQUESTED, 부모 = 이 추천안).
     * - 최신 버전 · 검토 대기 · 보완 필요 · 보류만 (AgentSuggestionService.checkRegenerable, 아니면 409)
     * - 지금 그 품목 업무 키(마지막 결정 이후)의 추천안이어야 한다. 옛 흐름 · 읽을 수 없는 payload 면 409
     * - request_params = { supplierId, itemIds: [itemId], baseSuggestionId }, 입력 {}
     * - 작업 맥락(PurchasePlanService.context)을 먼저 확인한다: 거래처가 없어졌거나 MANUAL 이거나, 품목의 주 거래처가 바뀌었거나 사용 중지됐으면
     *   작업을 시작하지 않고 409 (#403 리뷰 3: 시작 뒤 Python 맥락 조회에서 실패하면 사장님이 이유를 모른다)
     * - 같은 업무 키로 AI 작업이 진행 중이면 409
     */
    public Regenerated regenerate(Long memberId, Long storeId, Long suggestionId) {
        AgentSuggestionResponse base = purchaseSuggestion(memberId, storeId, suggestionId);
        String key = agentSuggestionService.checkRegenerable(storeId, suggestionId, SuggestionType.PURCHASE);
        PurchaseSuggestionPayload payload = PurchaseApprovalService.payloadOf(jsonMapper, validator, base.payload());
        Long itemId = payload.itemId();
        if (!key.equals(workflowKey(storeId, itemId))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 끝난 추천 흐름의 추천안이에요. 새로 발주 신청해 주세요");
        }
        Long supplierId = payload.designated().supplierId();
        if (payload.hasManualLine()) {
            return new Regenerated(null, regenerateManual(storeId, key, itemId, supplierId, suggestionId));
        }
        purchasePlanService.context(storeId, supplierId, List.of(itemId), false);   // 작업이 맥락 조회에서 실패할 상태면 여기서 409
        Map<String, Object> params = Map.of("supplierId", supplierId, "itemIds", List.of(itemId), "baseSuggestionId", suggestionId);
        AgentJobStartService.Started started = agentJobStartService.start(storeId, memberId, AgentJobType.PURCHASE_SUGGEST, key, params, Map.of());
        if (!started.created()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "AI 가 다시 추천하는 중이에요. 끝난 뒤 요청해 주세요");
        }
        return new Regenerated(started.job(), null);
    }

    /**
     * "대안 추천 받기" (#423 · #615, contracts/purchase-suggest 대안 추천 받기): 주 거래처 추천에서 다른 쇼핑몰 대안을 AI 가 찾는다.
     * 작업은 같은 업무 키 · 재생성과 같은 모양(부모 = 기준, REGENERATE_REQUESTED)이고, 저장할 때 Spring 이 기준의 주 거래처 줄을 C1 으로 붙여 새 버전을 만든다.
     * - 기준 = 최신 버전 · 검토 대기 · 보류 (checkRegenerable) · 지금 그 품목 업무 키 · 주 거래처 줄만 있는 제안
     *   (단골 가게 MANUAL_SUPPLIER 또는 지정 상품 OK). 대안이 이미 있으면 409
     * - 맥락을 먼저 확인한다: 품목의 주 거래처가 그 거래처가 아니게 됐거나 품목이 사용 중지됐으면 409. 단골 가게인데 찾을 제휴몰이 없으면 409.
     *   쇼핑몰 주 거래처의 지정 상품(purchaseConfig.productRef)이 기준의 designated.productRef 와 다르면 409
     *   (쇼핑몰 주 거래처는 그 쇼핑몰도 찾는 곳이다)
     * - request_params = { supplierId: 주 거래처, itemIds: [itemId], baseSuggestionId, alternatives: true }, 입력 = { suggestionId, baseVersion }
     * - 같은 업무 키로 AI 작업이 진행 중이면 409
     */
    public AgentJobResponse searchAlternatives(Long memberId, Long storeId, Long suggestionId) {
        AgentSuggestionResponse base = purchaseSuggestion(memberId, storeId, suggestionId);
        String key = agentSuggestionService.checkRegenerable(storeId, suggestionId, SuggestionType.PURCHASE);
        PurchaseSuggestionPayload payload = PurchaseApprovalService.payloadOf(jsonMapper, validator, base.payload());
        Long itemId = payload.itemId();
        if (!key.equals(workflowKey(storeId, itemId))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 끝난 추천 흐름의 추천안이에요. 새로 발주 신청해 주세요");
        }
        PurchaseDesignatedOutcome outcome = payload.designated().outcome();
        boolean manual = outcome == PurchaseDesignatedOutcome.MANUAL_SUPPLIER;
        if (payload.hasAlternative() || (!manual && outcome != PurchaseDesignatedOutcome.OK)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 대안이 있는 추천이에요");
        }
        Long supplierId = payload.designated().supplierId();
        PurchaseContextResponse context = purchasePlanService.context(storeId, supplierId, List.of(itemId), true);   // 주 거래처 · 품목이 바뀌었으면 409
        if (manual && context.partnerMalls().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "대안을 찾을 제휴 쇼핑몰이 없어요");
        }
        // 추천 뒤 품목 수정에서 지정 상품을 바꿨으면 기준 제안의 지정 상품으로 찾지 않는다 (찾고 나서 저장할 때 409 거나 옛 상품이 대안으로 나온다)
        InventoryPurchaseConfig config = context.item().purchaseConfig();
        if (!manual && !Objects.equals(config == null ? null : config.productRef(), payload.designated().productRef())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "품목의 지정 상품이 바뀌었어요. 새로 발주 추천을 받아 주세요");
        }
        Map<String, Object> params = Map.of("supplierId", supplierId, "itemIds", List.of(itemId), "baseSuggestionId", suggestionId,
                "alternatives", true);
        Map<String, Object> input = Map.of("suggestionId", suggestionId, "baseVersion", base.version());
        AgentJobStartService.Started started = agentJobStartService.start(storeId, memberId, AgentJobType.PURCHASE_SUGGEST, key, params, input);
        if (!started.created()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "AI 가 이 품목의 후보를 찾는 중이에요. 끝난 뒤 요청해 주세요");
        }
        return started.job();
    }

    /** 재생성 결과: AI 작업을 시작했으면 job (202), 단골 가게 제안을 바로 다시 계산했으면 suggestion (201) */
    public record Regenerated(AgentJobResponse job, AgentSuggestionResponse suggestion) {}

    // ---- 단골 가게 제안 (#423): AI 없이 발주 필요량 · 지난 단가 · 배송 기간으로 만든다 ----

    /**
     * 단골 가게 재생성 = 지금 필요량으로 다시 계산한 새 버전 (REGENERATE_REQUESTED, 부모 = 기준). AI 를 부르지 않는다.
     * 품목의 주 거래처가 그 단골 가게가 아니게 됐거나(바뀜 · 없어짐 · 단골 가게가 아님) 구매 수량을 계산할 수 없으면 409
     */
    private AgentSuggestionResponse regenerateManual(Long storeId, String key, Long itemId, Long supplierId, Long baseSuggestionId) {
        PurchaseNeedResponse need = purchaseNeedService.needsOf(storeId, List.of(itemId)).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "품목을 찾을 수 없어요 (사용 중지된 품목은 다시 계산할 수 없어요)"));
        if (!supplierId.equals(need.supplierId()) || need.orderChannel() != PurchaseOrderChannel.MANUAL) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "품목의 주 거래처가 바뀌었어요. 새로 발주 신청해 주세요");
        }
        if (!positive(need.needQty()) || !positive(need.orderQty())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "지금은 발주 필요량이 없거나 계산할 수 없어요: " + need.reasons());
        }
        return saveManual(storeId, key, need, baseSuggestionId);
    }

    private AgentSuggestionResponse saveManual(Long storeId, String key, PurchaseNeedResponse need, Long baseSuggestionId) {
        BigDecimal lastUnitPrice = purchaseOrderService.lastUnitPricesOf(storeId, need.supplierId(), List.of(need.itemId())).get(need.itemId());
        PurchaseSuggestionPayload payload = manualPayload(need, lastUnitPrice, LocalDate.now(KST));
        @SuppressWarnings("unchecked")
        Map<String, Object> payloadMap = jsonMapper.convertValue(payload, Map.class);
        return agentSuggestionService.saveBySystem(storeId, key, SuggestionType.PURCHASE, need.name() + " 발주",
                manualSummary(need, payload.candidates().getFirst()), payloadMap, manualEvidence(need, lastUnitPrice), baseSuggestionId);
    }

    /** 단골 가게 제안 요약. 예) 다온베이커리포장에 5개 주문 (예상 32000원) */
    private static String manualSummary(PurchaseNeedResponse need, PurchaseSuggestionPayload.Candidate line) {
        return need.supplierName() + "에 " + line.qty() + (need.purchaseUnit() == null ? "개" : need.purchaseUnit()) + " 주문"
                + (line.totalAmount() == null ? " (산 적이 없어 금액은 주문 뒤 입력)" : " (예상 " + line.totalAmount().setScale(0, RoundingMode.HALF_UP).toPlainString() + "원)");
    }

    /**
     * 사장님 수정본의 요약. 단골 가게 줄만 남은 제안은 요약에 수량 · 금액이 있으므로 고친 값으로 다시 만든다.
     * 품목이 사용 중지됐거나, 주 거래처가 그 단골 가게가 아니게 됐거나, 상품 1개 양이 바뀌어 가게 이름 · 단위를 믿을 수 없으면
     * 옛 수량이 남지 않게 null.
     * 그 밖의 제안은 AI 요약이다: 대안 개수와 첫 대안(가장 싼 곳 · 추천)을 적으므로, 수정으로 둘 중 하나가 바뀌면 null, 아니면 그대로 둔다.
     */
    private String editedSummary(Long storeId, AgentSuggestionResponse base, PurchaseSuggestionPayload before,
                                 PurchaseSuggestionPayload edited) {
        if (edited.hasManualLine() && !edited.hasAlternative()) {
            PurchaseSuggestionPayload.Candidate line = edited.candidates().getFirst();
            return purchaseNeedService.needsOf(storeId, List.of(edited.itemId())).stream()
                    .filter(need -> line.supplierId().equals(need.supplierId()) && need.orderChannel() == PurchaseOrderChannel.MANUAL
                            && need.packSize() != null && need.packSize().compareTo(line.unitsPerOrder()) == 0)
                    .findFirst().map(need -> manualSummary(need, line)).orElse(null);
        }
        List<PurchaseSuggestionPayload.Candidate> was = alternatives(before);
        List<PurchaseSuggestionPayload.Candidate> now = alternatives(edited);
        // 요약은 첫 대안의 가게(쇼핑몰) 이름을 적으므로 후보 번호가 아니라 가게로 비교한다
        boolean same = was.size() == now.size() && (now.isEmpty()
                || Objects.equals(was.getFirst().supplierId(), now.getFirst().supplierId())
                && Objects.equals(was.getFirst().mallKey(), now.getFirst().mallKey()));
        return same ? base.summary() : null;
    }

    /** 대안 후보를 총액 순으로 (같으면 원래 순서). 첫 번째 = 요약이 가리키는 가장 싼 대안 */
    private static List<PurchaseSuggestionPayload.Candidate> alternatives(PurchaseSuggestionPayload payload) {
        return payload.candidates().stream().filter(c -> c.alternative() != null)
                .sorted(Comparator.comparing(PurchaseSuggestionPayload.Candidate::totalAmount, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    /**
     * 단골 가게 제안 payload (후보 = 단골 가게 줄 하나 C1). 상품 코드 · 판매자 · 옵션 · 확인 시각 · 배송비는 없다.
     * - 수량 = 발주 필요량의 구매 수량 (⌈필요량 ÷ pack_size⌉), 상품 1개 양 = pack_size
     * - 예상 단가 = 같은 가게 마지막 발주의 관리 단위 단가 × pack_size (원 단위 반올림). 산 적이 없으면 null → 금액도 null (0원으로 채우지 않는다)
     * - 도착 예정일 = 오늘 + 거래처 배송 기간 (모르면 null)
     */
    static PurchaseSuggestionPayload manualPayload(PurchaseNeedResponse need, BigDecimal lastUnitPrice, LocalDate today) {
        int qty = need.orderQty().setScale(0, RoundingMode.UP).intValueExact();
        BigDecimal packSize = need.packSize();
        BigDecimal unitPrice = lastUnitPrice == null ? null : lastUnitPrice.multiply(packSize).setScale(0, RoundingMode.HALF_UP);
        BigDecimal lineAmount = unitPrice == null ? null : unitPrice.multiply(BigDecimal.valueOf(qty));
        LocalDate arrival = need.leadTimeDays() == null ? null : today.plusDays(need.leadTimeDays());
        PurchaseSuggestionPayload.Candidate line = new PurchaseSuggestionPayload.Candidate("C1", need.supplierId(), null, null, need.name(),
                null, null, null, qty, packSize, unitPrice, null, arrival, null, null, lineAmount, lineAmount);
        return new PurchaseSuggestionPayload(need.itemId(),
                new PurchasePlanRequest.Designated(need.supplierId(), null, PurchaseDesignatedOutcome.MANUAL_SUPPLIER), List.of(line));
    }

    /** 단골 가게 제안 근거: 발주 필요량 계산 값 + 예상 단가 · 배송 기간의 출처 */
    private static Map<String, Object> manualEvidence(PurchaseNeedResponse need, BigDecimal lastUnitPrice) {
        Map<String, Object> needMap = new LinkedHashMap<>();
        needMap.put("targetQty", need.targetQty());
        needMap.put("estimatedQty", need.estimatedQty());
        needMap.put("incomingQty", need.incomingQty());
        needMap.put("needQty", need.needQty());
        needMap.put("packSize", need.packSize());
        needMap.put("orderQty", need.orderQty());
        needMap.put("reasons", need.reasons());
        Map<String, Object> manual = new LinkedHashMap<>();
        manual.put("lastUnitPrice", lastUnitPrice);          // 관리 단위 1당, 없으면 null
        manual.put("leadTimeDays", need.leadTimeDays());
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("source", "SYSTEM");
        evidence.put("need", needMap);
        evidence.put("manual", manual);
        return evidence;
    }

    /** 내 매장의 발주 추천안 (다른 매장 403, 없거나 다른 유형 404) */
    private AgentSuggestionResponse purchaseSuggestion(Long memberId, Long storeId, Long suggestionId) {
        AgentSuggestionResponse base = agentSuggestionService.get(memberId, storeId, suggestionId);
        if (base.suggestionType() != SuggestionType.PURCHASE) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "발주 추천안을 찾을 수 없어요");
        }
        return base;
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }
}
