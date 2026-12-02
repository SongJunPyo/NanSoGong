package com.nansogong.controller;

import com.nansogong.exception.CouponException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/** 조회 API 전용. 기존 쿠폰 설정·제안·승인 오류 계약을 바꾸지 않는다. */
@Slf4j
@RestControllerAdvice(assignableTypes = CouponPerformanceController.class)
public class CouponPerformanceExceptionHandler {
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Error> business(ResponseStatusException e) {
        String code = e instanceof CouponException c ? c.getCode() : switch (e.getStatusCode().value()) {
            case 403 -> "FORBIDDEN";
            case 404 -> "COUPON_NOT_FOUND";
            default -> "COUPON_INVALID_REQUEST";
        };
        return ResponseEntity.status(e.getStatusCode()).body(new Error(code, e.getReason() == null ? "요청을 처리할 수 없어요" : e.getReason()));
    }
    @ExceptionHandler({MethodArgumentTypeMismatchException.class, ServletRequestBindingException.class})
    public ResponseEntity<Error> input() {
        return ResponseEntity.badRequest().body(new Error("COUPON_INVALID_REQUEST", "기간(YYYY-MM-DD), 상태(UPCOMING · RUNNING · ENDED), 페이지 입력을 확인해 주세요"));
    }
    @ExceptionHandler({TransientDataAccessException.class, DataAccessResourceFailureException.class, CannotCreateTransactionException.class})
    public ResponseEntity<Error> unavailable(Exception e) {
        log.warn("쿠폰 성과 조회 DB 일시 오류: {}", e.getClass().getSimpleName());
        return ResponseEntity.status(503).body(new Error("COUPON_UNAVAILABLE", "잠시 후 다시 조회해 주세요"));
    }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Error> unexpected(Exception e) {
        StackTraceElement[] stack = e.getStackTrace();
        log.error("쿠폰 성과 조회 실패: {} at {}", e.getClass().getSimpleName(), stack.length == 0 ? "unknown" : stack[0]);
        return ResponseEntity.internalServerError().body(new Error("COUPON_INTERNAL_ERROR", "조회하지 못했어요. 잠시 후 다시 시도해 주세요"));
    }
    public record Error(String code, String message) {}
}
