package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.PosPayment;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 토스 결제 조회와 결제 기록 변환 (#449, docs.tossplace.com/reference/open-api/payment.html). 원문과 인증 정보를 오류에 넣지 않는다.
 * 토스 결제 목록 API 는 주문 하나 단위(by-order-id)만 있다.
 */
@Service
public class PosPaymentClient {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final int CARD_COMPANY_MAX = 30;
    private final RestClient toss;
    private final JsonMapper json;
    private final AppProperties.External external;

    public PosPaymentClient(@Qualifier("tossPlaceRestClient") RestClient toss, JsonMapper json, AppProperties properties) {
        this.toss = toss;
        this.json = json;
        this.external = properties.external();
    }

    /**
     * 주문 하나의 결제들 (GET /merchants/{merchantId}/payment/payments/by-order-id?orderId=).
     * 결제 기록으로 바꾸지 못한 결제(상태 UNDEFINED · 값이 빠짐)는 빼고 돌려준다.
     *
     * @throws IllegalStateException 조회 실패 · 응답 모양이 틀림
     */
    public List<PosPayment> fetchByOrder(String merchantId, String orderId) {
        if (!external.tossplaceConfigured()) {
            throw new IllegalStateException("토스 결제 조회 설정이 없습니다");
        }
        byte[] body;
        try {
            body = toss.get().uri(u -> u.path("/merchants/{merchantId}/payment/payments/by-order-id")
                            .queryParam("orderId", orderId).build(merchantId))
                    .accept(MediaType.APPLICATION_JSON).retrieve().body(byte[].class);
        } catch (RestClientException e) {
            throw new IllegalStateException("토스 결제 조회에 실패했습니다");
        }
        JsonNode items = TossPlaceResponses.success(json, body).filter(JsonNode::isArray)
                .orElseThrow(() -> new IllegalStateException("토스 결제 응답 형식이 올바르지 않습니다"));
        List<PosPayment> payments = new ArrayList<>();
        for (JsonNode item : items) {
            toPayment(item).filter(p -> p.externalOrderId().equals(orderId)).ifPresent(payments::add);
        }
        return payments;
    }

    /**
     * 토스 Payment → 결제 기록. 상태가 APPROVED · CANCELLED 가 아니거나 값이 빠졌으면 빈 값.
     * 결제 수단: CARD → CARD, CASH → CASH, BARCODE(간편결제) → EASY_PAY, 나머지 → OTHER.
     * 토스 결제 시각은 시간대 없이 올 수 있어("2025-09-01T00:00:00") 그때는 한국 시간으로 읽는다.
     */
    static Optional<PosPayment> toPayment(JsonNode p) {
        try {
            String status = switch (text(p, "state")) {
                case "APPROVED" -> "APPROVED";
                case "CANCELLED" -> "CANCELED";
                default -> null;
            };
            JsonNode amount = p.get("amount");
            if (status == null || amount == null || !amount.isNumber() || amount.asLong() < 0) return Optional.empty();
            String method = switch (text(p, "sourceType")) {
                case "CARD" -> "CARD";
                case "CASH" -> "CASH";
                case "BARCODE" -> "EASY_PAY";
                default -> "OTHER";
            };
            String cardCompany = method.equals("CARD") ? text(p.path("cardDetails"), "cardBrand") : "";
            if (cardCompany.length() > CARD_COMPANY_MAX) cardCompany = cardCompany.substring(0, CARD_COMPANY_MAX);
            Instant approvedAt = time(p, "approvedAt").or(() -> time(p, "createdAt")).orElse(null);
            Instant canceledAt = status.equals("CANCELED") ? time(p, "cancelledAt").or(() -> time(p, "updatedAt")).orElse(null) : null;
            String id = text(p, "id");
            String orderId = text(p, "orderId");
            if (id.isBlank() || orderId.isBlank() || approvedAt == null || (status.equals("CANCELED") && canceledAt == null)) {
                return Optional.empty();
            }
            return Optional.of(new PosPayment(id, orderId, method, cardCompany.isBlank() ? null : cardCompany,
                    BigDecimal.valueOf(amount.asLong()), approvedAt, status, canceledAt));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /** 문자열이면 그 값, 숫자면 숫자 문자열(토스 ID 가 숫자로 올 때), 아니면 "" */
    private static String text(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        if (v == null) return "";
        if (v.isString()) return v.asString();
        if (v.isIntegralNumber()) return v.asString();
        return "";
    }

    private static Optional<Instant> time(JsonNode node, String field) {
        String value = text(node, field);
        if (value.isBlank()) return Optional.empty();
        try {
            return Optional.of(Instant.parse(value));
        } catch (DateTimeParseException e) {
            return Optional.of(LocalDateTime.parse(value).atZone(KST).toInstant());
        }
    }
}
