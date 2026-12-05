package com.nansogong.service;

import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.ApprovalRecord;
import com.nansogong.dto.PurchaseDecisionRequest;
import com.nansogong.dto.PurchaseDecisionResponse;
import com.nansogong.dto.PurchaseOrderResponse;
import com.nansogong.dto.PurchaseSuggestionPayload;
import com.nansogong.dto.PurchaseSupplierResponse;
import com.nansogong.model.ApprovalDecision;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.SuggestionType;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 발주 추천안 승인 · 보류 · 반려 (#400, 구현-3-10 · 3-11 · 6-3 · 6-4, UF-12 5 ~ 6단계). 쿠폰 결정(CouponApprovalService)과 같은 순서다.
 * 한 트랜잭션: 업무 키 잠금 · 결정 가능 확인(에이전트) → 승인이면 거래처 · payload 확인 → 결정 기록 + 승인 범위(에이전트) → 발주(READY_TO_SEND)
 * → 보내기 실행 요청(execution PURCHASE_ORDER_SEND · PENDING, 키 PURCHASE_ORDER_SEND:{업무 키}, #408).
 * - 줄의 도착 예정일이 오늘(KST)보다 앞서면 409 (#403 리뷰 1: 승인 범위 deliverBy 가 이미 지나 P5 에서 반드시 실패한다)
 * - 상품을 확인한 날보다 늦게 승인하면 그만큼 도착 기한을 미룬다 (arrivalIfApprovedOn, #411 리뷰 2): 보내기 직전 대조는 오늘 + 배송 기간으로 도착일을 다시 계산한다
 * - 승인 때 상품을 다시 조회하지 않는다. 가격 · 재고 · 판매자 · 도착일이 바뀐 것은 실제 주문(P5)이 주문 직전에 승인 범위와 대조한다
 * - 필요량이 그사이 바뀌어도 막지 않는다 (사장님이 보고 정한 수량)
 * - 같은 결정을 두 번 보내면(동시 포함) 처음 결과를 돌려준다 (업무 키 잠금 뒤 확인 · purchase_order.workflow_key UNIQUE)
 */
@Service
@RequiredArgsConstructor
public class PurchaseApprovalService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final StoreService storeService;
    private final ApprovalService approvalService;               // 결정 기록은 에이전트 · 승인 쪽 service 로만
    private final PurchaseSupplierService purchaseSupplierService;
    private final PurchaseOrderService purchaseOrderService;
    private final JsonMapper jsonMapper;
    private final Validator validator;

    /** @return 결정 결과와, 이번 요청이 새로 결정했는지 (false = 같은 결정을 다시 보냄) */
    public record Decided(PurchaseDecisionResponse response, boolean created) {}

    @Transactional
    public Decided decide(Long memberId, Long storeId, Long suggestionId, PurchaseDecisionRequest request) {
        storeService.checkOwner(memberId, storeId);
        ApprovalDecision decision = request.decision();
        // 이 트랜잭션에서 제안을 처음 읽는 호출이어야 한다 (잠근 뒤의 상태를 보려고)
        ApprovalService.Decidable target = approvalService.lockForDecision(storeId, suggestionId, SuggestionType.PURCHASE, decision);
        AgentSuggestionResponse suggestion = target.suggestion();
        if (target.repeated() != null) {
            PurchaseOrderResponse order = decision == ApprovalDecision.APPROVED
                    ? purchaseOrderService.findByWorkflowKey(storeId, suggestion.workflowKey()).orElse(null) : null;
            return new Decided(response(suggestionId, target.repeated(), order), false);
        }
        String reason = request.reason() == null || request.reason().isBlank() ? null : request.reason().strip();
        if (decision != ApprovalDecision.APPROVED) {
            return new Decided(response(suggestionId, approvalService.record(storeId, suggestionId, memberId, decision, reason, null), null), true);
        }

        PurchaseSuggestionPayload payload = payloadOf(jsonMapper, validator, suggestion.payload());
        LocalDate today = LocalDate.now(KST);
        if (hasPastArrival(payload, today)) {
            // 도착 예정일(= 승인 범위 deliverBy)이 지난 추천안은 실제 주문(P5)이 반드시 범위 불일치로 실패한다 (상품 재조회는 하지 않는다)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "도착 예정일이 이미 지난 추천안이에요. 다시 추천받아 주세요");
        }
        PurchaseSupplierResponse supplier = purchaseSupplierService.getSuppliersByIds(storeId, List.of(payload.supplierId()))
                .get(payload.supplierId());
        if (supplier == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "추천안의 거래처가 없어졌어요. 새로 추천받아 주세요");
        }
        if (supplier.orderChannel() == PurchaseOrderChannel.MANUAL) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "거래처가 단골 가게(직접 주문)로 바뀌어 승인할 수 없어요. 직접 발주로 등록해 주세요");
        }
        ApprovalRecord record = approvalService.record(storeId, suggestionId, memberId, decision, reason, approvedScope(payload, today));
        List<PurchaseOrderService.ApprovedLine> lines = payload.items().stream()
                .map(l -> new PurchaseOrderService.ApprovedLine(l.itemId(), l.qty(), l.unitsPerOrder(), l.unitPrice(), l.shippingFee(),
                        l.productName(), l.productRef(), l.optionId(), arrivalIfApprovedOn(l, today)))
                .toList();
        PurchaseOrderResponse order = purchaseOrderService.createApproved(storeId, supplier.id(), supplier.orderChannel(),
                record.approvalId(), suggestion.workflowKey(), lines);
        // 승인 = 이 주문을 보내도 된다는 결정 (#408 정할 것 2). 보내기는 PurchaseOrderSendService(API) · 실행기(BROWSER, #408 PR 2)
        approvalService.createPurchaseOrderExecution(storeId, record.approvalId(), order.id(), sendKey(suggestion.workflowKey()),
                sendRequest(order.id(), payload, supplier.orderChannel(), today));
        return new Decided(response(suggestionId, record, order), true);
    }

    /** 보내기 실행 키: 발주 하나에 키 하나 (같은 발주를 두 번 보내지 않는다, #408). 거래처 API 의 Idempotency-Key 로도 쓴다 */
    static String sendKey(String workflowKey) {
        return "PURCHASE_ORDER_SEND:" + workflowKey;
    }

    /**
     * 보내기 실행 요청 (execution.request_body, #408): 보낼 줄 + 보내기 직전에 대조할 승인 범위.
     * { purchaseOrderId, orderMethod, supplierId, items[{ itemId, sku(productRef), optionId, qty, sellerName, unitPrice, shippingFee, deliverBy }], maxTotalAmount }
     */
    static Map<String, Object> sendRequest(Long purchaseOrderId, PurchaseSuggestionPayload payload, PurchaseOrderChannel orderMethod, LocalDate today) {
        List<Map<String, Object>> items = payload.items().stream().map(l -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("itemId", l.itemId());
            item.put("sku", l.productRef());
            item.put("optionId", l.optionId());
            item.put("qty", l.qty());
            item.put("sellerName", l.sellerName());
            item.put("unitPrice", l.unitPrice());
            item.put("shippingFee", l.shippingFee());
            item.put("deliverBy", arrivalIfApprovedOn(l, today).toString());
            return item;
        }).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("purchaseOrderId", purchaseOrderId);
        body.put("orderMethod", orderMethod.name());   // 보내기 작업이 이 값으로 고른다 (발주 표를 직접 읽지 않게)
        body.put("supplierId", payload.supplierId());
        body.put("items", items);
        body.put("maxTotalAmount", payload.totalAmount());
        return body;
    }

    /**
     * 그 줄을 today 에 승인했을 때의 도착 예정일 = max(추천안 도착 예정일, today + 배송 기간). 배송 기간 = 도착 예정일 − 상품을 확인한 날(KST).
     * 예) 월요일 확인 · 배송 1일 → 화요일 도착. 화요일에 승인하면 수요일 (#411 리뷰 2: 그대로 두면 보내기 직전 대조가 늘 "늦은 도착"이다).
     * 가격 · 판매자 · 배송 기간 자체가 바뀐 것은 보내기 직전 대조가 잡는다
     */
    static LocalDate arrivalIfApprovedOn(PurchaseSuggestionPayload.Line line, LocalDate today) {
        LocalDate checkedOn = line.checkedAt().atZoneSameInstant(KST).toLocalDate();
        long leadDays = Math.max(0, java.time.temporal.ChronoUnit.DAYS.between(checkedOn, line.expectedArrival()));
        LocalDate shifted = today.plusDays(leadDays);
        return shifted.isAfter(line.expectedArrival()) ? shifted : line.expectedArrival();
    }

    /** 도착 예정일이 오늘(KST)보다 앞선 줄이 있나. 오늘 도착은 승인한다 */
    static boolean hasPastArrival(PurchaseSuggestionPayload payload, LocalDate today) {
        return payload.items().stream().anyMatch(l -> l.expectedArrival().isBefore(today));
    }

    /**
     * 승인 범위 (approval.approved_scope). 실제 주문(P5)이 주문 직전에 이것과 대조하고, 실행기 PLACE_ORDER 명령을 만드는 재료다 (contracts/executor).
     * PLACE_ORDER 와 칸이 다르다: 상품은 productRef(PLACE_ORDER 는 productId), itemId · unitPrice · supplierId 는 승인 범위에만 있다.
     * deliverBy = 그 줄을 오늘 승인했을 때의 도착 예정일(arrivalIfApprovedOn), maxTotalAmount = 제안 총액 (상품 + 배송비)
     */
    static Map<String, Object> approvedScope(PurchaseSuggestionPayload payload, LocalDate today) {
        List<Map<String, Object>> items = payload.items().stream().map(l -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("itemId", l.itemId());
            item.put("productRef", l.productRef());
            item.put("optionId", l.optionId());
            item.put("sellerName", l.sellerName());
            item.put("qty", l.qty());
            item.put("unitPrice", l.unitPrice());
            item.put("deliverBy", arrivalIfApprovedOn(l, today).toString());
            return item;
        }).toList();
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("supplierId", payload.supplierId());
        scope.put("items", items);
        scope.put("maxTotalAmount", payload.totalAmount());
        return scope;
    }

    /**
     * 제안 payload → 발주 제안 모양 (승인 · 수정이 쓴다). 읽을 수 없거나 형식 규칙에 맞지 않거나(예전 모양 데모 제안 등) 같은 품목이 두 번이면 409.
     * convertValue 는 Bean Validation 을 거치지 않아 직접 확인한다 (쿠폰 #226 리뷰와 같음)
     */
    static PurchaseSuggestionPayload payloadOf(JsonMapper jsonMapper, Validator validator, Map<String, Object> raw) {
        PurchaseSuggestionPayload payload;
        try {
            payload = jsonMapper.convertValue(raw, PurchaseSuggestionPayload.class);
        } catch (RuntimeException e) {
            throw notApprovable();
        }
        if (payload == null || !validator.validate(payload).isEmpty()) {
            throw notApprovable();
        }
        Set<Long> seen = new HashSet<>();
        if (!payload.items().stream().allMatch(l -> seen.add(l.itemId()))) {
            throw notApprovable();
        }
        return payload;
    }

    private static ResponseStatusException notApprovable() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "추천안 내용을 읽을 수 없어요. 새로 추천받아 주세요");
    }

    private static PurchaseDecisionResponse response(Long suggestionId, ApprovalRecord record, PurchaseOrderResponse order) {
        return new PurchaseDecisionResponse(suggestionId, record.decision(), record.decision().suggestionStatus(), record.approvalId(),
                record.reason(), record.decidedAt(), order);
    }
}
