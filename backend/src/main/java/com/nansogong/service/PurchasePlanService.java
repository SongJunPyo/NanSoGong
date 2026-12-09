package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.PurchaseContextResponse;
import com.nansogong.dto.PurchaseLookupRequest;
import com.nansogong.dto.PurchaseLookupResponse;
import com.nansogong.dto.PurchaseNeedResponse;
import com.nansogong.dto.PurchasePlanRequest;
import com.nansogong.dto.PurchaseSuggestionPayload;
import com.nansogong.dto.PurchaseSupplierResponse;
import com.nansogong.dto.PurchaseValidateResponse;
import com.nansogong.model.InventoryPurchaseConfig;
import com.nansogong.model.PurchaseDesignatedOutcome;
import com.nansogong.model.PurchaseOrderChannel;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

/**
 * 발주 제안 작업의 맥락 · 상품 확인 · 계획 검증 · 저장 전 확인 (#305 · #463, contracts/purchase-suggest). 품목 하나 = 작업 하나.
 * 에이전트(AgentJobService · 제안 저장)가 작업 행의 매장 · 주 거래처 · 품목(request_params = { supplierId, itemIds: [itemId] })으로 부른다.
 * Python 이 보낸 숫자를 믿지 않고 여기서 다시 계산한다 (ai.md 기본 원칙).
 * 에이전트 쪽 service 를 부르지 않는다 (제안 저장이 이 클래스를 부르므로, 반대로 부르면 순환한다. 작업 시작은 PurchaseSuggestService).
 */
