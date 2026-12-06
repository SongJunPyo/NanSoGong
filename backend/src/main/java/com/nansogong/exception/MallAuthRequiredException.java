package com.nansogong.exception;

import org.springframework.http.HttpStatus;

/**
 * 쇼핑몰 로그인이 필요하다 (#465). 실행기는 이 응답을 NEEDS_AUTH 로 보고한다 (contracts/executor).
 * MALL_AUTH_REQUIRED = 연결한 적 없음 · 끊음 (AUTH_REQUIRED), MALL_SESSION_EXPIRED = 토큰 만료 · 사라짐 (SESSION_EXPIRED)
 */
public class MallAuthRequiredException extends BusinessException {

    private final boolean expired;

    private MallAuthRequiredException(String code, String message, boolean expired) {
        super(HttpStatus.CONFLICT, code, message);
        this.expired = expired;
    }

    public static MallAuthRequiredException authRequired() {
        return new MallAuthRequiredException("MALL_AUTH_REQUIRED", "쇼핑몰을 먼저 연결해 주세요", false);
    }

    public static MallAuthRequiredException sessionExpired() {
        return new MallAuthRequiredException("MALL_SESSION_EXPIRED", "쇼핑몰 연결이 만료됐어요. 다시 연결해 주세요", true);
    }

    public boolean expired() {
        return expired;
    }
}
