package com.nansogong.service;

import com.nansogong.dto.PurchaseContextResponse;
import com.nansogong.dto.PurchaseLookupRequest;
import com.nansogong.dto.PurchaseLookupResponse;
import com.nansogong.dto.PurchaseNeedResponse;
import com.nansogong.dto.PurchasePlanRequest;
import com.nansogong.dto.PurchaseSuggestionPayload;
import com.nansogong.dto.PurchaseSupplierResponse;
import com.nansogong.dto.PurchaseValidateResponse;
import com.nansogong.model.InventoryPurchaseConfig;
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
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 발주 제안 작업의 맥락 · 상품 확인 · 계획 검증 · 저장 전 확인 (#305, contracts/purchase-suggest). 에이전트(AgentJobService · 제안 저장)가
 * 작업 행의 매장 · 거래처 · 품목(request_params)으로 부른다. Python 이 보낸 숫자를 믿지 않고 여기서 다시 계산한다 (ai.md 기본 원칙).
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
     * 맥락: 이 작업의 거래처 · 품목별 필요량(맥락 때 다시 계산) · 구매 설정.
     * 거래처가 없어졌거나 온라인으로 확인할 수 없는 단골 가게(MANUAL)로 바뀌었으면 409.
     * 작업 품목 가운데 지금 주 거래처가 이 거래처가 아닌 품목은 뺀다 (남은 품목이 없으면 409). 품목은 이름 순
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PurchaseContextResponse context(Long storeId, Long supplierId, Collection<Long> itemIds) {
        PurchaseSupplierResponse supplier = onlineSupplier(storeId, supplierId);
        List<Long> stillHere = inventoryItemService.defaultSupplierIdsOf(storeId, itemIds).entrySet().stream()
                .filter(entry -> supplierId.equals(entry.getValue()))
                .map(Map.Entry::getKey)
                .toList();
        List<PurchaseNeedResponse> needs = purchaseNeedService.needsOf(storeId, stillHere);
        if (needs.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이 거래처에서 살 품목이 없어요 (주 거래처가 바뀌었거나 사용 중지됐어요)");
        }
        Map<Long, InventoryPurchaseConfig> configs = inventoryItemService.purchaseConfigsOf(storeId, stillHere);
        return new PurchaseContextResponse(LocalDate.now(KST),
                new PurchaseContextResponse.Supplier(supplier.id(), supplier.name(), supplier.orderChannel(), supplier.leadTimeDays()),
                needs.stream().map(need -> PurchaseContextResponse.Item.of(need, configs.get(need.itemId()))).toList());
    }

    /** 상품 확인 (주문 방식대로 조회 → 실행기 결과 모양). 트랜잭션 없이 외부 호출을 한다 */
    public PurchaseLookupResponse lookup(Long jobId, Long storeId, Long supplierId, PurchaseLookupRequest request) {
        PurchaseSupplierResponse supplier = onlineSupplier(storeId, supplierId);
        return purchaseProductLookupService.lookup(jobId, storeId, supplier.orderChannel(), request);
    }

    /**
     * 계획 검증: 맥락을 다시 읽고, 이 작업의 상품 조회 기록 · 같은 거래처 마지막 발주 단가와 대조한다. 저장하지 않는다.
     * 형식 오류는 컨트롤러가 400, 내용 문제는 issues
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PurchaseValidateResponse validate(Long jobId, Long storeId, Long supplierId, Collection<Long> itemIds, PurchasePlanRequest plan) {
        PurchaseContextResponse context = context(storeId, supplierId, itemIds);
        Map<Long, PurchaseContextResponse.Item> items = context.items().stream()
                .collect(Collectors.toMap(PurchaseContextResponse.Item::itemId, Function.identity()));
        Map<Long, BigDecimal> lastPrices = purchaseOrderService.lastUnitPricesOf(storeId, supplierId, items.keySet());
        Function<String, PurchaseProductCheck> checks = productId -> purchaseProductLookupService.lastCheck(jobId, productId);
        return PurchasePlanValidator.validate(new PurchasePlanValidator.Inputs(supplierId, items, lastPrices, checks), plan);
    }

    /**
     * 제안 저장 전 마지막 확인 (에이전트 제안 저장이 부른다). payload 를 다시 검증해 통과해야 하고, 줄 금액 · 총액이 Spring 계산과 같아야 한다.
     * 아니면 400 (검증에 실패한 계획은 승인할 수 있는 제안이 되면 안 된다). 부르는 쪽 트랜잭션에 묶인다
     */
    @Transactional(readOnly = true)
    public void checkSuggestion(Long jobId, Long storeId, Long supplierId, Collection<Long> itemIds, Map<String, Object> payload) {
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
        PurchaseValidateResponse result = validate(jobId, storeId, supplierId, itemIds, parsed.toPlan());
        if (!result.valid()) {
            throw bad("검증을 통과하지 못한 발주 계획은 저장할 수 없습니다: " + result.issues().stream()
                    .map(issue -> issue.code().name()).distinct().collect(Collectors.joining(", ")));
        }
        List<PurchaseValidateResponse.LineCalc> calcs = result.calculated().items();
        for (int i = 0; i < parsed.items().size(); i++) {
            if (parsed.items().get(i).lineAmount().compareTo(calcs.get(i).lineAmount()) != 0) {
                throw bad("줄 금액이 서버 계산과 다릅니다: itemId " + parsed.items().get(i).itemId());
            }
        }
        if (parsed.totalAmount().compareTo(result.calculated().totalAmount()) != 0) {
            throw bad("총액이 서버 계산과 다릅니다");
        }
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
