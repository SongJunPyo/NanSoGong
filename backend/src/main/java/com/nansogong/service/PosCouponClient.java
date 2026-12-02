package com.nansogong.service;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

/**
 * POS 쿠폰 등록 · 조회 (연동 도메인, #227). 기존 posRestClient 를 쓴다. 목업 계약: mock/mappings/pos.json.
 * <ul>
 *   <li>등록 POST {posBaseUrl}/coupons, 헤더 Idempotency-Key = execution.idempotency_key (같은 키는 POS 가 한 번만 등록한다)</li>
 *   <li>조회 GET {posBaseUrl}/coupons?idempotencyKey=… → { coupons: [{ posCouponId, idempotencyKey, status }] }</li>
 * </ul>
 * 실제 토스플레이스의 쿠폰(할인 정책) 등록 · 조회 범위는 연동 검증 전이라 미정이다 (domain.md 쿠폰). 실제 API 가 다르면 이 클래스만 고친다.
 * 결과는 "등록됐는지 확실한가"로 나눈다. 원본 응답 · URL 은 결과 문장 · 로그에 넣지 않는다.
 */
@Service
public class PosCouponClient {

    /** pos_coupon_code · external_ref 길이 */
    static final int MAX_CODE = 100;

    private final RestClient pos;
    private final JsonMapper json;

    public PosCouponClient(@Qualifier("posRestClient") RestClient pos, JsonMapper json) {
        this.pos = pos;
        this.json = json;
    }

    public enum Outcome {
        /** 등록됨 (posCouponId 있음) */
        REGISTERED,
        /** POS 가 이 조건을 지원하지 않음 (422). 같은 조건으로 다시 보내도 같다 */
        UNSUPPORTED,
        /** 우리 요청 오류 (그 밖의 4xx). 등록되지 않았다 */
        REJECTED,
        /** 조회: 이 키로 등록된 쿠폰이 없다 */
        NOT_FOUND,
        /** 등록됐는지 모름 (시간 초과 · 연결 끊김 · 5xx · 읽을 수 없는 응답) */
        UNKNOWN
    }

    /** @param message 사장님에게 보여 줄 수 있는 문장 (POS 가 준 message 가 있으면 그것, 원본 응답 전체는 아님) */
    public record Result(Outcome outcome, String posCouponId, String message) {
        static Result unknown(String message) {
            return new Result(Outcome.UNKNOWN, null, message);
        }
    }

    public Result register(Map<String, Object> body, String idempotencyKey) {
        try {
            byte[] response = pos.post().uri("/coupons")
                    .header("Idempotency-Key", idempotencyKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(byte[].class);
            String code = code(read(response), "posCouponId");
            return code == null ? Result.unknown("POS 응답에서 쿠폰 번호를 읽지 못했어요")
                    : new Result(Outcome.REGISTERED, code, null);
        } catch (RestClientResponseException e) {
            return byStatus(e.getStatusCode(), message(e));
        } catch (RuntimeException e) {
            // 시간 초과 · 연결 끊김 · 읽을 수 없는 응답: 보냈는지 모른다
            return Result.unknown("POS 응답을 받지 못해 등록 여부를 확인하고 있어요");
        }
    }

    /** 같은 키로 등록된 쿠폰이 있는지 (CHECKING 정리용). 확인 전에는 다시 등록하지 않는다 */
    public Result find(String idempotencyKey) {
        try {
            byte[] response = pos.get().uri(b -> b.path("/coupons").queryParam("idempotencyKey", idempotencyKey).build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(byte[].class);
            JsonNode coupons = read(response).get("coupons");
            if (coupons == null || !coupons.isArray()) {
                return Result.unknown("POS 조회 응답을 읽지 못했어요");
            }
            for (JsonNode coupon : coupons) {
                if (idempotencyKey.equals(text(coupon, "idempotencyKey"))) {
                    String code = code(coupon, "posCouponId");
                    return code == null ? Result.unknown("POS 조회 응답에서 쿠폰 번호를 읽지 못했어요") : new Result(Outcome.REGISTERED, code, null);
                }
            }
            return new Result(Outcome.NOT_FOUND, null, "POS 에 등록되지 않았어요");
        } catch (RestClientResponseException e) {
            return Result.unknown("POS 조회에 실패했어요 (" + e.getStatusCode().value() + ")");
        } catch (RuntimeException e) {
            return Result.unknown("POS 조회 응답을 받지 못했어요");
        }
    }

    private static Result byStatus(HttpStatusCode status, String message) {
        if (status.value() == 422) {
            return new Result(Outcome.UNSUPPORTED, null, message == null ? "POS 가 이 쿠폰 조건을 지원하지 않아요" : message);
        }
        if (status.is4xxClientError()) {
            return new Result(Outcome.REJECTED, null, message == null ? "POS 가 쿠폰 등록 요청을 거절했어요" : message);
        }
        return Result.unknown("POS 오류로 등록 여부를 모르겠어요 (" + status.value() + ")");   // 5xx: 등록됐을 수 있다
    }

    private JsonNode read(byte[] body) {
        if (body == null || body.length == 0) {
            throw new IllegalStateException("빈 응답");
        }
        return json.readTree(body);   // 바이트로 읽어서 Content-Type 에 charset 이 없어도 한글을 UTF-8 로 읽는다
    }

    /** POS 오류 응답의 message (짧은 문장만). 읽을 수 없으면 null */
    private String message(RestClientResponseException e) {
        try {
            String text = text(json.readTree(e.getResponseBodyAsByteArray()), "message");
            return text == null || text.length() > 200 ? null : text;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isString()) {
            return null;
        }
        String text = value.asString().strip();
        return text.isEmpty() ? null : text;
    }

    /** POS 쿠폰 번호: 100자를 넘으면 저장할 수 없어 읽지 못한 것으로 본다 */
    private static String code(JsonNode node, String field) {
        String text = text(node, field);
        return text == null || text.length() > MAX_CODE ? null : text;
    }
}
