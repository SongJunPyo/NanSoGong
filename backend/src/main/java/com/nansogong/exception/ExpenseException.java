package com.nansogong.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** 비용 API 전용 오류. 공용 BusinessException이 생기면 해당 계약으로 합친다. */
public class ExpenseException extends ResponseStatusException {
    private final String code;
    public ExpenseException(HttpStatus status, String code, String message) { super(status, message); this.code = code; }
    public String getCode() { return code; }
}