@Service
@RequiredArgsConstructor
public class PurchasePlanService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final PurchaseSupplierService purchaseSupplierService;
    private final InventoryItemService inventoryItemService;        // 품목 · 재고는 service 로만 부른다
    private final PurchaseNeedService purchaseNeedService;
    private final PurchaseOrderService purchaseOrderService;
    private final PurchaseProductLookupService purchaseProductLookupService;
    private final JsonMapper jsonMapper;
    private final Validator validator;

    /**
     * 맥락: 품목의 주 거래처 · 제휴 쇼핑몰 · 필요량(맥락 때 다시 계산) · 구매 설정.
     * 거래처가 없어졌거나 온라인으로 확인할 수 없는 단골 가게(MANUAL)로 바뀌었으면 409. 품목의 주 거래처가 작업을 시작한 거래처가 아니게 됐거나
     * 품목이 사용 중지됐으면 409 (다시 발주 신청한다)
     * alternatives = "대안 추천 받기" 작업 (#423 · #615): 주 거래처는 단골 가게(MANUAL) · 쇼핑몰 모두 된다. 맥락의 supplier 는 그 주 거래처다.
     * 단골 가게면 찾을 곳은 제휴몰(partnerMalls)뿐이고, 쇼핑몰이면 그 쇼핑몰 + 제휴몰이다
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PurchaseContextResponse context(Long storeId, Long supplierId, Collection<Long> itemIds, boolean alternatives) {
        Long itemId = singleItem(itemIds);
        PurchaseSupplierResponse supplier = alternatives ? alternativesSupplier(storeId, supplierId) : onlineSupplier(storeId, supplierId);
        if (!supplierId.equals(inventoryItemService.defaultSupplierIdsOf(storeId, List.of(itemId)).get(itemId))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "품목의 주 거래처가 바뀌었어요. 다시 발주 신청해 주세요");
        }
        List<PurchaseNeedResponse> needs = purchaseNeedService.needsOf(storeId, List.of(itemId));
        if (needs.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "사용 중지됐거나 없는 품목이에요");
        }
        InventoryPurchaseConfig config = inventoryItemService.purchaseConfigsOf(storeId, List.of(itemId)).get(itemId);
        return new PurchaseContextResponse(LocalDate.now(KST),
                new PurchaseContextResponse.Supplier(supplier.id(), supplier.name(), supplier.orderChannel(), supplier.leadTimeDays()),
                partnerMalls(storeId, supplier), PurchaseContextResponse.Item.of(needs.get(0), config));
    }

    /**
     * 상품 확인 (쇼핑몰의 주문 방식대로 조회 → 실행기 결과 모양). 트랜잭션 없이 외부 호출을 한다.
     * 쇼핑몰: supplierId · mallKey 가 둘 다 없거나 주 거래처 번호면 주 거래처, 맥락의 제휴몰이면 그 쇼핑몰 (등록한 제휴몰은 supplierId · mallKey 어느 쪽이든).
     * 둘 다 있거나 맥락에 없는 쇼핑몰이면 400. 단골 가게 대안 탐색 작업은 제휴몰만 조회한다 (단골 가게는 온라인으로 조회할 수 없어 400)
     */
    public PurchaseLookupResponse lookup(Long jobId, Long storeId, Long supplierId, boolean alternatives, PurchaseLookupRequest request) {
        PurchaseSupplierResponse main = alternatives ? alternativesSupplier(storeId, supplierId) : onlineSupplier(storeId, supplierId);
        if (request.supplierId() != null && request.mallKey() != null) {
            throw bad("supplierId 와 mallKey 중 하나만 보내 주세요");
        }
        if ((request.supplierId() == null && request.mallKey() == null) || supplierId.equals(request.supplierId())) {
            if (main.orderChannel() == PurchaseOrderChannel.MANUAL) {
                throw bad("단골 가게는 온라인으로 조회할 수 없어요. 제휴 쇼핑몰을 정해 주세요");
            }
            return purchaseProductLookupService.lookup(jobId, storeId, PurchaseProductLookupService.shopKey(supplierId, null),
                    main.mallKey(), main.orderChannel(), request);
        }
        // 등록한 제휴몰을 mallKey 로 가리켜도 받는다: 작업을 시작한 뒤 그 제휴몰이 거래처로 등록될 수 있다 (승인이 DISCOVERED 거래처를 만든다)
        PurchaseContextResponse.PartnerMall mall = PurchasePlanValidator.partnerOf(partnerMalls(storeId, main), request.supplierId(), request.mallKey())
                .orElseThrow(() -> bad("이 발주 추천에서 조회할 수 있는 쇼핑몰이 아니에요"));
        // 제휴몰은 쇼핑몰이다: 거래처로 등록했어도 mall_key 가 있는 거래처는 BROWSER 뿐이다 (PurchaseSupplierService.checkMallKey).
        // 조회 기록은 등록 여부와 관계없이 mallKey 로 남긴다 (검증의 PurchasePlanValidator.Inputs.shopOf 와 같은 키)
        return purchaseProductLookupService.lookup(jobId, storeId, PurchaseProductLookupService.shopKey(null, mall.mallKey()),
                mall.mallKey(), PurchaseOrderChannel.BROWSER, request);
    }

    /**
     * 계획 검증: 맥락을 다시 읽고, 이 작업의 상품 조회 기록 · 거래처별 마지막 발주 단가와 대조한다. 저장하지 않는다.
     * 형식 오류(후보의 쇼핑몰이 supplierId · mallKey 중 하나가 아님 포함)는 400, 내용 문제는 issues
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PurchaseValidateResponse validate(Long jobId, Long storeId, Long supplierId, Collection<Long> itemIds, boolean alternatives,
                                             PurchasePlanRequest plan) {
        if (!plan.candidates().stream().allMatch(PurchasePlanRequest.Candidate::hasOneShop)) {
            throw bad("후보의 쇼핑몰은 supplierId 와 mallKey 중 하나만 정해 주세요");
        }
        PurchaseContextResponse context = context(storeId, supplierId, itemIds, alternatives);
        Long itemId = context.item().itemId();
        Set<Long> suppliers = new LinkedHashSet<>();
        suppliers.add(supplierId);
        context.partnerMalls().stream().map(PurchaseContextResponse.PartnerMall::supplierId).filter(Objects::nonNull).forEach(suppliers::add);
        Map<Long, BigDecimal> lastPrices = new HashMap<>();
        for (Long id : suppliers) {
            BigDecimal price = purchaseOrderService.lastUnitPricesOf(storeId, id, List.of(itemId)).get(itemId);
            if (price != null) {
                lastPrices.put(id, price);
            }
        }
        BiFunction<String, String, PurchaseProductCheck> checks = (shop, productId) -> purchaseProductLookupService.lastCheck(jobId, shop, productId);
        return PurchasePlanValidator.validate(
                new PurchasePlanValidator.Inputs(supplierId, context.item(), context.partnerMalls(), lastPrices, checks, alternatives), plan);
    }

    /**
     * 제안 저장 전 마지막 확인 (에이전트 제안 저장이 부른다). payload 를 다시 검증해 계획 전체 문제가 없고 **모든 후보가 통과**해야 하며
     * (Python 은 통과한 후보만 저장한다), 후보마다 줄 금액 · 총액이 Spring 계산과 같아야 한다. 아니면 400 (검증에 실패한 계획은 승인할 수 있는 제안이 되면 안 된다).
     * 부르는 쪽 트랜잭션에 묶인다.
     *
     * "대안 추천 받기" 작업(basePayload 있음, #423 · #615)은 Python 이 대안 후보만 보낸다. 기준 제안의 주 거래처 줄(단골 가게 줄 또는 지정 상품)을
     * C1 으로 앞에 붙이고 대안을 총액 순으로 C2 · C3 를 매긴 새 버전을 만든다.
     *
     * @param basePayload 대안 탐색 작업이면 기준 제안의 payload (최신 · 결정 전인지는 부르는 쪽이 확인했다), 아니면 null
     * @return 저장할 payload: 후보를 Spring 이 계산한 totalAmount 오름차순으로 다시 놓고(같으면 Python 이 보낸 순서) 후보 번호(C1, C2 …)를 붙인 것.
     *         대안 추천 받기면 기준의 주 거래처 줄이 C1
     */
    @Transactional(readOnly = true)
    public Map<String, Object> checkSuggestion(Long jobId, Long storeId, Long supplierId, Collection<Long> itemIds, Map<String, Object> payload,
                                               Map<String, Object> basePayload) {
        boolean alternatives = basePayload != null;
        PurchaseSuggestionPayload parsed;
        try {
            parsed = jsonMapper.convertValue(payload, PurchaseSuggestionPayload.class);
        } catch (RuntimeException e) {
            throw bad("발주 제안 payload 모양이 계약과 다릅니다");
        }
        Set<ConstraintViolation<PurchaseSuggestionPayload>> violations = parsed == null ? Set.of() : validator.validate(parsed);
        if (parsed == null || !violations.isEmpty()) {
            throw bad("발주 제안 payload 값이 올바르지 않습니다: " + violations.stream()
                    .map(v -> v.getPropertyPath().toString()).sorted().collect(Collectors.joining(", ")));
        }
        if (parsed.hasManualLine()) {
            // 단골 가게 줄은 Spring 이 AI 없이 만든다 (#423). AI 작업이 저장하는 후보는 모두 온라인 상품이다
            throw bad("AI 작업은 단골 가게 줄(상품 코드 없는 후보)을 저장할 수 없습니다");
        }
        PurchaseValidateResponse result = validate(jobId, storeId, supplierId, itemIds, alternatives, parsed.toPlan());
        if (!result.issues().isEmpty()) {
            throw bad("검증을 통과하지 못한 발주 계획은 저장할 수 없습니다: " + result.issues().stream()
                    .map(issue -> issue.code().name()).distinct().collect(Collectors.joining(", ")));
        }
        List<PurchaseSuggestionPayload.Candidate> candidates = parsed.candidates();
        for (int i = 0; i < candidates.size(); i++) {
            PurchaseValidateResponse.CandidateResult checked = result.candidates().get(i);
            if (!checked.valid()) {
                throw bad("검증을 통과하지 못한 후보는 저장할 수 없습니다: 후보 " + (i + 1) + " " + checked.issues().stream()
                        .map(issue -> issue.code().name()).distinct().collect(Collectors.joining(", ")));
            }
            if (candidates.get(i).lineAmount().compareTo(checked.calculated().lineAmount()) != 0
                    || candidates.get(i).totalAmount().compareTo(checked.calculated().totalAmount()) != 0) {
                throw bad("후보 " + (i + 1) + " 의 금액이 서버 계산과 다릅니다");
            }
        }
        // 후보의 조회 기록 쇼핑몰 키는 검증과 같은 규칙으로 정한다 (등록한 제휴몰은 supplierId 로 가리켜도 mallKey 기록)
        PurchaseContextResponse context = context(storeId, supplierId, itemIds, alternatives);
        PurchasePlanValidator.Inputs shops = new PurchasePlanValidator.Inputs(supplierId, context.item(), context.partnerMalls(), Map.of(), null, alternatives);
        List<PurchaseSuggestionPayload.Candidate> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator.comparing(PurchaseSuggestionPayload.Candidate::totalAmount));   // 안정 정렬: 같으면 보낸 순서
        PurchaseSuggestionPayload.Candidate baseLine = alternatives ? baseLineOf(basePayload, parsed, supplierId) : null;
        List<PurchaseSuggestionPayload.Candidate> numbered = new ArrayList<>();
        if (baseLine != null) {
            numbered.add(baseLine.withCandidateId("C1"));
        }
        for (PurchaseSuggestionPayload.Candidate c : sorted) {
            numbered.add(new PurchaseSuggestionPayload.Candidate("C" + (numbered.size() + 1), c.supplierId(), c.mallKey(), c.productRef(), c.productName(),
                    c.optionId(), optionNameOf(jobId, shops.shopOf(c.toPlanCandidate()), c), c.sellerName(), c.qty(), c.unitsPerOrder(), c.unitPrice(), c.shippingFee(), c.expectedArrival(),
                    c.checkedAt(), c.alternative(), c.lineAmount(), c.totalAmount()));
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> normalized = jsonMapper.convertValue(
                new PurchaseSuggestionPayload(parsed.itemId(), parsed.designated(), List.copyOf(numbered)), Map.class);
        return normalized;
    }

    /**
     * 후보 옵션의 화면 이름 (주문서 명령 optionName, #408): 이 작업에서 그 쇼핑몰로 조회한 기록의 옵션 중 optionId 가 같은 것.
     * 옵션이 없는 상품이거나 기록에서 못 찾으면 null (저장은 막지 않는다. 주문서를 만들 때 409 로 다시 신청하게 한다)
     */
    private String optionNameOf(Long jobId, String shopKey, PurchaseSuggestionPayload.Candidate c) {
        if (c.optionId() == null) {
            return null;
        }
        PurchaseProductCheck check = purchaseProductLookupService.lastCheck(jobId, shopKey, c.productRef());
        if (check == null || check.product() == null || check.product().options() == null) {
            return null;
        }
        return check.product().options().stream()
                .filter(option -> c.optionId().equals(option.optionId()))
                .map(PurchaseLookupResponse.Option::optionName)
                .findFirst().orElse(null);
    }

    /**
     * 맥락의 제휴 쇼핑몰: 설정 순서대로, 주 거래처와 같은 쇼핑몰(mall_key)은 뺀다. 그 쇼핑몰을 이 매장이 거래처로 등록했으면 supplierId 를 채운다
     * (이름으로 대조하지 않는다)
     */
    private List<PurchaseContextResponse.PartnerMall> partnerMalls(Long storeId, PurchaseSupplierResponse main) {
        List<AppProperties.Purchase.PartnerMall> malls = purchaseSupplierService.partnerMalls().stream()
                .filter(mall -> !mall.key().equals(main.mallKey()))
                .toList();
        Map<String, PurchaseSupplierResponse> registered = purchaseSupplierService.getSuppliersByMallKeys(storeId,
                malls.stream().map(AppProperties.Purchase.PartnerMall::key).toList());
        return malls.stream()
                .map(mall -> new PurchaseContextResponse.PartnerMall(mall.key(), mall.name(),
                        registered.containsKey(mall.key()) ? registered.get(mall.key()).id() : null))
                .toList();
    }

    /** 작업의 품목 하나. 품목 단위 작업(#463) 전에 시작한 여러 품목 작업이면 409 */
    private static Long singleItem(Collection<Long> itemIds) {
        if (itemIds == null || itemIds.size() != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "예전 모양의 발주 추천 작업이에요. 다시 발주 신청해 주세요");
        }
        return itemIds.iterator().next();
    }

    /** 자동 대안 사유: 주 거래처 지정 상품을 쓰지 못한 확인된 결과 (#615 화면 안내) */
    private static final Set<PurchaseDesignatedOutcome> AUTO_ALTERNATIVE_OUTCOMES = EnumSet.of(PurchaseDesignatedOutcome.OUT_OF_STOCK,
            PurchaseDesignatedOutcome.PRODUCT_NOT_FOUND, PurchaseDesignatedOutcome.PRICE_LIMIT_EXCEEDED, PurchaseDesignatedOutcome.ARRIVAL_TOO_LATE);

    /**
     * 자동 대안 제안의 근거 evidence.designatedCheck (#615): 화면이 "설정한 상품 '…'이 품절이라 대안을 찾았어요"를 보여 줄 수 있게,
     * 이 작업의 주 거래처 지정 상품 조회 기록(Spring 이 조회한 값, AI 가 쓴 값이 아니다)을 { productName, price, inStock, expectedArrival, checkedAt } 로 준다.
     * 기록이 없거나 상품을 못 찾았으면 값마다 null. 자동 대안 결과가 아니거나 payload 를 읽을 수 없으면 null (근거를 더하지 않는다)
     */
    public Map<String, Object> designatedCheck(Long jobId, Map<String, Object> payload) {
        PurchaseSuggestionPayload parsed;
        try {
            parsed = jsonMapper.convertValue(payload, PurchaseSuggestionPayload.class);
        } catch (RuntimeException e) {
            return null;
        }
        if (parsed == null || parsed.designated() == null || !AUTO_ALTERNATIVE_OUTCOMES.contains(parsed.designated().outcome())
                || parsed.designated().productRef() == null) {
            return null;
        }
        PurchaseProductCheck check = purchaseProductLookupService.lastCheck(jobId,
                PurchaseProductLookupService.shopKey(parsed.designated().supplierId(), null), parsed.designated().productRef());
        PurchaseLookupResponse.Product product = check == null ? null : check.product();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("productName", product == null ? null : product.name());
        result.put("price", product == null ? null : product.price());
        result.put("inStock", product == null ? null : product.inStock());
        result.put("expectedArrival", product == null || product.expectedDeliveryDate() == null ? null : product.expectedDeliveryDate().toString());
        result.put("checkedAt", check == null || check.finishedAt() == null ? null : check.finishedAt().toString());
        return result;
    }

    /**
     * 대안 추천 받기 기준 제안의 주 거래처 줄 (수량은 사장님이 고친 값 그대로, #423 · #615). 기준이 이 작업과 같은 품목 · 같은 지정 상품 확인 결과이고
     * 대안이 아닌 줄이 정확히 하나여야 한다: 단골 가게면 그 가게의 단골 가게 줄, 쇼핑몰이면 그 거래처의 지정 상품. 아니면 409
     */
    private PurchaseSuggestionPayload.Candidate baseLineOf(Map<String, Object> basePayload, PurchaseSuggestionPayload parsed, Long supplierId) {
        PurchaseSuggestionPayload base;
        try {
            base = jsonMapper.convertValue(basePayload, PurchaseSuggestionPayload.class);
        } catch (RuntimeException e) {
            base = null;
        }
        List<PurchaseSuggestionPayload.Candidate> lines = base == null ? List.of()
                : base.candidates().stream().filter(c -> c.alternative() == null).toList();
        boolean sameBase = base != null && lines.size() == 1 && base.itemId().equals(parsed.itemId())
                && base.designated().equals(parsed.designated()) && supplierId.equals(base.designated().supplierId())
                && supplierId.equals(lines.getFirst().supplierId());
        PurchaseSuggestionPayload.Candidate line = sameBase ? lines.getFirst() : null;
        boolean fits = line != null && (base.designated().outcome() == PurchaseDesignatedOutcome.MANUAL_SUPPLIER
                ? line.isManualLine()
                : base.designated().outcome() == PurchaseDesignatedOutcome.OK && line.productRef().equals(base.designated().productRef()));
        if (!fits) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "대안 탐색 기준이 이 품목의 주 거래처 추천이 아니에요");
        }
        return line;
    }

    /** 대안 추천 받기 작업의 주 거래처: 이 매장의 거래처이고 주문 방식이 있어야 한다 (단골 가게 · 쇼핑몰 모두). 아니면 409 */
    private PurchaseSupplierResponse alternativesSupplier(Long storeId, Long supplierId) {
        PurchaseSupplierResponse supplier = purchaseSupplierService.getSuppliersByIds(storeId, List.of(supplierId)).get(supplierId);
        if (supplier == null || supplier.orderChannel() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "발주 제안 거래처를 찾을 수 없어요");
        }
        return supplier;
    }

    /** 이 매장의 거래처이고 온라인(API · BROWSER)으로 확인할 수 있어야 한다. 아니면 409 */
    private PurchaseSupplierResponse onlineSupplier(Long storeId, Long supplierId) {
        PurchaseSupplierResponse supplier = purchaseSupplierService.getSuppliersByIds(storeId, List.of(supplierId)).get(supplierId);
        if (supplier == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "발주 제안 거래처를 찾을 수 없어요");
        }
        if (supplier.orderChannel() == null || supplier.orderChannel() == PurchaseOrderChannel.MANUAL) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "단골 가게(직접 주문) 거래처는 발주 추천을 만들지 않아요");
        }
        return supplier;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
