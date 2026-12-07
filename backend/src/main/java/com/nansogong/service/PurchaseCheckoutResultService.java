package com.nansogong.service;

import com.nansogong.dto.PurchaseCheckoutExecution;
import com.nansogong.dto.PurchaseCommandTokenClaims;
import com.nansogong.dto.PurchaseSuggestStartRequest;
import com.nansogong.exception.ExecutorResultException;
import com.nansogong.model.ExecutionStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 실행기 결과 받기 · 반영 (#408, contracts/executor 주고받기 "결과 보고", 설계 6-7).
 * 실행 행을 잠근 뒤 명령 기록에 결과를 남기고, 같은 트랜잭션에서 발주를 바꾼다 (잠금 순서 실행 → 발주).
 * 새 제안 시작 · 쇼핑몰 연결 만료 표시 · AI 작업 닫기는 커밋 뒤에 한다 (실패해도 결과 반영을 되돌리지 않는다).
 */
@Slf4j
@Service
public class PurchaseCheckoutResultService {

    private static final Set<String> STATUSES = Set.of("SUCCEEDED", "NEEDS_AUTH", "FAILED");
    private static final Set<String> AUTH_CODES = Set.of("AUTH_REQUIRED", "SESSION_EXPIRED");
    /** 주문서 만료 뒤 마지막 결제 확인을 주문 내역을 읽지 못해 실패했을 때 다시 해 보는 횟수 (리뷰 3: 결제됐는데 되돌리면 이중 결제) */
    static final int FINAL_CHECK_ATTEMPTS = 3;

    private final ApprovalService approvalService;
    private final PurchaseOrderService purchaseOrderService;
    private final PurchaseCommandTokenService commandTokens;
    private final PurchaseSuggestService purchaseSuggestService;
    private final IntegrationMallConnectService mallConnectService;     // 쇼핑몰 연결은 연동 쪽 service 로만
    private final AgentJobService agentJobService;                      // AI 작업은 에이전트 쪽 service 로만
    private final JsonMapper json;
    private final com.nansogong.common.AppProperties props;
    private final TransactionTemplate tx;

    public PurchaseCheckoutResultService(ApprovalService approvalService, PurchaseOrderService purchaseOrderService,
                                         PurchaseCommandTokenService commandTokens, PurchaseSuggestService purchaseSuggestService,
                                         IntegrationMallConnectService mallConnectService, AgentJobService agentJobService, JsonMapper json,
                                         com.nansogong.common.AppProperties props, PlatformTransactionManager transactionManager) {
        this.approvalService = approvalService;
        this.purchaseOrderService = purchaseOrderService;
        this.commandTokens = commandTokens;
        this.purchaseSuggestService = purchaseSuggestService;
        this.mallConnectService = mallConnectService;
        this.agentJobService = agentJobService;
        this.json = json;
        this.props = props;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** 실행기 결과 한 건 (계약 결과 그대로) */
    record Result(UUID commandId, String type, String status, String errorCode, Instant finishedAt, Map<String, Object> data) {
        Map<String, Object> asMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("status", status);
            map.put("errorCode", errorCode);
            map.put("finishedAt", PurchaseCheckoutCommands.time(finishedAt));
            map.put("data", data);
            return map;
        }
    }

    /**
     * 결과에 따라 할 일. 발주 쪽(applyToOrder)은 같은 트랜잭션에서, 나머지(runAfter)는 커밋 뒤에.
     * @param paid          결제 확인된 주문 (LIST_ORDERS)
     * @param reopenExpired 주문서 만료 뒤 마지막 확인에서 결제가 없음 → 주문 대기로 되돌림
     */
    private record After(List<Long> resuggestItemIds, Instant expireConnectionBefore, String mallKey, Long memberId,
                         Boolean closeJobSucceeded, String closeJobErrorCode, PurchaseCheckoutCommands.PaidOrder paid, boolean reopenExpired) {
        static final After NONE = new After(List.of(), null, null, null, null, null, null, false);

        After(List<Long> resuggestItemIds, Instant expireConnectionBefore, String mallKey, Long memberId, Boolean closeJobSucceeded,
              String closeJobErrorCode) {
            this(resuggestItemIds, expireConnectionBefore, mallKey, memberId, closeJobSucceeded, closeJobErrorCode, null, false);
        }
    }

    /**
     * 결과를 받는다. 같은 결과 재전송은 그대로 200, 다른 결과는 409 RESULT_CONFLICT, 모양 · 명령 불일치는 400 VALIDATION_ERROR.
     * 결과를 남기면 명령에 "결과 받음"을 표시한다 (그 뒤 mall-session 409 COMMAND_FINISHED).
     */
    public void accept(PurchaseCommandTokenClaims claims, Map<String, Object> body) {
        Result result = parse(claims, body);
        if (claims.executionId() == null) {
            throw ExecutorResultException.invalid("이 명령의 결과를 받을 주문서 실행이 없어요");
        }
        After after = tx.execute(s -> record(claims, result));
        commandTokens.markFinished(claims.commandId());
        runAfter(claims, after);
    }

    /** 30초 작업: 결과 없이 토큰까지 끝난 명령을 FAILED · EXPIRED 로 기록한다 (실행기 결과와 같은 처리) */
    void expireCommand(PurchaseCommandTokenClaims claims, Instant now) {
        Result result = new Result(claims.commandId(), claims.commandType(), "FAILED", "EXPIRED", now, null);
        After after = tx.execute(s -> record(claims, result));
        commandTokens.markFinished(claims.commandId());
        runAfter(claims, after);
    }

    private After record(PurchaseCommandTokenClaims claims, Result result) {
        After[] after = {After.NONE};
        Instant now = Instant.now();
        PurchaseCheckoutExecution[] before = {null};
        approvalService.updatePurchaseCheckout(claims.executionId(), current -> {
            before[0] = current;
            Map<String, Object> entry = PurchaseCheckoutCommands.findCommand(current.runtimeContext(), result.commandId());
            if (entry == null || !Objects.equals(entry.get("type"), result.type())) {
                throw ExecutorResultException.invalid("이 실행의 명령이 아니에요");
            }
            if (entry.get("result") != null) {
                if (sameResult(entry.get("result"), result.asMap())) {
                    return null;
                }
                throw ExecutorResultException.conflict();
            }
            Map<String, Object> context = PurchaseCheckoutCommands.updateCommand(current.runtimeContext(), result.commandId(),
                    Map.of("result", result.asMap(), "resultAt", PurchaseCheckoutCommands.time(now)));
            if ("CREATE_CHECKOUT".equals(result.type())) {
                return createCheckoutOutcome(current, entry, result, context, after);
            }
            return listOrdersOutcome(current, result, context, after);
        });
        PurchaseCheckoutExecution execution = before[0];
        if (execution != null) {
            applyToOrder(execution, after[0], result, now);
        }
        return after[0];
    }

    @SuppressWarnings("unchecked")
    private ApprovalService.CheckoutChange createCheckoutOutcome(PurchaseCheckoutExecution current, Map<String, Object> entry, Result result,
                                                                 Map<String, Object> context, After[] after) {
        Long memberId = memberOf(current);
        String mallKey = current.requestBody() == null ? null : (String) current.requestBody().get("mallKey");
        if (current.status() != ExecutionStatus.RUNNING) {
            // 이미 끝난 주문서 실행(되돌림 등)에 늦게 온 결과: 기록만 하고 상태는 바꾸지 않는다
            return new ApprovalService.CheckoutChange(context, null, null, null, null);
        }
        if ("SUCCEEDED".equals(result.status())) {
            Map<String, Object> payload = (Map<String, Object>) ((Map<String, Object>) entry.get("command")).get("payload");
            var mismatch = PurchaseCheckoutCommands.checkCheckout(payload, result.data(), mallBaseUrl(mallKey));
            if (mismatch.isEmpty()) {
                after[0] = new After(excludedItemIds(current, result.data()), null, mallKey, memberId, true, null);
                Map<String, Object> awaiting = PurchaseCheckoutCommands.withPayment(context, Map.of("state", "AWAITING"));
                return new ApprovalService.CheckoutChange(awaiting, ExecutionStatus.SUCCEEDED, result.data(),
                        (String) result.data().get("checkoutId"), null, true);
            }
            log.warn("주문서가 Spring 대조를 통과하지 못함 executionId={} 이유={}", current.executionId(), mismatch.get());
            after[0] = new After(allItemIds(current), null, mallKey, memberId, false, "SCOPE_MISMATCH");
            return new ApprovalService.CheckoutChange(context, ExecutionStatus.FAILED, null, null, PurchaseCheckoutCommands.failureMessage("SCOPE_MISMATCH"));
        }
        if ("NEEDS_AUTH".equals(result.status())) {
            // 명령 issuedAt 은 초 단위로 잘려 있다 → 1초를 더해 그 명령을 만들 때 쓰던 연결까지 만료로 본다 (그 뒤 다시 연결한 것은 그대로)
            Instant issuedAt = PurchaseCheckoutCommands.instant(entry.get("issuedAt")).plusSeconds(1);
            after[0] = new After(List.of(), issuedAt, mallKey, memberId, false, result.errorCode());
            return new ApprovalService.CheckoutChange(context, ExecutionStatus.FAILED, null, null, PurchaseCheckoutCommands.failureMessage(result.errorCode()));
        }
        if ("SCOPE_MISMATCH".equals(result.errorCode())) {
            after[0] = new After(allItemIds(current), null, mallKey, memberId, false, "SCOPE_MISMATCH");
        } else {
            after[0] = new After(List.of(), null, mallKey, memberId, false, result.errorCode());
        }
        return new ApprovalService.CheckoutChange(context, ExecutionStatus.FAILED, null, null, PurchaseCheckoutCommands.failureMessage(result.errorCode()));
    }

    /**
     * LIST_ORDERS 결과 (결제 확인): 주문서 번호가 같고 결제된 주문이면 PAID. 로그인 필요면 연결 만료 표시 · 재연결 안내.
     * 주문서 만료 뒤 마지막 확인(finalCheck)인데 결제가 확인되지 않으면 주문 대기로 되돌린다 (payment.state = EXPIRED)
     */
    private ApprovalService.CheckoutChange listOrdersOutcome(PurchaseCheckoutExecution current, Result result, Map<String, Object> context, After[] after) {
        Map<String, Object> payment = PurchaseCheckoutCommands.payment(current.runtimeContext());
        if (payment == null || !"AWAITING".equals(payment.get("state"))) {
            return new ApprovalService.CheckoutChange(context, null, null, null, null);   // 이미 결제 확인 · 되돌림: 기록만
        }
        boolean finalCheck = Boolean.TRUE.equals(payment.get("finalCheck"));
        String checkoutId = current.resultSummary() == null ? null : (String) current.resultSummary().get("checkoutId");
        String mallKey = current.requestBody() == null ? null : (String) current.requestBody().get("mallKey");
        String checkedAt = PurchaseCheckoutCommands.time(Instant.now());
        var paid = "SUCCEEDED".equals(result.status()) ? PurchaseCheckoutCommands.paidOrder(result.data(), checkoutId) : java.util.Optional.<PurchaseCheckoutCommands.PaidOrder>empty();
        if (paid.isPresent()) {
            after[0] = new After(List.of(), null, mallKey, memberOf(current), null, null, paid.get(), false);
            return new ApprovalService.CheckoutChange(PurchaseCheckoutCommands.withPayment(context, Map.of("state", "PAID", "lastCheckedAt", checkedAt)),
                    null, null, null, null, true);
        }
        Instant expireBefore = "NEEDS_AUTH".equals(result.status()) ? Instant.now() : null;
        if (finalCheck) {
            // 주문 내역을 읽었는데 그 결제가 없을 때만 바로 되돌린다. 읽지 못했으면(조회 오류 · 로그인 필요 · 명령 만료) 결제됐을 수 있어
            // FINAL_CHECK_ATTEMPTS 번까지 다시 확인한다 (되돌린 뒤 다시 [주문서 만들기]를 누르면 두 번 결제될 수 있다)
            int failures = PurchaseCheckoutCommands.finalCheckFailures(payment) + ("SUCCEEDED".equals(result.status()) ? 0 : 1);
            if ("SUCCEEDED".equals(result.status()) || failures >= FINAL_CHECK_ATTEMPTS) {
                after[0] = new After(List.of(), expireBefore, mallKey, memberOf(current), null, null, null, true);
                return new ApprovalService.CheckoutChange(PurchaseCheckoutCommands.withPayment(context,
                        Map.of("state", "EXPIRED", "lastCheckedAt", checkedAt, "finalCheckFailures", failures)), null, null, null, null);
            }
            if (expireBefore != null) {
                after[0] = new After(List.of(), expireBefore, mallKey, memberOf(current), null, null);
            }
            return new ApprovalService.CheckoutChange(PurchaseCheckoutCommands.withPayment(context,
                    Map.of("lastCheckedAt", checkedAt, "finalCheckFailures", failures)), null, null, null,
                    expireBefore != null ? "쇼핑몰 연결이 끊겼어요. 다시 연결하면 결제를 확인해요" : null);
        }
        if (expireBefore != null) {
            after[0] = new After(List.of(), expireBefore, mallKey, memberOf(current), null, null);
            return new ApprovalService.CheckoutChange(PurchaseCheckoutCommands.withPayment(context, Map.of("lastCheckedAt", checkedAt)),
                    null, null, null, "쇼핑몰 연결이 끊겼어요. 다시 연결하면 결제를 확인해요");
        }
        return new ApprovalService.CheckoutChange(PurchaseCheckoutCommands.withPayment(context, Map.of("lastCheckedAt", checkedAt)), null, null, null, null);
    }

    /** 같은 트랜잭션에서 발주를 바꾼다 (실행 잠금 뒤 발주 잠금) */
    private void applyToOrder(PurchaseCheckoutExecution execution, After after, Result result, Instant now) {
        Long storeId = execution.storeId();
        Long orderId = execution.purchaseOrderId();
        if ("LIST_ORDERS".equals(result.type())) {
            if (after.paid() != null) {
                purchaseOrderService.markCheckoutPaid(storeId, orderId, java.math.BigDecimal.valueOf(after.paid().paidAmount()), result.finishedAt(),
                        after.paid().orderNo(), after.paid().orderedAt());
            } else if (after.reopenExpired()) {
                purchaseOrderService.reopenQueue(storeId, orderId, "결제 없이 주문서가 만료됨", now);
            }
            return;
        }
        if (after == After.NONE || execution.status() != ExecutionStatus.RUNNING) {
            return;
        }
        if (Boolean.TRUE.equals(after.closeJobSucceeded())) {
            List<Long> lines = excludedLineIds(execution, result.data());
            if (!lines.isEmpty()) {
                purchaseOrderService.closeExcludedLines(storeId, orderId, lines, PurchaseOrderService.CHECKOUT_EXCLUDED_REASON, now);
            }
        } else if ("SCOPE_MISMATCH".equals(after.closeJobErrorCode())) {
            purchaseOrderService.cancelCheckout(storeId, orderId, "주문서가 승인 범위와 다름", now);
        } else {
            purchaseOrderService.reopenQueue(storeId, orderId, "주문서를 만들지 못함 (" + after.closeJobErrorCode() + ")", now);
        }
    }

    private void runAfter(PurchaseCommandTokenClaims claims, After after) {
        if (after == null || after == After.NONE) {
            return;
        }
        if (after.expireConnectionBefore() != null && after.mallKey() != null) {
            mallConnectService.markExpired(claims.storeId(), after.mallKey(), after.expireConnectionBefore());
        }
        if (after.closeJobSucceeded() != null) {
            agentJobService.closePurchaseExecute(claims.storeId(), claims.commandId(), after.closeJobSucceeded(), after.closeJobErrorCode(), Instant.now());
        }
        if (!after.resuggestItemIds().isEmpty() && after.memberId() != null) {
            try {
                purchaseSuggestService.start(after.memberId(), claims.storeId(), new PurchaseSuggestStartRequest(after.resuggestItemIds()));
            } catch (RuntimeException e) {
                log.warn("주문서 뒤 새 발주 제안을 시작하지 못함 storeId={} items={} ({})", claims.storeId(), after.resuggestItemIds(), e.getMessage());
            }
        }
    }

    /** 그 제휴몰의 사장님 브라우저용 주소 (주문서 링크 출처 확인). 모르면 null → 링크를 받지 않는다 */
    private String mallBaseUrl(String mallKey) {
        return props.purchase().partnerMalls().stream().filter(m -> m.key().equals(mallKey)).map(com.nansogong.common.AppProperties.Purchase.PartnerMall::baseUrl)
                .findFirst().orElse(null);
    }

    // ---- 모양 확인 ----

    private static Result parse(PurchaseCommandTokenClaims claims, Map<String, Object> body) {
        if (body == null) {
            throw ExecutorResultException.invalid("결과 본문이 없어요");
        }
        if (!claims.commandId().toString().equals(body.get("commandId"))) {
            throw ExecutorResultException.invalid("commandId 가 명령과 달라요");
        }
        if (!(body.get("storeId") instanceof Number store) || store instanceof Double || store instanceof Float || store.longValue() != claims.storeId()) {
            throw ExecutorResultException.invalid("storeId 가 명령과 달라요");
        }
        if (!Objects.equals(claims.commandType(), body.get("type"))) {
            throw ExecutorResultException.invalid("type 이 명령과 달라요");
        }
        if (!(body.get("status") instanceof String status) || !STATUSES.contains(status)) {
            throw ExecutorResultException.invalid("status 가 계약과 달라요");
        }
        Object errorCode = body.get("errorCode");
        Object data = body.get("data");
        switch (status) {
            case "SUCCEEDED" -> {
                if (errorCode != null || !(data instanceof Map<?, ?>)) {
                    throw ExecutorResultException.invalid("성공 결과에는 data 가 있고 errorCode 가 없어야 해요");
                }
            }
            case "NEEDS_AUTH" -> {
                if (!(errorCode instanceof String code) || !AUTH_CODES.contains(code) || data != null) {
                    throw ExecutorResultException.invalid("로그인 필요 결과의 errorCode 가 계약과 달라요");
                }
            }
            default -> {
                if (!(errorCode instanceof String code) || code.isBlank() || data != null) {
                    throw ExecutorResultException.invalid("실패 결과에는 errorCode 가 있고 data 가 없어야 해요");
                }
            }
        }
        Instant finishedAt;
        try {
            finishedAt = OffsetDateTime.parse(String.valueOf(body.get("finishedAt"))).toInstant();
        } catch (DateTimeParseException e) {
            throw ExecutorResultException.invalid("finishedAt 이 시각이 아니에요");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> dataMap = (Map<String, Object>) data;
        if ("SUCCEEDED".equals(status)) {
            if ("CREATE_CHECKOUT".equals(claims.commandType())) {
                checkCheckoutShape(dataMap);
            } else if ("LIST_ORDERS".equals(claims.commandType())) {
                checkOrdersShape(dataMap);
            }
        }
        return new Result(claims.commandId(), claims.commandType(), status, (String) errorCode, finishedAt, dataMap);
    }

    /** 주문서 data 모양 (contracts/executor "data 모양"): 다르면 400 — 저장하면 결제 확인 · 화면이 멈추거나 깨진다 */
    private static void checkCheckoutShape(Map<String, Object> data) {
        if (!(data.get("checkoutId") instanceof String id) || id.isBlank() || id.length() > 100) {
            throw ExecutorResultException.invalid("checkoutId 가 문자열이 아니에요");
        }
        if (!(data.get("checkoutUrl") instanceof String url) || url.isBlank() || url.length() > 2000) {
            throw ExecutorResultException.invalid("checkoutUrl 이 문자열이 아니에요");
        }
        try {
            OffsetDateTime.parse(String.valueOf(data.get("checkoutExpiresAt")));
        } catch (DateTimeParseException e) {
            throw ExecutorResultException.invalid("checkoutExpiresAt 이 시각이 아니에요");
        }
        if (!integral(data.get("totalAmount")) || !integral(data.get("shippingFee"))) {
            throw ExecutorResultException.invalid("totalAmount · shippingFee 는 0 이상 정수예요");
        }
        if (!(data.get("items") instanceof List<?> items) || items.isEmpty()) {
            throw ExecutorResultException.invalid("items 가 비었어요");
        }
        for (Object o : items) {
            if (!(o instanceof Map<?, ?> item) || !(item.get("productId") instanceof String) || !integral(item.get("qty"))
                    || !("INCLUDED".equals(item.get("status")) || "EXCLUDED".equals(item.get("status")))) {
                throw ExecutorResultException.invalid("items 줄 모양이 계약과 달라요");
            }
        }
    }

    /** 주문 내역 data 모양: orders 는 객체 목록 */
    private static void checkOrdersShape(Map<String, Object> data) {
        if (!(data.get("orders") instanceof List<?> orders) || orders.stream().anyMatch(o -> !(o instanceof Map<?, ?>))) {
            throw ExecutorResultException.invalid("orders 모양이 계약과 달라요");
        }
    }

    /** JSON 정수(0 이상)만 받는다 (계약: 수량 · 금액은 JSON 정수) */
    private static boolean integral(Object value) {
        return (value instanceof Integer || value instanceof Long || value instanceof java.math.BigInteger) && ((Number) value).longValue() >= 0;
    }

    private boolean sameResult(Object saved, Map<String, Object> incoming) {
        @SuppressWarnings("unchecked")
        Map<String, Object> s = (Map<String, Object>) saved;
        return Objects.equals(s.get("status"), incoming.get("status"))
                && Objects.equals(s.get("errorCode"), incoming.get("errorCode"))
                && tree(s.get("data")).equals(tree(incoming.get("data")));
    }

    /** JSON 트리로 비교한다 (JSONB 는 키 순서를 바꾸므로 문자열로 비교하지 않는다. 객체 비교는 순서와 상관없다) */
    private tools.jackson.databind.JsonNode tree(Object value) {
        return json.readTree(json.writeValueAsString(value));
    }

    // ---- 품목 · 줄 ----

    private static Long memberOf(PurchaseCheckoutExecution execution) {
        return execution.requestBody() != null && execution.requestBody().get("memberId") instanceof Number n ? n.longValue() : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> requestItems(PurchaseCheckoutExecution execution) {
        return execution.requestBody() != null && execution.requestBody().get("items") instanceof List<?> items
                ? (List<Map<String, Object>>) items : List.of();
    }

    @SuppressWarnings("unchecked")
    private static Set<String> excludedKeys(Map<String, Object> data) {
        Set<String> keys = new LinkedHashSet<>();
        if (data != null && data.get("items") instanceof List<?> items) {
            for (Object o : items) {
                Map<String, Object> item = (Map<String, Object>) o;
                if ("EXCLUDED".equals(item.get("status"))) {
                    keys.add(item.get("productId") + "|" + item.get("optionId"));
                }
            }
        }
        return keys;
    }

    private static List<Long> excludedItemIds(PurchaseCheckoutExecution execution, Map<String, Object> data) {
        Set<String> keys = excludedKeys(data);
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> item : requestItems(execution)) {
            if (keys.contains(item.get("productId") + "|" + item.get("optionId")) && item.get("itemId") instanceof Number id) {
                ids.add(id.longValue());
            }
        }
        return ids;
    }

    private static List<Long> excludedLineIds(PurchaseCheckoutExecution execution, Map<String, Object> data) {
        Set<String> keys = excludedKeys(data);
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> item : requestItems(execution)) {
            if (keys.contains(item.get("productId") + "|" + item.get("optionId")) && item.get("lineId") instanceof Number id) {
                ids.add(id.longValue());
            }
        }
        return ids;
    }

    private static List<Long> allItemIds(PurchaseCheckoutExecution execution) {
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> item : requestItems(execution)) {
            if (item.get("itemId") instanceof Number id) {
                ids.add(id.longValue());
            }
        }
        return ids;
    }
}
