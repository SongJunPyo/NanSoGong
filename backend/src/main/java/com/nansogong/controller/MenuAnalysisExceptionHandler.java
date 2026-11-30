package com.nansogong.controller;

import com.nansogong.exception.MenuAnalysisException;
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
 * 메뉴 분석 API 오류를 { code, message } 로 응답한다 (#116). 기간 오류는 MenuAnalysisException 의 code, 그 밖은 상태별 공통 코드.
 * 공용 BusinessException · GlobalExceptionHandler 구현 전 임시. 생기면 그 계약으로 합치고 지운다 (재고 InventoryExceptionHandler 와 같은 규칙).
 */
@Slf4j
@RestControllerAdvice(assignableTypes = MenuAnalysisController.class)
public class MenuAnalysisExceptionHandler {

    private static final String INVALID_PERIOD_INPUT = "기간(from · to)을 YYYY-MM-DD 형식으로 넣어 주세요";

    /** 기간 오류(INVALID_PERIOD · PERIOD_TOO_LONG)와 같은 요청 안의 매장 권한 등 */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<MenuAnalysisError> business(ResponseStatusException exception) {
        String code = exception instanceof MenuAnalysisException analysis ? analysis.getCode()
                : switch (exception.getStatusCode().value()) {
                    case 400 -> "INVALID_REQUEST";
                    case 403 -> "FORBIDDEN";
                    case 404 -> "NOT_FOUND";
                    default -> "REQUEST_FAILED";
                };
        String message = StringUtils.hasText(exception.getReason()) ? exception.getReason() : "요청을 처리할 수 없어요";
        return ResponseEntity.status(exception.getStatusCode()).body(new MenuAnalysisError(code, message));
    }

    /** from · to 없음, 날짜 · 매장 번호 형식 오류 (?from=abc) */
    @ExceptionHandler({MethodArgumentTypeMismatchException.class, ServletRequestBindingException.class})
    public ResponseEntity<MenuAnalysisError> invalidInput() {
        return ResponseEntity.badRequest().body(new MenuAnalysisError("INVALID_REQUEST", INVALID_PERIOD_INPUT));
    }

    /** DB 연결 실패 · 잠금 대기 초과 등 다시 하면 될 수 있는 오류 */
    @ExceptionHandler({TransientDataAccessException.class, DataAccessResourceFailureException.class,
            CannotCreateTransactionException.class})
    public ResponseEntity<MenuAnalysisError> unavailable(Exception exception) {
        log.warn("메뉴 분석 DB 일시 오류: {}", exception.toString());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new MenuAnalysisError("UNAVAILABLE", "잠시 후 다시 시도해 주세요"));
    }

    /** 그 밖의 오류. 원문은 응답에 넣지 않고 로그로만 남긴다 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<MenuAnalysisError> unexpected(Exception exception) {
        log.error("메뉴 분석 API 처리 실패", exception);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new MenuAnalysisError("INTERNAL_ERROR", "요청을 처리하지 못했어요. 잠시 후 다시 시도해 주세요"));
    }

    public record MenuAnalysisError(String code, String message) {}
}
