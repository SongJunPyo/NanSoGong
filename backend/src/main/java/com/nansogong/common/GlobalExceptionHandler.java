package com.nansogong.common;

import com.nansogong.dto.ErrorResponse;
import com.nansogong.exception.BusinessException;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * {@link BusinessException} 을 {@link ErrorResponse}({@code code}, {@code message}) 로 응답하는 공용 변환기 (backend.md 예외).
 * <p>
 * 업무 예외는 {@code BusinessException} 을 상속해 상태 · 코드 · 문구를 직접 정한다. 이 클래스는 고치지 않는다.
 * <p>
 * <b>{@code BusinessException} 만 받는다.</b> {@code ResponseStatusException} · 값 형식 오류 · {@code Exception} 까지
 * 받으면 도메인별 변환기({@code @RestControllerAdvice(assignableTypes = …)}) 16개의 응답을 가로챈다.
 * {@code @Order} 로는 막을 수 없다 — {@code Ordered.LOWEST_PRECEDENCE} 는 {@code Integer.MAX_VALUE} 이고
 * {@code @Order} 가 없는 기존 변환기도 기본값이 같아서, 동순위 타이브레이크가 빈 이름 순으로 임의 결정된다.
 * {@code BusinessException} 은 아직 던지는 곳이 없어 기존 응답에 영향을 주지 않는다.
 * <p>
 * 도메인별 변환기를 모두 지운 뒤에 값 형식 · 필수 값 · {@code @Valid} · 저장소 일시 오류 · 그 밖의 오류를 여기로 옮긴다.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 업무 예외. 예외가 들고 온 코드 · 문구를 그대로 응답한다 */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> business(BusinessException exception) {
        String message = StringUtils.hasText(exception.getReason()) ? exception.getReason() : "요청을 처리할 수 없어요";
        return ResponseEntity.status(exception.getStatusCode()).body(new ErrorResponse(exception.getCode(), message));
    }
}
