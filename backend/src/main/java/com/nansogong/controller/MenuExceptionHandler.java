package com.nansogong.controller;

import lombok.extern.slf4j.Slf4j;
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
 * 메뉴 · 옵션 · 카테고리 · 레시피 · 원가 · 레시피 초안 · 신메뉴 · 메뉴 개선 추천 API 오류를 { code, message } 로 응답한다 (화면이 message 를 그대로 보여 준다).
 * 서비스의 ResponseStatusException 사유(reason)가 사용자용 문구다. 공용 BusinessException · GlobalExceptionHandler 구현 전 임시.
 * 생기면 그 계약으로 합치고 지운다 (메뉴 분석 MenuAnalysisExceptionHandler 와 같은 규칙).
 */
@Slf4j
@RestControllerAdvice(assignableTypes = {MenuController.class, RecipeController.class, MenuCostController.class, RecipeDraftController.class, MenuSuggestController.class, MenuImproveController.class})
public class MenuExceptionHandler {

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<MenuError> business(ResponseStatusException exception) {
        String code = switch (exception.getStatusCode().value()) {
            case 400 -> "INVALID_REQUEST";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 409 -> "CONFLICT";
            case 503 -> "UNAVAILABLE";
            default -> "REQUEST_FAILED";
        };
        String message = StringUtils.hasText(exception.getReason()) ? exception.getReason() : "요청을 처리할 수 없어요";
        return ResponseEntity.status(exception.getStatusCode()).body(new MenuError(code, message));
    }

    /** @Valid 검사 실패 (이름 없음 · 가격 음수 · 월 범위 등). 첫 칸만 알려 준다 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<MenuError> invalidBody(MethodArgumentNotValidException exception) {
        String field = exception.getBindingResult().getFieldErrors().stream().findFirst().map(e -> e.getField()).orElse(null);
        String message = field == null ? "입력값을 확인해 주세요" : "입력값을 확인해 주세요: " + field;
        return ResponseEntity.badRequest().body(new MenuError("INVALID_REQUEST", message));
    }

    /** 본문 JSON 형식 오류 · 모르는 코드 값 (사이즈 VENTI 등), 경로 번호 형식 오류 */
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class, ServletRequestBindingException.class})
    public ResponseEntity<MenuError> unreadable() {
        return ResponseEntity.badRequest().body(new MenuError("INVALID_REQUEST", "요청 형식을 확인해 주세요"));
    }

    public record MenuError(String code, String message) {}
}
