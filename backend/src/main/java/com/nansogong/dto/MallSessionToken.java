package com.nansogong.dto;

import java.time.Instant;

/** 쇼핑몰 연결 토큰 원문 (#465). 실행기 API 응답에만 쓴다. 로그 · 다른 저장소에 넘기지 않는다 */
public record MallSessionToken(String accessToken, Instant expiresAt) {
    @Override
    public String toString() {
        return "MallSessionToken[redacted]";
    }
}
