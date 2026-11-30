package com.nansogong.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** 공용 BusinessException 구현 전까지 기존 외부 조회 API와 같은 도메인별 오류 처리를 사용한다. */
public class MenuSearchTrendException extends ResponseStatusException {
    private final String code;

    public MenuSearchTrendException(HttpStatus status, String code, String message) {
        super(status, message);
        this.code = code;
    }

    public String getCode() { return code; }
}
