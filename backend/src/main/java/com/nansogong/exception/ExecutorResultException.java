package com.nansogong.exception;

import org.springframework.http.HttpStatus;

/** 실행기 결과 보고 오류 (#408, contracts/executor 주고받기 "결과 보고"). 실행기는 400 · 409 를 다시 보내지 않는다 */
public class ExecutorResultException extends BusinessException {

    private ExecutorResultException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    /** 400: 계약과 모양이 다르거나 명령과 맞지 않음 */
    public static ExecutorResultException invalid(String message) {
        return new ExecutorResultException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }

    /** 409: 이 명령에 이미 다른 결과가 와 있음 */
    public static ExecutorResultException conflict() {
        return new ExecutorResultException(HttpStatus.CONFLICT, "RESULT_CONFLICT", "이 명령에 이미 다른 결과가 와 있어요");
    }
}
