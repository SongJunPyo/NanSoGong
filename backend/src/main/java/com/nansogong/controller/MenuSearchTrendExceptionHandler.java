package com.nansogong.controller;

import com.nansogong.exception.MenuSearchTrendException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/** 이 조회 API에만 적용한다. 입력 값·공급자 본문·URL·인증 정보를 오류에 넣지 않는다. */
@RestControllerAdvice(assignableTypes = MenuSearchTrendController.class)
public class MenuSearchTrendExceptionHandler {
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<MenuSearchTrendError> failure(ResponseStatusException error) {
        String code = error instanceof MenuSearchTrendException trend ? trend.getCode()
                : error.getStatusCode().value() == 403 ? "FORBIDDEN" : "NAVER_TREND_UNAVAILABLE";
        return ResponseEntity.status(error.getStatusCode()).body(new MenuSearchTrendError(code, error.getReason()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<MenuSearchTrendError> invalidRequest() {
        return ResponseEntity.badRequest().body(new MenuSearchTrendError("INVALID_REQUEST", "조회 날짜·단위·검색어 묶음을 확인해 주세요"));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<MenuSearchTrendError> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new MenuSearchTrendError("NAVER_TREND_UNAVAILABLE", "매장 정보를 확인할 수 없어요. 잠시 후 다시 시도해 주세요"));
    }

    public record MenuSearchTrendError(String code, String message) {}
}
