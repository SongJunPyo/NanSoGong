package com.nansogong.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.http.converter.HttpMessageNotReadableException;

/**
 * 매출 조회(#119 · 기간별 매출 · 캘린더 · 하루) · 입출금 조회 API 오류를 { code, message } 로 응답한다 (#167).
 * 코드 · 상태는 원가율 · 비용 구성 · 예상 이익의 SalesCostExceptionHandler 와 같다: 기간 · 값 오류 400 INVALID_REQUEST, 남의 매장 403 FORBIDDEN,
 * DB 일시 오류 503 UNAVAILABLE, 그 밖 500 INTERNAL_ERROR.
 * 공용 BusinessException · GlobalExceptionHandler 구현 전 임시. 생기면 그 계약으로 합치고 지운다 (backend.md 예외).
 */
@Slf4j
@RestControllerAdvice(assignableTypes = {SalesSummaryController.class, SalesCashflowController.class, SalesForecastController.class, SalesBankAccountController.class, SalesFinanceGuidanceController.class})
public class SalesExceptionHandler {

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<SalesError> invalidAccountInput(Exception exception) {
        return ResponseEntity.badRequest().body(new SalesError("INVALID_REQUEST", "집계 포함 여부(included)를 true 또는 false로 보내 주세요"));
    }

    /** 기간 오류 · 매장 권한 등. 서비스가 넣은 사유를 그대로 보여 준다 */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<SalesError> business(ResponseStatusException exception) {
        String code = switch (exception.getStatusCode().value()) {
            case 400 -> "INVALID_REQUEST";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            default -> "REQUEST_FAILED";
        };
        String message = StringUtils.hasText(exception.getReason()) ? exception.getReason() : "요청을 처리할 수 없어요";
        return ResponseEntity.status(exception.getStatusCode()).body(new SalesError(code, message));
    }

    /** 날짜 · 월 · 묶음 단위 형식 오류 (?from=abc · ?month=2026-13 · ?groupBy=YEAR · /days/2026-11-31) */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<SalesError> invalidValue(MethodArgumentTypeMismatchException exception) {
        return ResponseEntity.badRequest().body(new SalesError("INVALID_REQUEST", inputMessage(exception.getName())));
    }

    /** 필수 값 없음 (?from 만 있고 to 없음 등) */
    @ExceptionHandler(ServletRequestBindingException.class)
    public ResponseEntity<SalesError> missingValue(ServletRequestBindingException exception) {
        String name = exception instanceof MissingServletRequestParameterException missing ? missing.getParameterName() : "";
        return ResponseEntity.badRequest().body(new SalesError("INVALID_REQUEST", inputMessage(name)));
    }

    /** DB 연결 실패 · 잠금 대기 초과 등 다시 하면 될 수 있는 오류 */
    @ExceptionHandler({TransientDataAccessException.class, DataAccessResourceFailureException.class,
            CannotCreateTransactionException.class})
    public ResponseEntity<SalesError> unavailable(Exception exception) {
        log.warn("매출 · 입출금 조회 DB 일시 오류: {}", exception.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new SalesError("UNAVAILABLE", "잠시 후 다시 시도해 주세요"));
    }

    /** 그 밖의 오류. 원문은 응답에 넣지 않고 로그로만 남긴다 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<SalesError> unexpected(Exception exception) {
        log.error("매출 · 입출금 조회 API 처리 실패", exception);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new SalesError("INTERNAL_ERROR", "요청을 처리하지 못했어요. 잠시 후 다시 시도해 주세요"));
    }

    /** 값 이름별 안내. 사장님이 고칠 수 있게 형식을 알려 준다 */
    private static String inputMessage(String name) {
        return switch (name) {
            case "month" -> "월(month)을 YYYY-MM 형식으로 넣어 주세요";
            case "groupBy" -> "묶음 단위(groupBy)는 HOUR · DAY · WEEK · MONTH 중 하나예요";
            case "date" -> "날짜를 YYYY-MM-DD 형식으로 넣어 주세요";
            case "from", "to", "compareFrom", "compareTo" -> "기간(" + name + ")을 YYYY-MM-DD 형식으로 넣어 주세요";
            default -> "요청 값을 확인해 주세요";
        };
    }

    public record SalesError(String code, String message) {}
}
