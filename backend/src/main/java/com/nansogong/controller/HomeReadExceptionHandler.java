package com.nansogong.controller;

import com.nansogong.dto.HomeDataSection;
import com.nansogong.exception.HomeReadException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice(assignableTypes = HomeReadController.class)
@Slf4j
public class HomeReadExceptionHandler {
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<HomeDataSection.Error> failure(ResponseStatusException error) {
        String code = error instanceof HomeReadException e ? e.getCode()
                : error.getStatusCode().value() == 403 ? "FORBIDDEN" : "HOME_UNAVAILABLE";
        String message = error instanceof HomeReadException ? error.getReason()
                : error.getStatusCode().value() == 403 ? "내 매장 정보만 조회할 수 있어요" : "홈 정보를 불러올 수 없어요";
        return ResponseEntity.status(error.getStatusCode()).body(new HomeDataSection.Error(code, message));
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, ServletRequestBindingException.class})
    public ResponseEntity<HomeDataSection.Error> invalidRequest() {
        return ResponseEntity.badRequest().body(new HomeDataSection.Error("HOME_INVALID_REQUEST", "매장 번호·연도·월·페이지를 확인해 주세요"));
    }

    @ExceptionHandler({DataAccessException.class, CannotCreateTransactionException.class})
    public ResponseEntity<HomeDataSection.Error> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new HomeDataSection.Error("HOME_UNAVAILABLE", "홈 정보를 불러올 수 없어요. 잠시 후 다시 시도해 주세요"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<HomeDataSection.Error> unexpected(Exception error) {
        log.error("홈 조회 오류 type={}", error.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new HomeDataSection.Error("HOME_INTERNAL_ERROR", "홈 정보를 불러올 수 없어요. 잠시 후 다시 시도해 주세요"));
    }
}
