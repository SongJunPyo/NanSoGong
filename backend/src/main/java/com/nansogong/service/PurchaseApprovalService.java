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
 * 발주 추천안 승인 · 보류 · 반려 (#400 · #463, 구현-3-10 · 3-11 · 6-3 · 6-4, UF-12 5 ~ 6단계). 쿠폰 결정(CouponApprovalService)과 같은 순서다.
 * 품목 하나 = 추천안 하나이고, 사장님은 후보 하나(candidateId)를 골라 승인한다 → 품목마다 하나만 승인된다 (#452 결정 2).
 * 한 트랜잭션: 업무 키 잠금 · 결정 가능 확인(에이전트) → 승인이면 후보 · 거래처 확인 (등록 안 된 제휴몰이면 DISCOVERED 거래처를 만든다)
 * → 결정 기록 + 승인 범위(에이전트) → 거래처 주문 방식에 따라
 *   - 연동 거래처(API): 발주(READY_TO_SEND, 승인 하나에 발주 하나) → 보내기 실행 요청(execution PURCHASE_ORDER_SEND · PENDING, 키 PURCHASE_ORDER_SEND:{업무 키}, #408)
 *   - 쇼핑몰(BROWSER): 그 쇼핑몰의 주문 대기 발주에 줄 하나 (#464 · #457 결정 6). 실행 요청은 [주문서 만들기](#408)에서 만든다
 *   - 단골 가게 줄(#423): 그 가게의 주문 대기(MANUAL)에 줄 하나. 실행 요청은 없다 (연락 → 결과 입력)
 * - 후보의 도착 예정일이 오늘(KST)보다 앞서면 409 (#403 리뷰 1: 승인 범위 deliverBy 가 이미 지나 P5 에서 반드시 실패한다)
 * - 상품을 확인한 날보다 늦게 승인하면 그만큼 도착 기한을 미룬다 (arrivalIfApprovedOn, #411 리뷰 2): 보내기 직전 대조는 오늘 + 배송 기간으로 도착일을 다시 계산한다
 * - 승인 때 상품을 다시 조회하지 않는다. 가격 · 재고 · 판매자 · 도착일이 바뀐 것은 실제 주문(P5)이 주문 직전에 승인 범위와 대조한다
 * - 필요량이 그사이 바뀌어도 막지 않는다 (사장님이 보고 정한 수량)
 * - 같은 결정을 두 번 보내면(동시 포함) 처음 결과를 돌려준다 (업무 키 잠금 뒤 확인 · purchase_order.workflow_key UNIQUE · 주문 대기 줄 approval_id UNIQUE)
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
        String candidateId = request.candidateId() == null || request.candidateId().isBlank() ? null : request.candidateId().strip();
        if (decision == ApprovalDecision.APPROVED && candidateId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "승인할 후보(candidateId)를 골라 주세요");
        }
        // 이 트랜잭션에서 제안을 처음 읽는 호출이어야 한다 (잠근 뒤의 상태를 보려고)
        ApprovalService.Decidable target = approvalService.lockForDecision(storeId, suggestionId, SuggestionType.PURCHASE, decision);
        AgentSuggestionResponse suggestion = target.suggestion();
        if (target.repeated() != null) {
            // 연동 거래처는 업무 키 발주, 쇼핑몰은 그 승인의 주문 대기 줄이 있는 발주 (#464)
            PurchaseOrderResponse order = decision == ApprovalDecision.APPROVED
                    ? purchaseOrderService.findByWorkflowKey(storeId, suggestion.workflowKey())
                            .or(() -> purchaseOrderService.findByApprovalId(storeId, target.repeated().approvalId())).orElse(null)
                    : null;
            return new Decided(response(suggestionId, target.repeated(), order, false), false);
        }
        String reason = request.reason() == null || request.reason().isBlank() ? null : request.reason().strip();
        if (decision != ApprovalDecision.APPROVED) {
            return new Decided(response(suggestionId, approvalService.record(storeId, suggestionId, memberId, decision, reason, null), null, false), true);
        }

        PurchaseSuggestionPayload payload = payloadOf(jsonMapper, validator, suggestion.payload());
        PurchaseSuggestionPayload.Candidate candidate = payload.candidates().stream()
                .filter(c -> c.candidateId().equals(candidateId)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 추천안에 없는 후보예요: " + candidateId));
        LocalDate today = LocalDate.now(KST);
        if (candidate.isManualLine()) {
            return new Decided(approveManualLine(memberId, storeId, suggestionId, reason, payload.itemId(), candidate, today), true);
        }
        if (candidate.expectedArrival().isBefore(today)) {
            // 도착 예정일(= 승인 범위 deliverBy)이 지난 추천안은 실제 주문(P5)이 반드시 범위 불일치로 실패한다 (상품 재조회는 하지 않는다)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "도착 예정일이 이미 지난 후보예요. 다시 추천받아 주세요");
        }
        PurchaseSupplierResponse supplier;
        boolean supplierCreated = false;
        if (candidate.supplierId() != null) {
            supplier = purchaseSupplierService.getSuppliersByIds(storeId, List.of(candidate.supplierId())).get(candidate.supplierId());
            if (supplier == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "후보의 거래처가 없어졌어요. 새로 추천받아 주세요");
            }
            if (supplier.orderChannel() == PurchaseOrderChannel.MANUAL) {
                // 온라인 상품 후보인데 거래처가 단골 가게로 바뀜. 단골 가게 줄은 위에서 따로 승인한다 (#423)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "거래처가 단골 가게(직접 주문)로 바뀌어 승인할 수 없어요. 새로 발주 신청해 주세요");
            }
        } else {
            // 거래처로 등록하지 않은 제휴몰 후보 → 그 쇼핑몰 거래처를 만든다 (#457 결정 5). 승인이 실패하면 함께 되돌린다
            PurchaseSupplierService.Discovered discovered = purchaseSupplierService.findOrCreateMallSupplier(storeId, candidate.mallKey());
            supplier = discovered.supplier();
            supplierCreated = discovered.created();
        }
        ApprovalRecord record = approvalService.record(storeId, suggestionId, memberId, decision, reason,
                approvedScope(payload.itemId(), candidate, supplier.id(), today));
        PurchaseOrderService.ApprovedLine line = new PurchaseOrderService.ApprovedLine(payload.itemId(), candidate.qty(),
                candidate.unitsPerOrder(), candidate.unitPrice(), candidate.shippingFee(), candidate.productName(), candidate.productRef(),
                candidate.optionId(), candidate.optionName(), arrivalIfApprovedOn(candidate, today));
        if (supplier.orderChannel() == PurchaseOrderChannel.BROWSER) {
            // 쇼핑몰은 쇼핑몰별 주문 대기에 모은다 (#464 · #457 결정 6). 보내기 실행 요청은 [주문서 만들기](#408)에서 만든다
            PurchaseOrderResponse queue = purchaseOrderService.addToQueue(storeId, supplier.id(), PurchaseOrderChannel.BROWSER, record.approvalId(), line);
            return new Decided(response(suggestionId, record, queue, supplierCreated), true);
        }
        List<PurchaseOrderService.ApprovedLine> lines = List.of(line);
        PurchaseOrderResponse order = purchaseOrderService.createApproved(storeId, supplier.id(), supplier.orderChannel(),
                record.approvalId(), suggestion.workflowKey(), lines);
        // 승인 = 이 주문을 보내도 된다는 결정 (#408 정할 것 2). 보내기는 PurchaseOrderSendService(API) · 실행기(BROWSER, #408 PR 2)
        approvalService.createPurchaseOrderExecution(storeId, record.approvalId(), order.id(), sendKey(suggestion.workflowKey()),
                sendRequest(order.id(), payload.itemId(), candidate, supplier.id(), supplier.orderChannel(), today));
        return new Decided(response(suggestionId, record, order, supplierCreated), true);
    }

    /**
     * 단골 가게 줄 승인 (#423): 그 가게의 주문 대기(READY_TO_SEND · MANUAL)에 줄 하나로 더한다. 실행(execution)은 만들지 않는다
     * (사장님이 가게에 연락해 주문한 뒤 결과를 입력한다). 상품을 확인하지 않았으므로 도착 기한 · 상품 대조는 없다.
     * - 후보 거래처가 그대로 있고 단골 가게(MANUAL)여야 한다 (409)
     * - 승인 범위: items[{ itemId, productRef null, optionId null, optionName null, sellerName null, qty, unitPrice(예상, 없으면 null), deliverBy null }],
     *   maxTotalAmount = 예상 총액(없으면 null). 실제 주문 수량 · 금액은 결과 입력이 따로 남기고 승인 범위는 고치지 않는다
     * - 주문 대기 줄의 도착 예정일 = 오늘 + 거래처 배송 기간 (모르면 null)
     */
    private PurchaseDecisionResponse approveManualLine(Long memberId, Long storeId, Long suggestionId, String reason, Long itemId,
                                                       PurchaseSuggestionPayload.Candidate candidate, LocalDate today) {
        PurchaseSupplierResponse supplier = purchaseSupplierService.getSuppliersByIds(storeId, List.of(candidate.supplierId())).get(candidate.supplierId());
        if (supplier == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "단골 가게가 없어졌어요. 새로 발주 신청해 주세요");
        }
        if (supplier.orderChannel() != PurchaseOrderChannel.MANUAL) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "거래처가 단골 가게가 아니게 됐어요. 새로 발주 신청해 주세요");
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("itemId", itemId);
        item.put("productRef", null);
        item.put("optionId", null);
        item.put("optionName", null);
        item.put("sellerName", null);
        item.put("qty", candidate.qty());
        item.put("unitPrice", candidate.unitPrice());
        item.put("deliverBy", null);
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("supplierId", supplier.id());
        scope.put("mallKey", null);
        scope.put("candidateId", candidate.candidateId());
        scope.put("items", List.of(item));
        scope.put("maxTotalAmount", candidate.totalAmount());
        ApprovalRecord record = approvalService.record(storeId, suggestionId, memberId, ApprovalDecision.APPROVED, reason, scope);
        LocalDate arrival = supplier.leadTimeDays() == null ? null : today.plusDays(supplier.leadTimeDays());
        PurchaseOrderService.ApprovedLine line = new PurchaseOrderService.ApprovedLine(itemId, candidate.qty(), candidate.unitsPerOrder(),
                candidate.unitPrice(), null, candidate.productName(), null, null, null, arrival);
        PurchaseOrderResponse queue = purchaseOrderService.addToQueue(storeId, supplier.id(), PurchaseOrderChannel.MANUAL, record.approvalId(), line);
        return response(suggestionId, record, queue, false);
    }

    /** 보내기 실행 키: 발주 하나에 키 하나 (같은 발주를 두 번 보내지 않는다, #408). 거래처 API 의 Idempotency-Key 로도 쓴다 */
    static String sendKey(String workflowKey) {
        return "PURCHASE_ORDER_SEND:" + workflowKey;
    }

    /**
     * 보내기 실행 요청 (execution.request_body, #408): 보낼 줄 + 보내기 직전에 대조할 승인 범위. 품목 하나라 줄도 하나다.
     * { purchaseOrderId, orderMethod, supplierId, items[{ itemId, sku(productRef), optionId, qty, sellerName, unitPrice, shippingFee, deliverBy }], maxTotalAmount }
     */
    static Map<String, Object> sendRequest(Long purchaseOrderId, Long itemId, PurchaseSuggestionPayload.Candidate c, Long supplierId,
                                           PurchaseOrderChannel orderMethod, LocalDate today) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("itemId", itemId);
        item.put("sku", c.productRef());
        item.put("optionId", c.optionId());
        item.put("qty", c.qty());
        item.put("sellerName", c.sellerName());
        item.put("unitPrice", c.unitPrice());
        item.put("shippingFee", c.shippingFee());
        item.put("deliverBy", arrivalIfApprovedOn(c, today).toString());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("purchaseOrderId", purchaseOrderId);
        body.put("orderMethod", orderMethod.name());   // 보내기 작업이 이 값으로 고른다 (발주 표를 직접 읽지 않게)
        body.put("supplierId", supplierId);
        body.put("items", List.of(item));
        body.put("maxTotalAmount", c.totalAmount());
        return body;
    }

    /**
     * 그 후보를 today 에 승인했을 때의 도착 예정일 = max(추천안 도착 예정일, today + 배송 기간). 배송 기간 = 도착 예정일 − 상품을 확인한 날(KST).
     * 예) 월요일 확인 · 배송 1일 → 화요일 도착. 화요일에 승인하면 수요일 (#411 리뷰 2: 그대로 두면 보내기 직전 대조가 늘 "늦은 도착"이다).
     * 가격 · 판매자 · 배송 기간 자체가 바뀐 것은 보내기 직전 대조가 잡는다
     */
    static LocalDate arrivalIfApprovedOn(PurchaseSuggestionPayload.Candidate c, LocalDate today) {
        LocalDate checkedOn = c.checkedAt().atZoneSameInstant(KST).toLocalDate();
        long leadDays = Math.max(0, java.time.temporal.ChronoUnit.DAYS.between(checkedOn, c.expectedArrival()));
        LocalDate shifted = today.plusDays(leadDays);
        return shifted.isAfter(c.expectedArrival()) ? shifted : c.expectedArrival();
    }

    /**
     * 승인 범위 (approval.approved_scope) = 고른 후보 하나. 실제 주문(P5)이 주문 직전에 이것과 대조하고, 실행기 명령을 만드는 재료다 (contracts/executor).
     * { supplierId(실제 주문할 거래처, 제휴몰이면 만든 거래처), mallKey(제휴몰 후보면 키, 아니면 null), candidateId,
     *   items[{ itemId, productRef, optionId, optionName, sellerName, qty, unitPrice, deliverBy }], maxTotalAmount(= 후보 totalAmount, 상품 + 배송비) }.
     * items 를 목록으로 두는 것은 여러 품목을 한 주문에 모으는 주문 대기(#457 결정 6)와 보내기(#408)가 같은 모양을 쓰게 하려는 것이다
     */
    static Map<String, Object> approvedScope(Long itemId, PurchaseSuggestionPayload.Candidate c, Long supplierId, LocalDate today) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("itemId", itemId);
        item.put("productRef", c.productRef());
        item.put("optionId", c.optionId());
        item.put("optionName", c.optionName());   // 주문서 명령 optionName (#408)
        item.put("sellerName", c.sellerName());
        item.put("qty", c.qty());
        item.put("unitPrice", c.unitPrice());
        item.put("deliverBy", arrivalIfApprovedOn(c, today).toString());
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("supplierId", supplierId);
        scope.put("mallKey", c.mallKey());
        scope.put("candidateId", c.candidateId());
        scope.put("items", List.of(item));
        scope.put("maxTotalAmount", c.totalAmount());
        return scope;
    }

    /**
     * 제안 payload → 발주 제안 모양 (승인 · 수정 · 재생성이 쓴다). 읽을 수 없거나 형식 규칙에 맞지 않거나(거래처 단위였던 예전 제안 등),
     * 후보 번호가 없거나 겹치거나, 후보의 쇼핑몰이 supplierId · mallKey 중 하나로 정해지지 않으면 409.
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
        Set<String> seen = new HashSet<>();
        boolean wellFormed = payload.candidates().stream()
                .allMatch(c -> c.candidateId() != null && seen.add(c.candidateId()) && c.toPlanCandidate().hasOneShop());
        if (!wellFormed) {
            throw notApprovable();
        }
        return payload;
    }

    private static ResponseStatusException notApprovable() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "추천안 내용을 읽을 수 없어요. 새로 추천받아 주세요");
    }

    private static PurchaseDecisionResponse response(Long suggestionId, ApprovalRecord record, PurchaseOrderResponse order,
                                                     boolean supplierCreated) {
        return new PurchaseDecisionResponse(suggestionId, record.decision(), record.decision().suggestionStatus(), record.approvalId(),
                record.reason(), record.decidedAt(), order, supplierCreated);
    }
}
