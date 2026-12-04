package com.nansogong.service;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Optional;

/**
 * 토스플레이스 Open API 응답 해석 (docs.tossplace.com/reference/open-api/common.html). 연결 확인(#351) · 카탈로그(#344)가 함께 쓴다.
 * 응답은 { resultType: SUCCESS, success } 또는 { resultType: FAIL, error }. 오류 종류는 부르는 쪽이 자기 예외로 바꾼다.
 */
final class TossPlaceResponses {

    private TossPlaceResponses() {
    }

    /**
     * SUCCESS 응답의 {@code success} 값. 본문이 없거나 JSON 객체가 아니거나 SUCCESS 가 아니면 빈 값.
     * 바이트로 읽어서 Content-Type 에 charset 이 없어도 한글을 UTF-8 로 읽는다.
     */
    static Optional<JsonNode> success(JsonMapper json, byte[] body) {
        if (body == null || body.length == 0) {
            return Optional.empty();
        }
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (JacksonException e) {
            return Optional.empty();
        }
        if (root == null || !root.isObject()) {
            return Optional.empty();
        }
        JsonNode resultType = root.get("resultType");
        JsonNode success = root.get("success");
        if (resultType == null || !resultType.isString() || !"SUCCESS".equals(resultType.asString()) || success == null || success.isNull()) {
            return Optional.empty();
        }
        return Optional.of(success);
    }
}
