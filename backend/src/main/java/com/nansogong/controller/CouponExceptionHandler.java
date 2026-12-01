package com.nansogong.controller;

import com.nansogong.exception.CouponException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/** 쿠폰 API 전용 {code, message}. 공용 GlobalExceptionHandler 가 생기면 합친다 (backend.md 예외) */
@Slf4j
@RestControllerAdvice(assignableTypes = {CouponSettingsController.class, CouponSuggestController.class})
public class CouponExceptionHandler {

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Error> business(ResponseStatusException exception) {
        String code = exception instanceof CouponException coupon ? coupon.getCode() : switch (exception.getStatusCode().value()) {
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            default -> "COUPON_REQUEST_FAILED";
        };
        return ResponseEntity.status(exception.getStatusCode()).body(new Error(code,
                exception.getReason() == null ? "요청을 처리할 수 없어요" : exception.getReason()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Error> field(MethodArgumentNotValidException exception) {
        var field = exception.getBindingResult().getFieldError();
        return invalid("입력값을 확인해 주세요" + (field == null ? "" : ": " + field.getField()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<Error> input() {
        return invalid("목표 · 금액 · 시간(HH:mm) 형식을 확인해 주세요");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Error> unexpected(Exception exception) {
        StackTraceElement[] stack = exception.getStackTrace();
        log.error("쿠폰 API 처리 실패: {} at {}", exception.getClass().getSimpleName(), stack.length == 0 ? "unknown" : stack[0]);
        return ResponseEntity.internalServerError().body(new Error("COUPON_INTERNAL_ERROR", "처리하지 못했어요. 잠시 후 다시 시도해 주세요"));
    }

    private ResponseEntity<Error> invalid(String message) {
        return ResponseEntity.badRequest().body(new Error("COUPON_SETTINGS_INVALID", message));
    }

    public record Error(String code, String message) {}
}
