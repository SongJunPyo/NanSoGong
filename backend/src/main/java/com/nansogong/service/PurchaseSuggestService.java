package com.nansogong.service;

import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.InventoryItemResponse;
import com.nansogong.dto.PurchaseEditRequest;
import com.nansogong.dto.PurchaseNeedResponse;
import com.nansogong.dto.PurchaseSuggestStartRequest;
import com.nansogong.dto.PurchaseSuggestStartResponse;
import com.nansogong.dto.PurchaseSuggestionPayload;
import com.nansogong.dto.PurchaseSupplierResponse;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.PurchaseEditReason;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseSuggestSkipReason;
import com.nansogong.model.SuggestionChangeSource;
import com.nansogong.model.SuggestionType;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * AI 발주 제안 시작 (#305, 구현-3-8 · UF-12) · 추천안 직접 수정 · 재생성 (#400, 구현-3-10). 거래처 하나 = 작업 하나 = 제안 하나 (승인 뒤 발주 하나, #162 정할 것 3).
 * 여러 거래처 품목을 고르면 거래처별로 작업을 나눠 시작한다. 단골 가게(MANUAL) · 주 거래처 없음 · 필요량 없음은 작업에 넣지 않고 사유를 준다.
 * 작업 행 request_params = { supplierId, itemIds }, 작업 입력은 빈 객체 (contracts/purchase-suggest/README.md).
 * Python 호출이 있어 트랜잭션을 걸지 않는다 (작업 행은 AgentJobStartService 가 따로 커밋한다).
 */
@Service
@RequiredArgsConstructor
public class PurchaseSuggestService {

    private final StoreService storeService;
    private final PurchaseNeedService purchaseNeedService;
    private final AgentJobStartService agentJobStartService;      // AI 작업 시작은 에이전트 쪽 service 로만
    private final AgentSuggestionService agentSuggestionService;
    private final AgentJobService agentJobService;
    private final PurchaseSupplierService purchaseSupplierService;
    private final PurchasePlanService purchasePlanService;
    private final InventoryItemService inventoryItemService;
    private final JsonMapper jsonMapper;
    private final Validator validator;

    /** 제목에 쓰는 거래처명 · 품목명 길이 한도 (Python 발주 그래프 TITLE_NAME_MAX 와 같다. 둘 다 한도여도 제목 200자 안) */
    static final int TITLE_NAME_MAX = 80;

    /** 업무 키 앞부분: purchase:store:{매장}:supplier:{거래처}: (끝의 ':' 까지 넣어 거래처 3 과 30 이 섞이지 않게) */
    static String workflowKeyPrefix(Long storeId, Long supplierId) {
        return "purchase:store:" + storeId + ":supplier:" + supplierId + ":";
    }

    /**
     * 발주 제안 업무 키 = purchase:store:{매장}:supplier:{거래처}:{그 거래처에서 가장 최근에 결정(승인 · 반려)된 발주 제안 번호, 없으면 0}.
     * 결정 전에는 키가 그대로라 다시 눌러도 진행 중인 작업 하나, 다시 추천받으면 같은 업무의 새 버전(옛 버전은 대체됨)이다.
     * 승인 · 반려하면 그 거래처의 다음 추천은 새 키 → 같은 거래처에 하루 두 번 발주할 수 있다. 다른 거래처의 결정으로는 바뀌지 않는다
     * (매장 전체 번호를 쓰면 같은 거래처에 결정 전 제안이 둘 생기고, 둘 다 승인하면 두 번 주문된다)
     */
    String workflowKey(Long storeId, Long supplierId) {
        String prefix = workflowKeyPrefix(storeId, supplierId);
        return prefix + agentSuggestionService.latestDecidedId(storeId, SuggestionType.PURCHASE, prefix).orElse(0L);
    }

    /**
     * 시작. itemIds 가 없으면 발주 필요 목록에서 필요량이 있는 품목 전부, 있으면 그 품목들 (없거나 다른 매장 · 사용 중지 품목이면 404).
     * 같은 거래처 작업이 진행 중이면 새로 만들지 않고 그 작업을 준다 (created = false). 이번에 고른 품목 중 그 작업에 없는 것은
     * skipped(JOB_IN_PROGRESS)에 넣는다. 남의 매장이면 403.
     * Python 에 넘기지 못하면 AgentJobStartService 가 503 · 500 을 던진다 — 그 전에 시작한 거래처 작업은 남고, 다시 누르면 그 작업을 준다
     */
    public PurchaseSuggestStartResponse start(Long memberId, Long storeId, PurchaseSuggestStartRequest request) {
        storeService.checkOwner(memberId, storeId);
        List<Long> ids = request == null || request.itemIds() == null ? List.of() : List.copyOf(new LinkedHashSet<>(request.itemIds()));
        List<PurchaseNeedResponse> needs;
        if (ids.isEmpty()) {
            needs = purchaseNeedService.getNeeds(memberId, storeId).stream().filter(need -> positive(need.needQty())).toList();
        } else {
            needs = purchaseNeedService.needsOf(storeId, ids);
            if (needs.size() != ids.size()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "품목을 찾을 수 없어요 (사용 중지된 품목은 추천받을 수 없어요)");
            }
        }

        List<PurchaseSuggestStartResponse.Skipped> skipped = new ArrayList<>();
        Map<Long, List<PurchaseNeedResponse>> bySupplier = new TreeMap<>();
        for (PurchaseNeedResponse need : needs) {
            PurchaseSuggestSkipReason reason = !positive(need.needQty()) ? PurchaseSuggestSkipReason.NO_NEED
                    : need.supplierId() == null ? PurchaseSuggestSkipReason.NO_SUPPLIER
                    : need.orderChannel() == PurchaseOrderChannel.MANUAL ? PurchaseSuggestSkipReason.MANUAL_SUPPLIER
                    : null;
            if (reason != null) {
                skipped.add(new PurchaseSuggestStartResponse.Skipped(need.itemId(), need.name(), reason, need.reasons()));
            } else {
                bySupplier.computeIfAbsent(need.supplierId(), id -> new ArrayList<>()).add(need);
            }
        }

        List<PurchaseSuggestStartResponse.Job> jobs = new ArrayList<>();
        bySupplier.forEach((supplierId, items) -> {
            List<Long> itemIds = items.stream().map(PurchaseNeedResponse::itemId).sorted().toList();
            Map<String, Object> params = Map.of("supplierId", supplierId, "itemIds", itemIds);
            AgentJobStartService.Started started = agentJobStartService.start(storeId, memberId, AgentJobType.PURCHASE_SUGGEST,
                    workflowKey(storeId, supplierId), params, Map.of());
            jobs.add(new PurchaseSuggestStartResponse.Job(supplierId, items.get(0).supplierName(), started.created(), started.job()));
            if (!started.created()) {
                // 진행 중인 작업은 그때 고른 품목만 다룬다 → 이번에 새로 고른 품목이 조용히 빠지지 않게 알린다
                Set<Long> covered = new HashSet<>(agentJobService.purchaseItemIdsOf(started.job().jobId()));
                items.stream().filter(need -> !covered.contains(need.itemId()))
                        .forEach(need -> skipped.add(new PurchaseSuggestStartResponse.Skipped(need.itemId(), need.name(),
                                PurchaseSuggestSkipReason.JOB_IN_PROGRESS, need.reasons())));
            }
        });
        return new PurchaseSuggestStartResponse(List.copyOf(jobs), List.copyOf(skipped));
    }

    // ---- 추천안 직접 수정 · 재생성 (#400) ----

    /**
     * 사장님이 품목을 빼거나 수량을 바꾼 새 버전(OWNER_EDITED · PENDING)을 저장한다. AI · 상품 조회를 부르지 않는다.
     * - 보낸 품목만 남긴다 (품목 일부만 승인할 때도 이것으로 새 버전을 만든 뒤 승인한다). 추천안에 없는 품목 · 같은 품목 두 번 · 바뀐 것 없음은 400
     * - 상품 · 가격 · 배송비 · 도착일은 그대로, 줄 금액 · 총액은 서버가 다시 계산한다. 수량 = ⌈필요량 ÷ 상품 1개 양⌉ 규칙은 보지 않는다 (사장님이 이유를 남기고 바꾼다)
     * - 최신 버전 · 검토 대기 · 보류 · 같은 업무의 승인 여부 · AI 재추천 중은 에이전트 쪽(saveOwnerEdit)이 업무 키를 잠근 뒤 확인한다 (409)
     * 트랜잭션을 걸지 않는다: saveOwnerEdit 이 업무 키를 잠근 뒤 제안을 새로 읽어야 한다 (쿠폰 수정과 같음)
     */
    public AgentSuggestionResponse edit(Long memberId, Long storeId, Long suggestionId, PurchaseEditRequest request) {
        AgentSuggestionResponse base = purchaseSuggestion(memberId, storeId, suggestionId);
        PurchaseSuggestionPayload payload = PurchaseApprovalService.payloadOf(jsonMapper, validator, base.payload());
        if (request.reason() == PurchaseEditReason.OTHER && (request.reasonText() == null || request.reasonText().isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기타 이유를 적어 주세요");
        }
        Map<Long, Integer> wanted = new LinkedHashMap<>();
        for (PurchaseEditRequest.Line line : request.items()) {
            if (wanted.putIfAbsent(line.itemId(), line.qty()) != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "같은 품목을 두 번 보냈어요: " + line.itemId());
            }
        }
        Set<Long> inPayload = payload.items().stream().map(PurchaseSuggestionPayload.Line::itemId).collect(Collectors.toSet());
        List<Long> unknown = wanted.keySet().stream().filter(id -> !inPayload.contains(id)).toList();
        if (!unknown.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 추천안에 없는 품목이에요: " + unknown);
        }

        List<PurchaseSuggestionPayload.Line> kept = new ArrayList<>();
        List<Map<String, Object>> changed = new ArrayList<>();
        List<Long> removed = new ArrayList<>();
        for (PurchaseSuggestionPayload.Line line : payload.items()) {
            Integer qty = wanted.get(line.itemId());
            if (qty == null) {
                removed.add(line.itemId());
                continue;
            }
            if (qty.intValue() != line.qty()) {
                changed.add(Map.of("itemId", line.itemId(), "fromQty", line.qty(), "toQty", qty));
            }
            kept.add(new PurchaseSuggestionPayload.Line(line.itemId(), line.productRef(), line.productName(), line.optionId(),
                    line.sellerName(), qty, line.unitsPerOrder(), line.unitPrice(), line.shippingFee(), line.expectedArrival(),
                    line.checkedAt(), line.alternative(), line.unitPrice().multiply(BigDecimal.valueOf(qty))));
        }
        if (removed.isEmpty() && changed.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "바뀐 것이 없어요");
        }
        BigDecimal total = kept.stream().map(l -> l.lineAmount().add(l.shippingFee())).reduce(BigDecimal.ZERO, BigDecimal::add);
        PurchaseSuggestionPayload edited = new PurchaseSuggestionPayload(payload.supplierId(), List.copyOf(kept), total);

        Map<String, Object> evidence = new LinkedHashMap<>(base.evidence() == null ? Map.of() : base.evidence());
        Map<String, Object> ownerEdit = new LinkedHashMap<>();
        ownerEdit.put("baseSuggestionId", suggestionId);
        ownerEdit.put("removedItemIds", removed);
        ownerEdit.put("changed", changed);
        evidence.put("ownerEdit", ownerEdit);   // 무엇을 바꿨는지 (AI 근거 needs · checks 는 그대로 둔다)
        String text = request.reasonText() == null || request.reasonText().isBlank() ? null : request.reasonText().strip();
        String changeReason = text == null ? request.reason().name() : request.reason().name() + ": " + text;
        @SuppressWarnings("unchecked")
        Map<String, Object> payloadMap = jsonMapper.convertValue(edited, Map.class);
        return agentSuggestionService.saveOwnerEdit(storeId, suggestionId, SuggestionType.PURCHASE, title(storeId, edited),
                base.summary(), payloadMap, evidence, changeReason);
    }

    /**
     * 추천안 재생성 (#400): 그 추천안의 거래처 · 품목으로 P3 작업을 같은 업무 키로 다시 시작한다 → 새 버전(REGENERATE_REQUESTED, 부모 = 이 추천안).
     * - 최신 버전 · 검토 대기 · 보완 필요 · 보류만 (AgentSuggestionService.checkRegenerable, 아니면 409)
     * - 지금 그 거래처 업무 키(마지막 결정 이후)의 추천안이어야 한다. 옛 흐름이면 409
     * - 품목 = itemIdsOf. request_params = { supplierId, itemIds, baseSuggestionId }, 입력 {}
     * - 작업 맥락(PurchasePlanService.context)을 먼저 확인한다: 거래처가 없어졌거나 MANUAL 이거나, 이 거래처에서 살 품목이 남지 않았으면
     *   (주 거래처 변경 · 사용 중지) 작업을 시작하지 않고 409 (#403 리뷰 3: 시작 뒤 Python 맥락 조회에서 실패하면 사장님이 이유를 모른다)
     * - 같은 업무 키로 AI 작업이 진행 중이면 409
     */
    public AgentJobResponse regenerate(Long memberId, Long storeId, Long suggestionId) {
        AgentSuggestionResponse base = purchaseSuggestion(memberId, storeId, suggestionId);
        String key = agentSuggestionService.checkRegenerable(storeId, suggestionId, SuggestionType.PURCHASE);
        if (!(base.payload().get("supplierId") instanceof Number supplier)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "추천안 내용을 읽을 수 없어요. 새로 추천받아 주세요");
        }
        Long supplierId = supplier.longValue();
        if (!key.equals(workflowKey(storeId, supplierId))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 끝난 추천 흐름의 추천안이에요. 새로 추천받아 주세요");
        }
        List<Long> itemIds = itemIdsOf(base);
        if (itemIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "추천안 내용을 읽을 수 없어요. 새로 추천받아 주세요");
        }
        purchasePlanService.context(storeId, supplierId, itemIds);   // 작업이 맥락 조회에서 실패할 상태면 여기서 409
        Map<String, Object> params = Map.of("supplierId", supplierId, "itemIds", itemIds, "baseSuggestionId", suggestionId);
        AgentJobStartService.Started started = agentJobStartService.start(storeId, memberId, AgentJobType.PURCHASE_SUGGEST, key, params, Map.of());
        if (!started.created()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "AI 가 다시 추천하는 중이에요. 끝난 뒤 요청해 주세요");
        }
        return started.job();
    }

    /** 내 매장의 발주 추천안 (다른 매장 403, 없거나 다른 유형 404) */
    private AgentSuggestionResponse purchaseSuggestion(Long memberId, Long storeId, Long suggestionId) {
        AgentSuggestionResponse base = agentSuggestionService.get(memberId, storeId, suggestionId);
        if (base.suggestionType() != SuggestionType.PURCHASE) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "발주 추천안을 찾을 수 없어요");
        }
        return base;
    }

    /**
     * 재생성할 품목. 번호 순 · 중복 없이
     * - 사장님이 고친 버전(OWNER_EDITED): payload items[].itemId. 뺀 품목이 다시 들어오지 않게 한다 (#403 리뷰 2).
     *   evidence 의 needs 는 AI 근거 그대로이고 ownerEdit 는 마지막 수정만 담아서, 여러 번 고친 버전의 뺀 품목을 다 알 수 없다
     * - 그 밖(AI 버전): AI 근거의 needs[].itemId (작업 맥락 품목: AI 가 상품을 못 찾아 뺀 품목도 다시 시도한다), 없으면 payload 품목
     */
    static List<Long> itemIdsOf(AgentSuggestionResponse suggestion) {
        Object needs = suggestion.changeSource() == SuggestionChangeSource.OWNER_EDITED || suggestion.evidence() == null
                ? null : suggestion.evidence().get("needs");
        Object source = needs instanceof List<?> list && !list.isEmpty() ? list : suggestion.payload().get("items");
        if (!(source instanceof List<?> rows)) {
            return List.of();
        }
        return rows.stream()
                .filter(row -> row instanceof Map<?, ?> m && m.get("itemId") instanceof Number)
                .map(row -> ((Number) ((Map<?, ?>) row).get("itemId")).longValue())
                .distinct().sorted().toList();
    }

    /** 제목: "{거래처} 발주 ({첫 품목} 외 N개)" (Python 발주 그래프 build_title 과 같은 모양) */
    private String title(Long storeId, PurchaseSuggestionPayload payload) {
        String supplier = Optional.ofNullable(purchaseSupplierService.getSuppliersByIds(storeId, List.of(payload.supplierId()))
                .get(payload.supplierId())).map(PurchaseSupplierResponse::name).orElse("거래처");
        Long firstId = payload.items().get(0).itemId();
        String first = Optional.ofNullable(inventoryItemService.getItemsByIds(storeId, List.of(firstId)).get(firstId))
                .map(InventoryItemResponse::name).orElse("품목");
        int rest = payload.items().size() - 1;
        String head = shorten(supplier) + " 발주 (" + shorten(first);
        return rest > 0 ? head + " 외 " + rest + "개)" : head + ")";
    }

    private static String shorten(String text) {
        return text.codePointCount(0, text.length()) <= TITLE_NAME_MAX ? text
                : text.substring(0, text.offsetByCodePoints(0, TITLE_NAME_MAX - 1)) + "…";
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }
}
