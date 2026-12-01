package com.nansogong.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** 공용 BusinessException 구현 전까지 홈 전용 오류 변환기를 사용한다. */
public class HomeReadException extends ResponseStatusException {
    private final String code;

    public HomeReadException(HttpStatus status, String code, String message) {
        super(status, message);
        this.code = code;
    }

    public String getCode() { return code; }
}
