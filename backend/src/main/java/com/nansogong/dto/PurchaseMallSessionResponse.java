package com.nansogong.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * 실행기가 쇼핑몰에 로그인할 연결 토큰 (#465, contracts/mall-connect). 실행기 전용 API 응답에만 쓴다.
 * 실행기는 이 토큰으로 쇼핑몰 /connect/session#token=… 을 연다. 로그 · 결과 · AI 워커에 넘기지 않는다.
 */
public record PurchaseMallSessionResponse(UUID commandId, String mallKey, String accessToken, Instant expiresAt) {
    @Override
    public String toString() {
        return "PurchaseMallSessionResponse[redacted]";
    }
}
