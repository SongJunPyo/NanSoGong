package com.nansogong.controller;

import com.nansogong.exception.ExpenseException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/** 비용 전용 {code,message}. DB 원문에 개인정보가 있어 로그나 응답에 기록하지 않는다. */
@Slf4j
@RestControllerAdvice(assignableTypes = ExpenseController.class)
public class ExpenseExceptionHandler {
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Error> business(ResponseStatusException exception) {
        String code = exception instanceof ExpenseException expense ? expense.getCode() : switch(exception.getStatusCode().value()) {
            case 403 -> "FORBIDDEN"; case 404 -> "NOT_FOUND"; default -> "EXPENSE_REQUEST_FAILED";
        };
        return ResponseEntity.status(exception.getStatusCode()).body(new Error(code,
                exception.getReason() == null ? "요청을 처리할 수 없어요" : exception.getReason()));
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Error> field(MethodArgumentNotValidException exception) {
        var field = exception.getBindingResult().getFieldError();
        return invalid("입력값을 확인해 주세요" + (field == null ? "" : ": " + field.getField()));
    }
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class, ServletRequestBindingException.class})
    public ResponseEntity<Error> input() { return invalid("필수 값과 날짜·금액·분류 형식을 확인해 주세요"); }
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Error> conflict() {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new Error("EXPENSE_CONFLICT", "이미 처리된 비용 또는 출금이에요. 다시 조회해 주세요"));
    }
    @ExceptionHandler({TransientDataAccessException.class, DataAccessResourceFailureException.class, CannotCreateTransactionException.class})
    public ResponseEntity<Error> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new Error("EXPENSE_UNAVAILABLE", "비용을 처리할 수 없어요. 잠시 후 다시 시도해 주세요"));
    }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Error> unexpected(Exception exception) {
        StackTraceElement[] stack = exception.getStackTrace();
        log.error("비용 API 처리 실패: {} at {}", exception.getClass().getSimpleName(), stack.length == 0 ? "unknown" : stack[0]);
        return ResponseEntity.internalServerError().body(new Error("EXPENSE_INTERNAL_ERROR", "비용을 처리하지 못했어요. 잠시 후 다시 시도해 주세요"));
    }
    private ResponseEntity<Error> invalid(String message) { return ResponseEntity.badRequest().body(new Error("EXPENSE_INVALID_REQUEST", message)); }
    public record Error(String code, String message) {}
}
