package com.nansogong.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** 쿠폰 API 전용 오류 {code, message}. 공용 BusinessException 이 생기면 그 계약으로 합친다 */
public class CouponException extends ResponseStatusException {
    private final String code;

    public CouponException(HttpStatus status, String code, String message) {
        super(status, message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
