package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.PosOrder;
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.SalesOrderType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

/** 토스 주문 목록 조회와 판매 저장 입력 변환. 원문과 인증 정보를 오류에 넣지 않는다. */
@Slf4j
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

    /**
     * 주문 한 페이지.
     *
     * @param invalidOrderIds 판매 입력으로 바꾸지 못해 건너뛴 주문 번호. 번호도 읽지 못한 주문은 빈 문자열
     */
    public record Page(List<PosOrder> orders, List<String> invalidOrderIds, String nextCursor) {
        public Page {
            orders = List.copyOf(orders);
            invalidOrderIds = List.copyOf(invalidOrderIds);
        }
    }

    /**
     * 결제 내역 변동 시각이 from 이후 · to 이전인 완료 · 취소 주문을 읽는다 (orderStates 로 두 상태만 요청한다). from 이 null 이면 처음부터 읽는다.
     * 다음 페이지에도 같은 범위를 사용한다 (토스는 커서로 이어서 읽을 때 다른 파라미터를 바꾸지 말라고 한다).
     * 주문 하나가 판매 입력으로 바뀌지 않으면 그 주문만 건너뛰고 invalidOrderIds 에 남긴다. 응답 전체 모양이 틀리면 실패한다.
     */
    public Page fetch(String merchantId, Instant from, Instant to, String cursor) {
        if (!external.tossplaceConfigured()) {
            throw new IllegalStateException("토스 주문 조회 설정이 없습니다");
        }
        byte[] body;
        try {
            body = toss.get().uri(u -> {
                var uri = u.path("/merchants/{merchantId}/order/orders/by-cursor")
                        .queryParam("to", to.toString()).queryParam("size", PAGE_SIZE).queryParam("sortOrder", "ASC")
                        .queryParam("orderStates", "COMPLETED", "CANCELLED");
                if (from != null) uri.queryParam("from", from.toString());
                if (cursor != null) uri.queryParam("cursor", cursor);
                return uri.build(merchantId);
            }).accept(MediaType.APPLICATION_JSON).retrieve().body(byte[].class);
        } catch (RestClientException e) {
            throw new IllegalStateException("토스 주문 조회에 실패했습니다");
        }
        return parse(merchantId, body);
    }

    /**
     * 주문 하나 (GET /merchants/{merchantId}/order/orders/{orderId}, #353 주문 웹훅). 완료 · 취소 주문만 판매 입력으로 바꾼다.
     *
     * @return 판매 입력. 진행 중인 주문이면 empty
     * @throws IllegalStateException 조회 실패 · 응답 모양이 틀림 (웹훅이 실패로 답해 토스가 다시 보낸다)
     */
    public Optional<PosOrder> fetchOne(String merchantId, String orderId) {
        if (!external.tossplaceConfigured()) {
            throw new IllegalStateException("토스 주문 조회 설정이 없습니다");
        }
        byte[] body;
        try {
            body = toss.get().uri("/merchants/{merchantId}/order/orders/{orderId}", merchantId, orderId)
                    .accept(MediaType.APPLICATION_JSON).retrieve().body(byte[].class);
        } catch (RestClientException e) {
            throw new IllegalStateException("토스 주문 조회에 실패했습니다");
        }
        JsonNode order = TossPlaceResponses.success(json, body).filter(JsonNode::isObject).orElseThrow(PosOrderClient::invalid);
        if (!orderId.equals(order.path("id").asString(""))) throw invalid();   // 다른 주문이 오면 저장하지 않는다
        String state = requiredText(order, "orderState");   // 없으면 모양이 틀린 응답: 실패로 답해 토스가 다시 보내게 한다
        if (!state.equals("COMPLETED") && !state.equals("CANCELLED")) return Optional.empty();
        return Optional.of(toPosOrder(order));
    }

    /** 주문 목록 응답 본문 → 한 페이지. 주문 단위로 바꾸지 못한 것은 건너뛴다 */
    Page parse(String merchantId, byte[] body) {
        JsonNode result = TossPlaceResponses.success(json, body).filter(JsonNode::isObject)
                .orElseThrow(() -> new IllegalStateException("토스 주문 응답 형식이 올바르지 않습니다"));
        JsonNode items = result.get("items");
        if (items == null || !items.isArray()) throw invalid();
        List<PosOrder> orders = new ArrayList<>();
        List<String> invalidOrderIds = new ArrayList<>();
        for (JsonNode item : items) {
            try {
                orders.add(toPosOrder(item));
            } catch (IllegalStateException e) {
                String id = item.path("id").isString() ? item.path("id").asString() : "";
                log.warn("토스 주문을 판매 입력으로 바꾸지 못해 건너뜀: merchantId={}, orderId={}", merchantId, id);
                invalidOrderIds.add(id);
            }
        }
        JsonNode next = result.get("cursor");
        if (next != null && !next.isNull() && (!next.isString() || next.asString().isBlank())) throw invalid();
        return new Page(orders, invalidOrderIds, next == null || next.isNull() ? null : next.asString());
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
                SalesOrderType lineType = switch (dining) {
                    case "HERE" -> SalesOrderType.DINE_IN;
                    case "TOGO", "PICKUP" -> SalesOrderType.TAKEOUT;
                    case "DELIVERY" -> SalesOrderType.DELIVERY;
                    default -> SalesOrderType.UNKNOWN;
                };
                types.add(lineType);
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
                // 토스 예시는 줄 할인을 양수, 주문 할인을 음수로 준다. 부호가 바뀌어 와도 같은 뜻이 되게 둘 다 절댓값으로 받는다
                for (JsonNode applied : discounts) discount = discount.add(money(applied, "amount").abs());
                parsed.add(new PosOrder.Line(name, name, quantity, status == SalesOrderStatus.CANCELED ? quantity : 0,
                        money(line.get("itemPrice"), "priceValue"), discount, options, lineType));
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
                    total, discount, canceled, updated, raw,
                    // 처음 받은 게 취소 주문이면 결제액이 0 으로 올 수 있어 나누지 않는다 (모든 줄이 취소라 매출에 영향 없음)
                    status == SalesOrderStatus.COMPLETED ? spreadOrderDiscount(parsed, total) : parsed);
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw invalid();
        }
    }

    /**
     * 주문 전체 할인(난소공 쿠폰 등)을 줄 할인에 나눠 넣는다 (#449). 매출 합계는 줄 금액만 더해서, 나누지 않으면 할인만큼 매출이 크게 잡힌다.
     * 나눌 금액 = 줄 금액 합(줄 할인 뺀 값) − 주문 결제액(chargePrice.totalAmount). chargePrice.discountAmount 가 줄 할인을 포함하는지와
     * 관계없이 줄 금액 합이 결제액과 같아진다. 줄 금액 비율로 나누고, 끝수는 나머지가 큰 줄부터 1원씩(금액에 소수가 있으면 0.01원씩) 더한다.
     * 차이가 0 이하면 그대로 둔다.
     */
    static List<PosOrder.Line> spreadOrderDiscount(List<PosOrder.Line> lines, BigDecimal total) {
        List<BigDecimal> nets = lines.stream().map(PosOrderClient::netAmount).toList();
        BigDecimal sum = nets.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal gap = sum.subtract(total);
        if (gap.signum() <= 0 || total.signum() < 0) return lines;   // 음수 결제액은 PosOrder 가 거른다

        boolean whole = gap.stripTrailingZeros().scale() <= 0 && nets.stream().allMatch(n -> n.stripTrailingZeros().scale() <= 0);
        int scale = whole ? 0 : 2;
        BigDecimal unit = BigDecimal.ONE.movePointLeft(scale);
        List<BigDecimal> shares = new ArrayList<>();
        List<BigDecimal> rests = new ArrayList<>();
        BigDecimal left = gap;
        for (BigDecimal net : nets) {
            BigDecimal exact = gap.multiply(net).divide(sum, scale + 10, RoundingMode.DOWN);
            BigDecimal share = exact.setScale(scale, RoundingMode.DOWN);
            shares.add(share);
            rests.add(exact.subtract(share));
            left = left.subtract(share);
        }
        List<Integer> byRest = new ArrayList<>(IntStream.range(0, lines.size()).boxed().toList());
        byRest.sort(Comparator.comparing(rests::get, Comparator.reverseOrder()));
        for (int i : byRest) {
            if (left.signum() <= 0) break;
            shares.set(i, shares.get(i).add(unit));
            left = left.subtract(unit);
        }

        List<PosOrder.Line> spread = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            PosOrder.Line l = lines.get(i);
            spread.add(new PosOrder.Line(l.posMenuCode(), l.menuName(), l.quantity(), l.canceledQuantity(), l.unitPrice(),
                    l.discountAmount().add(shares.get(i)), l.options(), l.orderType()));
        }
        return spread;
    }

    /** 줄 금액: (단가 + 옵션) × 수량 − 줄 할인 */
    private static BigDecimal netAmount(PosOrder.Line line) {
        BigDecimal options = line.options().stream()
                .map(o -> o.price().multiply(BigDecimal.valueOf(o.qty())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return line.unitPrice().add(options).multiply(BigDecimal.valueOf(line.quantity())).subtract(line.discountAmount());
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
