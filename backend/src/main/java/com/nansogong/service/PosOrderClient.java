package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.PosOrder;
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.SalesOrderType;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 토스 주문 목록 조회와 판매 저장 입력 변환. 원문과 인증 정보를 오류에 넣지 않는다. */
@Service
public class PosOrderClient {
    private static final int PAGE_SIZE = 100;
    private final RestClient toss;
    private final JsonMapper json;
    private final AppProperties.External external;

    public PosOrderClient(@Qualifier("tossPlaceRestClient") RestClient toss, JsonMapper json, AppProperties properties) {
        this.toss = toss;
        this.json = json;
        this.external = properties.external();
    }

    public record Page(List<PosOrder> orders, String nextCursor) {}

    /** 결제 내역 변동 시각이 to 이전인 완료·취소 주문을 읽는다. 다음 페이지에도 같은 범위를 사용한다. */
    public Page fetch(String merchantId, Instant to, String cursor) {
        if (!external.tossplaceConfigured()) {
            throw new IllegalStateException("토스 주문 조회 설정이 없습니다");
        }
        byte[] body;
        try {
            body = toss.get().uri(u -> {
                var uri = u.path("/merchants/{merchantId}/order/orders/by-cursor")
                        .queryParam("to", to.toString()).queryParam("size", PAGE_SIZE).queryParam("sortOrder", "ASC");
                if (cursor != null) uri.queryParam("cursor", cursor);
                return uri.build(merchantId);
            }).accept(MediaType.APPLICATION_JSON).retrieve().body(byte[].class);
        } catch (RestClientException e) {
            throw new IllegalStateException("토스 주문 조회에 실패했습니다");
        }
        JsonNode result = TossPlaceResponses.success(json, body).filter(JsonNode::isObject)
                .orElseThrow(() -> new IllegalStateException("토스 주문 응답 형식이 올바르지 않습니다"));
        JsonNode items = result.get("items");
        if (items == null || !items.isArray()) throw invalid();
        List<PosOrder> orders = new ArrayList<>();
        for (JsonNode item : items) orders.add(toPosOrder(item));
        JsonNode next = result.get("cursor");
        if (next != null && !next.isNull() && (!next.isString() || next.asString().isBlank())) throw invalid();
        return new Page(List.copyOf(orders), next == null || next.isNull() ? null : next.asString());
    }

    PosOrder toPosOrder(JsonNode source) {
        try {
            String state = requiredText(source, "orderState");
            SalesOrderStatus status = switch (state) {
                case "COMPLETED" -> SalesOrderStatus.COMPLETED;
                case "CANCELLED" -> SalesOrderStatus.CANCELED;
                default -> throw invalid();
            };
            JsonNode lines = source.get("lineItems");
            if (lines == null || !lines.isArray()) throw invalid();
            List<PosOrder.Line> parsed = new ArrayList<>();
            Set<SalesOrderType> types = new HashSet<>();
            for (JsonNode line : lines) {
                String dining = requiredText(line, "diningOption");
                types.add(switch (dining) {
                    case "HERE" -> SalesOrderType.DINE_IN;
                    case "TOGO", "PICKUP" -> SalesOrderType.TAKEOUT;
                    case "DELIVERY" -> SalesOrderType.DELIVERY;
                    default -> SalesOrderType.UNKNOWN;
                });
                String name = PosMenuClient.menuCode(requiredText(line.get("item"), "title"));
                int quantity = positiveInt(line, "quantity");
                List<PosOrder.Option> options = new ArrayList<>();
                JsonNode choices = line.get("optionChoices");
                if (choices == null || !choices.isArray()) throw invalid();
                for (JsonNode choice : choices) {
                    String title = requiredText(choice, "title");
                    String group = requiredText(choice.get("option"), "title");
                    options.add(new PosOrder.Option(PosMenuClient.optionCode(group, title), title,
                            positiveInt(choice, "quantity"), money(choice, "priceValue")));
                }
                BigDecimal discount = BigDecimal.ZERO;
                JsonNode discounts = line.get("appliedDiscounts");
                if (discounts == null || !discounts.isArray()) throw invalid();
                for (JsonNode applied : discounts) discount = discount.add(money(applied, "amount"));
                parsed.add(new PosOrder.Line(name, name, quantity, status == SalesOrderStatus.CANCELED ? quantity : 0,
                        money(line.get("itemPrice"), "priceValue"), discount, options));
            }
            JsonNode charge = source.get("chargePrice");
            BigDecimal discount = money(charge, "discountAmount").abs();
            BigDecimal total = money(charge, "totalAmount");
            Instant updated = Instant.parse(requiredText(source, "updatedAt"));
            Instant canceled = status == SalesOrderStatus.CANCELED && source.hasNonNull("cancelledAt")
                    ? Instant.parse(requiredText(source, "cancelledAt")) : null;
            @SuppressWarnings("unchecked")
            Map<String, Object> raw = json.convertValue(source, Map.class);
            return new PosOrder(requiredText(source, "id"), Instant.parse(requiredText(source, "createdAt")),
                    types.size() == 1 ? types.iterator().next() : SalesOrderType.UNKNOWN, status,
                    total, discount, canceled, updated, raw, parsed);
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isString() || value.asString().isBlank()) throw invalid();
        return value.asString();
    }

    private static int positiveInt(JsonNode node, String field) {
        BigDecimal value = money(node, field);
        try {
            int number = value.intValueExact();
            if (number > 0) return number;
        } catch (ArithmeticException ignored) {
            // malformed external value
        }
        throw invalid();
    }

    private static BigDecimal money(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isNumber()) throw invalid();
        return value.decimalValue();
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("토스 주문 응답 형식이 올바르지 않습니다");
    }
}
