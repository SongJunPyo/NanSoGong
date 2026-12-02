package com.nansogong.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 업무 예외의 공통 부모. 상태 · 코드 · 사장님용 문구를 함께 들고 다닌다 (backend.md 예외).
 * <p>
 * 코드는 UPPER_SNAKE_CASE 로 쓰고, 문구는 사장님에게 그대로 보여 줄 수 있게 쓴다 (frontend.md {@code ErrorResponse.message}).
 * 이 클래스를 상속한 업무 예외만 추가하고, {@code common/GlobalExceptionHandler} 는 고치지 않는다.
 */
public class BusinessException extends ResponseStatusException {
    private final String code;

    public BusinessException(HttpStatus status, String code, String message) {
        super(status, message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
