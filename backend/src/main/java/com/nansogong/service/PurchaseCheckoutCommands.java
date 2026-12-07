package com.nansogong.service;

import com.nansogong.dto.PurchaseCheckoutExecution;
import com.nansogong.dto.PurchaseCheckoutLine;
import com.nansogong.dto.PurchaseCheckoutView;
import com.nansogong.model.ExecutionStatus;

import java.math.BigDecimal;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * 실행기 명령 · 명령 기록 모양 (#408, contracts/executor). 순수 함수만 둔다 (DB · 외부 호출 없음).
 * 명령 기록 = 주문서 실행의 runtime_context.commands[] 한 줄:
 * { commandId, type, issuedAt, expiresAt, command, dispatch(PENDING · ACCEPTED · REJECTED), sendAttempts, lastSentAt,
 *   resentBeforeExpiry, jobId, result, resultAt }
 */
final class PurchaseCheckoutCommands {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final Duration CHECKOUT_TTL = Duration.ofMinutes(10);   // 실행기 주문서 상한 300초 + 로그인 25초 + 대기 여유
    static final Duration LIST_ORDERS_TTL = Duration.ofMinutes(5);

    static final String DISPATCH_PENDING = "PENDING";
    static final String DISPATCH_ACCEPTED = "ACCEPTED";
    static final String DISPATCH_REJECTED = "REJECTED";

    private PurchaseCheckoutCommands() {
    }

    /** CREATE_CHECKOUT 명령. expiresAt = issuedAt + 10분. 시각은 초 단위 · 한국 오프셋 */
    static Map<String, Object> createCheckout(UUID commandId, Long storeId, Long executionId, List<PurchaseCheckoutLine> lines,
                                              long maxTotalAmount, Instant issuedAt) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (PurchaseCheckoutLine line : lines) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("approvalId", line.approvalId());
            item.put("productId", line.productRef());
            item.put("optionId", line.optionId());
            item.put("optionName", line.optionName());
            item.put("qty", line.qty());
            item.put("sellerName", line.sellerName());
            item.put("deliverBy", line.deliverBy().toString());
            items.add(item);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("executionId", executionId);
        payload.put("items", items);
        payload.put("maxTotalAmount", maxTotalAmount);
        return command(commandId, storeId, "CREATE_CHECKOUT", issuedAt, CHECKOUT_TTL, payload);
    }

    /** LIST_ORDERS 명령 (결제 확인, 고정 코드). expiresAt = issuedAt + 5분 */
    static Map<String, Object> listOrders(UUID commandId, Long storeId, Instant orderedFrom, Instant issuedAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderedFrom", time(orderedFrom));
        return command(commandId, storeId, "LIST_ORDERS", issuedAt, LIST_ORDERS_TTL, payload);
    }

    /** 새 명령 기록 (아직 보내지 않음) */
    static Map<String, Object> commandEntry(Map<String, Object> command) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("commandId", command.get("commandId"));
        entry.put("type", command.get("type"));
        entry.put("issuedAt", command.get("issuedAt"));
        entry.put("expiresAt", command.get("expiresAt"));
        entry.put("command", command);
        entry.put("dispatch", DISPATCH_PENDING);
        entry.put("sendAttempts", 0);
        entry.put("lastSentAt", null);
        entry.put("resentBeforeExpiry", false);
        entry.put("jobId", null);
        entry.put("result", null);
        entry.put("resultAt", null);
        return entry;
    }

    // ---- runtime_context 읽기 · 고치기 (사본을 만들어 돌려준다) ----

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> commands(Map<String, Object> context) {
        Object list = context == null ? null : context.get("commands");
        return list instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    static Map<String, Object> findCommand(Map<String, Object> context, UUID commandId) {
        return commands(context).stream().filter(c -> commandId.toString().equals(c.get("commandId"))).findFirst().orElse(null);
    }

    /** 명령 하나를 더한 runtime_context 사본 */
    static Map<String, Object> withCommand(Map<String, Object> context, Map<String, Object> entry) {
        Map<String, Object> copy = context == null ? new HashMap<>() : new HashMap<>(context);
        List<Map<String, Object>> list = new ArrayList<>(commands(context));
        list.add(entry);
        copy.put("commands", list);
        return copy;
    }

    /** 명령 하나의 칸들을 바꾼 runtime_context 사본 */
    static Map<String, Object> updateCommand(Map<String, Object> context, UUID commandId, Map<String, Object> changes) {
        Map<String, Object> copy = context == null ? new HashMap<>() : new HashMap<>(context);
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> c : commands(context)) {
            if (commandId.toString().equals(c.get("commandId"))) {
                Map<String, Object> changed = new LinkedHashMap<>(c);
                changed.putAll(changes);
                list.add(changed);
            } else {
                list.add(c);
            }
        }
        copy.put("commands", list);
        return copy;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> payment(Map<String, Object> context) {
        Object payment = context == null ? null : context.get("payment");
        return payment instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }

    /** payment 칸을 바꾼 runtime_context 사본 (기존 payment 에 changes 를 덮는다) */
    static Map<String, Object> withPayment(Map<String, Object> context, Map<String, Object> changes) {
        Map<String, Object> copy = context == null ? new HashMap<>() : new HashMap<>(context);
        Map<String, Object> payment = payment(context) == null ? new LinkedHashMap<>() : new LinkedHashMap<>(payment(context));
        payment.putAll(changes);
        copy.put("payment", payment);
        return copy;
    }

    // ---- 결과 대조 ----

    /** 결제 확인에 쓸 주문 (LIST_ORDERS 결과에서 주문서 번호가 같고 결제된 주문) */
    record PaidOrder(String orderNo, long paidAmount, Instant orderedAt) {}

    /**
     * 실행기가 만든 주문서를 Spring 이 한 번 더 본다 (실행기 대조를 믿되, 결제 링크가 사장님에게 가기 전 마지막 확인):
     * totalAmount ≤ maxTotalAmount, 담긴(INCLUDED) 품목이 하나 이상, 모든 품목이 명령의 상품 · 옵션이고 수량이 같음,
     * checkoutUrl 이 http(s) 이고 그 쇼핑몰 주소(mallBaseUrl)와 출처(scheme · host · port)가 같음. 모양은 결과를 받을 때 이미 확인했다.
     * @return 어긋난 이유 (맞으면 빈 값)
     */
    @SuppressWarnings("unchecked")
    static Optional<String> checkCheckout(Map<String, Object> createPayload, Map<String, Object> data, String mallBaseUrl) {
        if (data == null) {
            return Optional.of("주문서 내용이 없음");
        }
        if (!(data.get("checkoutUrl") instanceof String url) || !url.matches("(?i)^https?://.+")) {
            return Optional.of("주문서 링크가 http(s) 가 아님");
        }
        if (!sameOrigin(url, mallBaseUrl)) {
            return Optional.of("주문서 링크가 그 쇼핑몰 주소가 아님");   // 링크 바꿔치기 방어
        }
        if (!(data.get("totalAmount") instanceof Number total) || !(createPayload.get("maxTotalAmount") instanceof Number max)
                || total.longValue() > max.longValue()) {
            return Optional.of("주문서 금액이 상한을 넘음");
        }
        Map<String, Integer> ordered = new HashMap<>();
        if (createPayload.get("items") instanceof List<?> items) {
            for (Object o : items) {
                Map<String, Object> item = (Map<String, Object>) o;
                ordered.put(item.get("productId") + "|" + item.get("optionId"), ((Number) item.get("qty")).intValue());
            }
        }
        if (!(data.get("items") instanceof List<?> lines) || lines.isEmpty()) {
            return Optional.of("주문서 품목이 없음");
        }
        int included = 0;
        for (Object o : lines) {
            Map<String, Object> line = (Map<String, Object>) o;
            Integer qty = ordered.get(line.get("productId") + "|" + line.get("optionId"));
            if (qty == null) {
                return Optional.of("명령에 없는 상품이 주문서에 있음");
            }
            if ("INCLUDED".equals(line.get("status"))) {
                if (!(line.get("qty") instanceof Number q) || q.intValue() != qty) {
                    return Optional.of("주문서 수량이 승인과 다름");
                }
                included++;
            }
        }
        return included == 0 ? Optional.of("주문서에 담긴 품목이 없음") : Optional.empty();
    }

    /** LIST_ORDERS 결과에서 주문서 번호가 같고 paymentStatus = PAID 인 주문 (계약: PENDING 은 결제 완료가 아니다) */
    @SuppressWarnings("unchecked")
    static Optional<PaidOrder> paidOrder(Map<String, Object> listOrdersData, String checkoutId) {
        if (listOrdersData == null || checkoutId == null || !(listOrdersData.get("orders") instanceof List<?> orders)) {
            return Optional.empty();
        }
        for (Object o : orders) {
            Map<String, Object> order = (Map<String, Object>) o;
            if (checkoutId.equals(order.get("checkoutId")) && "PAID".equals(order.get("paymentStatus")) && order.get("paidAmount") instanceof Number paid) {
                return Optional.of(new PaidOrder((String) order.get("orderNo"), paid.longValue(), instant(order.get("orderedAt"))));
            }
        }
        return Optional.empty();
    }

    // ---- 화면 · 안내 ----

    /** 실패 결과 코드 → 사장님 안내 (실행 error_msg) */
    static String failureMessage(String errorCode) {
        if (errorCode == null) {
            return "주문서를 만들지 못했어요. 잠시 뒤 다시 눌러 주세요";
        }
        return switch (errorCode) {
            case "AUTH_REQUIRED", "SESSION_EXPIRED", "NEEDS_AUTH" -> "쇼핑몰 연결이 끊겼어요. 다시 연결한 뒤 주문서를 만들어 주세요";
            case "SCOPE_MISMATCH" -> "쇼핑몰 가격 · 판매자 · 도착일이 승인할 때와 달라 다시 제안해요";
            case "STEP_LIMIT" -> "주문서를 만들다 시간이 너무 걸렸어요. 다시 눌러 주세요";
            case "PRODUCT_NOT_FOUND" -> "쇼핑몰에서 상품을 찾지 못했어요. 그 품목을 빼고 다시 눌러 주세요";
            case "EXPIRED" -> "실행기가 제때 처리하지 못했어요. 다시 눌러 주세요";
            case "CHECKOUT_EXPIRED" -> "결제하지 않고 주문서가 만료돼 주문 대기로 돌아왔어요";
            default -> "주문서를 만들지 못했어요. 잠시 뒤 다시 눌러 주세요";
        };
    }

    /** 발주 상세의 주문서 칸. itemNames = 품목 번호 → 이름 (빠진 품목 표시용) */
    @SuppressWarnings("unchecked")
    static PurchaseCheckoutView view(PurchaseCheckoutExecution e, Function<Long, String> itemNames) {
        Map<String, Object> payment = payment(e.runtimeContext());
        String paymentState = payment == null ? null : (String) payment.get("state");
        Map<String, Object> summary = e.resultSummary();
        String state;
        if (e.status() == ExecutionStatus.RUNNING) {
            state = "CREATING";
        } else if (e.status() == ExecutionStatus.SUCCEEDED && "PAID".equals(paymentState)) {
            state = "PAID";
        } else if (e.status() == ExecutionStatus.SUCCEEDED && "AWAITING".equals(paymentState)) {
            boolean checking = commands(e.runtimeContext()).stream()
                    .anyMatch(c -> "LIST_ORDERS".equals(c.get("type")) && c.get("result") == null && !DISPATCH_REJECTED.equals(c.get("dispatch")));
            state = checking ? "CHECKING_PAYMENT" : "AWAITING_PAYMENT";
        } else {
            state = "FAILED";
        }
        List<PurchaseCheckoutView.Excluded> excluded = new ArrayList<>();
        Map<String, Long> itemOfProduct = new HashMap<>();
        if (e.requestBody() != null && e.requestBody().get("items") instanceof List<?> items) {
            for (Object o : items) {
                Map<String, Object> item = (Map<String, Object>) o;
                if (item.get("itemId") instanceof Number id) {
                    itemOfProduct.put(item.get("productId") + "|" + item.get("optionId"), id.longValue());
                }
            }
        }
        if (summary != null && summary.get("items") instanceof List<?> items) {
            for (Object o : items) {
                Map<String, Object> item = (Map<String, Object>) o;
                if ("EXCLUDED".equals(item.get("status"))) {
                    Long itemId = itemOfProduct.get(item.get("productId") + "|" + item.get("optionId"));
                    excluded.add(new PurchaseCheckoutView.Excluded(itemId, itemId == null ? null : itemNames.apply(itemId), (String) item.get("reason")));
                }
            }
        }
        String message = e.errorMsg();
        if ("EXPIRED".equals(paymentState)) {
            message = failureMessage("CHECKOUT_EXPIRED");
        }
        return new PurchaseCheckoutView(state,
                summary == null || summary.get("checkoutId") == null ? null : summary.get("checkoutId").toString(),
                summary == null || summary.get("checkoutUrl") == null ? null : summary.get("checkoutUrl").toString(),
                summary == null ? null : instantOrNull(summary.get("checkoutExpiresAt")),
                summary == null ? null : decimalOrNull(summary.get("totalAmount")),
                summary == null ? null : decimalOrNull(summary.get("shippingFee")),
                List.copyOf(excluded), message);
    }

    /** 두 주소의 출처(scheme · host · port)가 같은지. 하나라도 읽을 수 없으면 false */
    static boolean sameOrigin(String url, String base) {
        if (url == null || base == null || base.isBlank()) {
            return false;
        }
        try {
            java.net.URI a = java.net.URI.create(url.trim());
            java.net.URI b = java.net.URI.create(base.trim());
            return a.getScheme() != null && a.getScheme().equalsIgnoreCase(b.getScheme())
                    && a.getHost() != null && a.getHost().equalsIgnoreCase(b.getHost()) && port(a) == port(b);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static int port(java.net.URI uri) {
        return uri.getPort() != -1 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    /** 시각 문자열 → Instant. 읽을 수 없으면 null (화면이 저장된 값 하나 때문에 500 이 되지 않게) */
    static Instant instantOrNull(Object value) {
        try {
            return instant(value);
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    static BigDecimal decimal(Object value) {
        return value == null ? null : new BigDecimal(value.toString());
    }

    static BigDecimal decimalOrNull(Object value) {
        try {
            return decimal(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 마지막 결제 확인이 주문 내역을 읽지 못해 실패한 횟수 */
    static int finalCheckFailures(Map<String, Object> payment) {
        return payment != null && payment.get("finalCheckFailures") instanceof Number n ? n.intValue() : 0;
    }

    static String time(Instant instant) {
        return OffsetDateTime.ofInstant(instant.truncatedTo(ChronoUnit.SECONDS), KST).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    static Instant instant(Object value) {
        return value == null ? null : OffsetDateTime.parse(value.toString()).toInstant();
    }

    private static Map<String, Object> command(UUID commandId, Long storeId, String type, Instant issuedAt, Duration ttl, Map<String, Object> payload) {
        Instant issued = issuedAt.truncatedTo(ChronoUnit.SECONDS);
        Map<String, Object> command = new LinkedHashMap<>();
        command.put("commandId", commandId.toString());
        command.put("storeId", storeId);
        command.put("type", type);
        command.put("issuedAt", time(issued));
        command.put("expiresAt", time(issued.plus(ttl)));
        command.put("payload", payload);
        return command;
    }
}
