package com.nansogong.common;

import com.nansogong.dto.ErrorResponse;
import com.nansogong.exception.BusinessException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * {@link BusinessException} 을 {@link ErrorResponse}({@code code}, {@code message}) 로 응답하는 공용 변환기 (backend.md 예외).
 * <p>
 * 업무 예외는 {@code BusinessException} 을 상속해 상태 · 코드 · 문구를 직접 정한다. 이 클래스는 고치지 않는다.
 * <p>
 * <b>{@code BusinessException} 만 받고, {@code @Order} 로 맨 앞에 선다.</b> Spring 은 {@code @ExceptionHandler} 를
 * advice 단위로 찾아 <b>맞는 메서드가 있는 첫 advice</b> 를 쓴다 (메서드 구체성은 advice 경계를 넘지 않는다).
 * {@code BusinessException} 은 {@code ResponseStatusException} 의 하위라, 맨 앞에 서지 않으면 도메인별 변환기
 * ({@code @RestControllerAdvice(assignableTypes = …)}) 의 {@code ResponseStatusException} 핸들러가 먼저 잡아
 * 예외가 들고 온 코드 대신 그 변환기의 코드로 응답한다.
 * <p>
 * 맨 앞에 서도 기존 응답은 바뀌지 않는다. 여기에 맞는 메서드가 없는 예외는 다음 advice 로 넘어가기 때문이다.
 * <p>
 * 🚨 값 형식 · 필수 값 · {@code @Valid} · 저장소 일시 오류 · {@code Exception} 같은 <b>넓은 처리를 여기에 더하지 않는다.</b>
 * 맨 앞에서 넓게 받으면 도메인별 변환기 16개의 응답을 모두 가로챈다 (실제로 전체 테스트 37개가 깨졌다).
 * 넓은 처리는 그 16개를 모두 지운 뒤에 옮긴다.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 업무 예외. 예외가 들고 온 코드 · 문구를 그대로 응답한다 */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> business(BusinessException exception) {
        String message = StringUtils.hasText(exception.getReason()) ? exception.getReason() : "요청을 처리할 수 없어요";
        return ResponseEntity.status(exception.getStatusCode()).body(new ErrorResponse(exception.getCode(), message));
    }
}
