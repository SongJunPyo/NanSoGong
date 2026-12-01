package com.nansogong.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/**
 * 연동 목록 · POS 메뉴 연결 API 오류를 { code, message } 로 응답한다 (화면이 message 를 그대로 보여 준다).
 * 서비스의 ResponseStatusException 사유(reason)가 사용자용 문구다 ("POS 메뉴를 먼저 앱 메뉴에 연결해 주세요" 등).
 * 공용 BusinessException · GlobalExceptionHandler 구현 전 임시 (MenuExceptionHandler 와 같은 규칙).
 */
@RestControllerAdvice(assignableTypes = {IntegrationController.class, PosMenuMappingController.class})
public class IntegrationExceptionHandler {

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<IntegrationError> business(ResponseStatusException exception) {
        String code = switch (exception.getStatusCode().value()) {
            case 400 -> "INVALID_REQUEST";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 409 -> "CONFLICT";
            case 502 -> "BAD_GATEWAY";
            case 503 -> "UNAVAILABLE";
            default -> "REQUEST_FAILED";
        };
        String message = StringUtils.hasText(exception.getReason()) ? exception.getReason() : "요청을 처리할 수 없어요";
        return ResponseEntity.status(exception.getStatusCode()).body(new IntegrationError(code, message));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<IntegrationError> invalidBody() {
        return ResponseEntity.badRequest().body(new IntegrationError("INVALID_REQUEST", "입력값을 확인해 주세요"));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class, ServletRequestBindingException.class})
    public ResponseEntity<IntegrationError> unreadable() {
        return ResponseEntity.badRequest().body(new IntegrationError("INVALID_REQUEST", "요청 형식을 확인해 주세요"));
    }

    public record IntegrationError(String code, String message) {}
}
