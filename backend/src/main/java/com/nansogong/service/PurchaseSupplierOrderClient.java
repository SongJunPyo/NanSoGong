package com.nansogong.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 연동 거래처(API) 서버에 발주를 보내고 · 결과를 조회한다 (#408, 목업 mock/mappings/supplier.json · /supplier/v1).
 * 🚨 가정: 거래처 서버 주소는 SUPPLIER_BASE_URL 하나뿐이다. 거래처 행 ↔ 거래처 서버 연결은 #388 에서 한다 (domain.md 발주 제안 4 와 같은 한계).
 * <ul>
 *   <li>보내기 POST /orders (헤더 Idempotency-Key = 실행 키): 202 접수 · 207 일부 접수 · 409 품절 · 429 일시적(다시 보낼 만함) · 그 밖의 4xx 거절 ·
 *       408 · 5xx · 시간 초과 · 연결 끊김 · 읽을 수 없는 응답은 모름 (408 은 거래처가 받았는지 모른다, #411 리뷰 4)</li>
 *   <li>조회 GET /orders?idempotencyKey= : 그 키의 주문이 있으면 접수 결과, 없으면 NOT_FOUND, 조회 실패는 모름</li>
 * </ul>
 * 거래처 응답 원문은 로그에 남기지 않는다 (상태 코드 · 예외 종류만).
 */
@Slf4j
@Component
public class PurchaseSupplierOrderClient {

    /** 결과 종류 */
    public enum Outcome {
        ACCEPTED,             // 전부 접수
        PARTIALLY_ACCEPTED,   // 일부만 접수 (accepted · rejected)
        OUT_OF_STOCK,         // 품절이라 받지 않음 (주문이 들어가지 않았다)
        REJECTED,             // 그 밖의 이유로 받지 않음 (주문이 들어가지 않았다)
        TEMPORARY,            // 지금은 받지 않음 (429 요청 과다): 주문이 들어가지 않았고 나중에 다시 보내 볼 만하다
        NOT_FOUND,            // 조회: 그 키의 주문이 없음
        UNKNOWN               // 결과를 모름 (보냈다면 주문이 들어갔을 수 있다)
    }

    public record Rejected(String sku, String reason) {}

    /**
     * @param supplierOrderId 거래처 주문번호 (접수 · 일부 접수일 때)
     * @param accepted        일부 접수일 때 접수된 상품 코드
     * @param rejected        일부 접수 · 품절일 때 받지 않은 상품 코드 · 사유
     * @param code            거절 · 모름 사유 코드 (사장님 안내용, 응답 원문이 아니다)
     */
    public record Result(Outcome outcome, String supplierOrderId, LocalDate expectedArrival, List<String> accepted, List<Rejected> rejected,
                         String code) {
        static Result of(Outcome outcome, String code) {
            return new Result(outcome, null, null, List.of(), List.of(), code);
        }
    }

    /** 보낼 줄: 거래처 상품 코드 · 수량 (구매 단위) */
    public record Line(String sku, int qty) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SupplierOrder(String supplierOrderId, String status, String idempotencyKey, LocalDate expectedArrivalDate,
                         List<String> accepted, List<Rejected> rejected) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SupplierOrders(List<SupplierOrder> orders) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SupplierError(String code, List<String> skus) {}

    private final RestClient supplier;
    private final JsonMapper jsonMapper;

    public PurchaseSupplierOrderClient(@Qualifier("supplierRestClient") RestClient supplier, JsonMapper jsonMapper) {
        this.supplier = supplier;
        this.jsonMapper = jsonMapper;
    }

    /** 발주를 보낸다. 같은 키로 다시 보내도 거래처는 한 번만 접수한다 (목업 계약) */
    public Result send(String idempotencyKey, List<Line> lines) {
        Map<String, Object> body = Map.of("items", lines.stream().map(l -> Map.of("sku", l.sku(), "qty", l.qty())).toList());
        try {
            String response = supplier.post().uri("/orders").header("Idempotency-Key", idempotencyKey)
                    .body(body).retrieve().body(String.class);
            return fromOrder(read(response, SupplierOrder.class));
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 429) {
                log.warn("거래처가 발주를 지금 받지 않음 (429): 다시 보낼 수 있는 실패로");
                return Result.of(Outcome.TEMPORARY, "TOO_MANY_REQUESTS");
            }
            if (status >= 500 || status == 408) {
                log.warn("거래처 발주 전송 응답 {}: 결과 확인으로", status);
                return Result.of(Outcome.UNKNOWN, "SUPPLIER_" + status);
            }
            SupplierError error = readQuietly(e.getResponseBodyAsString(), SupplierError.class);
            String code = error == null || error.code() == null ? "HTTP_" + status : error.code();
            if ("OUT_OF_STOCK".equals(code)) {
                List<Rejected> rejected = error.skus() == null ? List.of()
                        : error.skus().stream().filter(Objects::nonNull).map(sku -> new Rejected(sku, "OUT_OF_STOCK")).toList();
                return new Result(Outcome.OUT_OF_STOCK, null, null, List.of(), rejected, code);
            }
            log.warn("거래처가 발주를 받지 않음: {} {}", status, code);
            return Result.of(Outcome.REJECTED, code);
        } catch (RestClientException | IllegalArgumentException e) {
            log.warn("거래처 발주 전송 결과 모름: {}", e.getClass().getSimpleName());
            return Result.of(Outcome.UNKNOWN, "NO_RESPONSE");
        }
    }

    /** 이 키로 보낸 주문을 거래처에서 찾는다 */
    public Result find(String idempotencyKey) {
        try {
            String response = supplier.get().uri(b -> b.path("/orders").queryParam("idempotencyKey", idempotencyKey).build())
                    .retrieve().body(String.class);
            SupplierOrders found = read(response, SupplierOrders.class);
            if (found == null || found.orders() == null) {
                return Result.of(Outcome.UNKNOWN, "UNREADABLE");
            }
            return found.orders().stream().filter(o -> o != null && idempotencyKey.equals(o.idempotencyKey())).findFirst()
                    .map(this::fromOrder)
                    .orElseGet(() -> Result.of(Outcome.NOT_FOUND, null));
        } catch (RestClientResponseException e) {
            log.warn("거래처 발주 조회 응답 {}", e.getStatusCode().value());
            return Result.of(Outcome.UNKNOWN, "SUPPLIER_" + e.getStatusCode().value());
        } catch (RestClientException | IllegalArgumentException e) {
            log.warn("거래처 발주 조회 실패: {}", e.getClass().getSimpleName());
            return Result.of(Outcome.UNKNOWN, "NO_RESPONSE");
        }
    }

    /** 접수 응답 → 결과. 주문번호가 없거나 모르는 상태면 모름 (접수됐을 수 있다) */
    private Result fromOrder(SupplierOrder order) {
        if (order == null || order.supplierOrderId() == null || order.supplierOrderId().isBlank() || order.status() == null) {
            return Result.of(Outcome.UNKNOWN, "UNREADABLE");
        }
        return switch (order.status()) {
            case "ACCEPTED" -> new Result(Outcome.ACCEPTED, order.supplierOrderId(), order.expectedArrivalDate(), List.of(), List.of(), null);
            case "PARTIALLY_ACCEPTED" -> new Result(Outcome.PARTIALLY_ACCEPTED, order.supplierOrderId(), order.expectedArrivalDate(),
                    order.accepted() == null ? List.of() : order.accepted().stream().filter(Objects::nonNull).toList(),
                    order.rejected() == null ? List.of() : order.rejected().stream().filter(r -> r != null && r.sku() != null).toList(), null);
            default -> Result.of(Outcome.UNKNOWN, "STATUS_" + order.status());
        };
    }

    private <T> T read(String body, Class<T> type) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readValue(body, type);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("거래처 응답을 읽을 수 없음");
        }
    }

    private <T> T readQuietly(String body, Class<T> type) {
        try {
            return read(body, type);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
