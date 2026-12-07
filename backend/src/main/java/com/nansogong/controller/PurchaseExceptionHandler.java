package com.nansogong.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/**
 * 발주 · 입고 · 거래처 API 오류를 { code, message } 로 응답한다. code 는 상태별 공통 코드, message 는 서버 사유 문구 그대로.
 * 공용 BusinessException · GlobalExceptionHandler 구현 전 임시. 생기면 그 계약으로 합치고 지운다 (재고 InventoryExceptionHandler 와 같은 규칙).
 */
@Slf4j
@RestControllerAdvice(assignableTypes = {PurchaseOrderController.class, PurchaseSupplierController.class, PurchaseSuggestController.class})
public class PurchaseExceptionHandler {

    private static final String INVALID_INPUT = "입력값을 확인해 주세요";

    /** 업무 검증 (서비스의 ResponseStatusException, 같은 요청 안의 매장 · 재고 쪽 포함). 서비스가 이미 로그를 남긴다 */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<PurchaseError> business(ResponseStatusException exception) {
        String code = switch (exception.getStatusCode().value()) {
            case 400 -> "INVALID_REQUEST";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 409 -> "CONFLICT";
            default -> "REQUEST_FAILED";
        };
        if (exception instanceof com.nansogong.exception.BusinessException business) {
            code = business.getCode();   // 화면이 나눠 처리하는 코드 (예: 주문서 만들기 409 MALL_AUTH_REQUIRED → 쇼핑몰 연결 안내, #408)
        }
        String message = StringUtils.hasText(exception.getReason()) ? exception.getReason() : "요청을 처리할 수 없어요";
        return ResponseEntity.status(exception.getStatusCode()).body(new PurchaseError(code, message));
    }

    /** @Valid 실패. DTO 에 사용자 문구가 없어 기본 문구(서버 언어 설정 따라 영어일 수 있음) 대신 칸 이름을 알려 준다 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<PurchaseError> invalidField(MethodArgumentNotValidException exception) {
        var field = exception.getBindingResult().getFieldError();
        return badRequest(field == null ? INVALID_INPUT : INVALID_INPUT + ": " + field.getField());
    }

    /** JSON 형식 · enum 값 오류, 쿼리 · 경로 값 형식 오류 (?at=abc), 필수 헤더 · 파라미터 없음 */
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            ServletRequestBindingException.class})
    public ResponseEntity<PurchaseError> invalidInput() {
        return badRequest(INVALID_INPUT);
    }

    /** UNIQUE 충돌 등: 동시에 같은 내용을 저장한 경우 */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<PurchaseError> conflict(DataIntegrityViolationException exception) {
        log.warn("발주 저장 충돌: {}", exception.getMostSpecificCause().toString());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new PurchaseError("CONFLICT", "같은 내용이 이미 저장됐어요. 다시 조회해 주세요"));
    }

    /** DB 연결 실패 · 잠금 대기 초과 등 다시 하면 될 수 있는 오류 */
    @ExceptionHandler({TransientDataAccessException.class, DataAccessResourceFailureException.class,
            CannotCreateTransactionException.class})
    public ResponseEntity<PurchaseError> unavailable(Exception exception) {
        log.warn("발주 DB 일시 오류: {}", exception.toString());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new PurchaseError("UNAVAILABLE", "잠시 후 다시 시도해 주세요"));
    }

    /** 그 밖의 오류. 원문은 응답에 넣지 않고 로그로만 남긴다 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<PurchaseError> unexpected(Exception exception) {
        log.error("발주 API 처리 실패", exception);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new PurchaseError("INTERNAL_ERROR", "요청을 처리하지 못했어요. 잠시 후 다시 시도해 주세요"));
    }

    private ResponseEntity<PurchaseError> badRequest(String message) {
        return ResponseEntity.badRequest().body(new PurchaseError("INVALID_REQUEST", message));
    }

    public record PurchaseError(String code, String message) {}
}
