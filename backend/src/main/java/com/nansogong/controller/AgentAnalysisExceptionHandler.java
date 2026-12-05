package com.nansogong.controller;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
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
 * 매출 AI 분석 API(AgentAnalysisController) 오류를 { code, message } 로 응답한다 (#247). 코드는 매출 조회(SalesExceptionHandler)와 같다:
 * 기간 · 값 오류 400 INVALID_REQUEST, 남의 매장 403 FORBIDDEN, 그 밖 500 INTERNAL_ERROR.
 * 이 API 의 업무 오류(AgentAnalysisException)는 GlobalExceptionHandler 가 먼저 받는다. 여기서는 그 밖의 것만 받는다:
 * 매장 권한(StoreService.checkOwner) · Python 접수 실패(AgentJobStartService, 503 · 500 → REQUEST_FAILED)의 ResponseStatusException,
 * 본문 · 값 형식 오류, 예상하지 못한 오류. 넓은 처리가 GlobalExceptionHandler 로 옮겨 가면 지운다 (backend.md 예외).
 */
@Slf4j
@RestControllerAdvice(assignableTypes = AgentAnalysisController.class)
public class AgentAnalysisExceptionHandler {

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<AgentAnalysisError> business(ResponseStatusException exception) {
        String code = switch (exception.getStatusCode().value()) {
            case 400 -> "INVALID_REQUEST";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            default -> "REQUEST_FAILED";
        };
        String message = StringUtils.hasText(exception.getReason()) ? exception.getReason() : "요청을 처리할 수 없어요";
        return ResponseEntity.status(exception.getStatusCode()).body(new AgentAnalysisError(code, message));
    }

    /** 본문 형식 오류 · 필수 값 없음 (from 없음, 날짜 형식 틀림, 분석 설정의 모르는 분류 · 배열 없음) */
    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class, ServletRequestBindingException.class})
    public ResponseEntity<AgentAnalysisError> invalid(Exception exception, HttpServletRequest request) {
        String message = request.getRequestURI().endsWith("/settings")
                ? "꺼 둘 분류(disabledCategories)를 분류 코드 배열로 넣어 주세요"   // 분석 설정 (#304)
                : "기간(from · to · compareFrom · compareTo)을 YYYY-MM-DD 형식으로 넣어 주세요";
        return ResponseEntity.badRequest().body(new AgentAnalysisError("INVALID_REQUEST", message));
    }

    /** 그 밖의 오류. 원문은 응답에 넣지 않고 로그로만 남긴다 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<AgentAnalysisError> unexpected(Exception exception) {
        log.error("매출 AI 분석 API 처리 실패", exception);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new AgentAnalysisError("INTERNAL_ERROR", "요청을 처리하지 못했어요. 잠시 후 다시 시도해 주세요"));
    }

    public record AgentAnalysisError(String code, String message) {}
}
