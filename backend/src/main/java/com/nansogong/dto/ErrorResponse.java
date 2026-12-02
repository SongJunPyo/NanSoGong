package com.nansogong.dto;

/**
 * 공용 오류 응답. 모든 API 는 오류를 이 모양으로 응답한다.
 * {@code message} 는 화면이 그대로 보여 주는 사장님용 문구다 (frontend.md 에러 표시).
 */
public record ErrorResponse(String code, String message) {}
