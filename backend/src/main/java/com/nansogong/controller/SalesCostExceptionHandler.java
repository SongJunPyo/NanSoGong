package com.nansogong.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/**
 * 원가율 · 비용 구성(#140) · 예상 이익(#174) API 오류를 { code, message } 로 응답한다.
 * 기간 오류는 400 INVALID_REQUEST, 남의 매장은 403 FORBIDDEN. 비용 조회(ExpenseService.getPeriod)가 던지는 오류도 상태는 그대로 두고 같은 코드로 바꾼다.
 * 공용 BusinessException · GlobalExceptionHandler 구현 전 임시. 생기면 그 계약으로 합치고 지운다 (MenuAnalysisExceptionHandler 와 같은 규칙).
 */
@Slf4j
@RestControllerAdvice(assignableTypes = {SalesCostController.class, SalesProfitController.class})
public class SalesCostExceptionHandler {

    private static final String INVALID_PERIOD_INPUT = "기간(from · to)을 YYYY-MM-DD 형식으로 넣어 주세요";

    /** 기간 오류 · 매장 권한 등 */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<SalesCostError> business(ResponseStatusException exception) {
        String code = switch (exception.getStatusCode().value()) {
            case 400 -> "INVALID_REQUEST";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            default -> "REQUEST_FAILED";
        };
        String message = StringUtils.hasText(exception.getReason()) ? exception.getReason() : "요청을 처리할 수 없어요";
        return ResponseEntity.status(exception.getStatusCode()).body(new SalesCostError(code, message));
    }

    /** from · to 없음, 날짜 · 매장 번호 형식 오류 (?from=abc) */
    @ExceptionHandler({MethodArgumentTypeMismatchException.class, ServletRequestBindingException.class})
    public ResponseEntity<SalesCostError> invalidInput() {
        return ResponseEntity.badRequest().body(new SalesCostError("INVALID_REQUEST", INVALID_PERIOD_INPUT));
    }

    /** DB 연결 실패 · 잠금 대기 초과 등 다시 하면 될 수 있는 오류 */
    @ExceptionHandler({TransientDataAccessException.class, DataAccessResourceFailureException.class,
            CannotCreateTransactionException.class})
    public ResponseEntity<SalesCostError> unavailable(Exception exception) {
        log.warn("원가율 · 비용 구성 · 예상 이익 DB 일시 오류: {}", exception.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new SalesCostError("UNAVAILABLE", "잠시 후 다시 시도해 주세요"));
    }

    /** 그 밖의 오류. 원문은 응답에 넣지 않고 로그로만 남긴다 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<SalesCostError> unexpected(Exception exception) {
        log.error("원가율 · 비용 구성 · 예상 이익 API 처리 실패", exception);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new SalesCostError("INTERNAL_ERROR", "요청을 처리하지 못했어요. 잠시 후 다시 시도해 주세요"));
    }

    public record SalesCostError(String code, String message) {}
}
