package com.nansogong.exception;

import org.springframework.http.HttpStatus;

/**
 * 운영 분석(매출 AI 분석, #247) 업무 오류. GlobalExceptionHandler 가 { code, message } 로 응답한다.
 * 코드: 기간 · 값 오류 400 INVALID_REQUEST, 작업 없음 404 AGENT_JOB_NOT_FOUND, 작업 종류 · 상태가 맞지 않음 409 AGENT_JOB_CONFLICT
 */
public class AgentAnalysisException extends BusinessException {
    public AgentAnalysisException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static AgentAnalysisException invalid(String message) {
        return new AgentAnalysisException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
    }

    public static AgentAnalysisException conflict(String message) {
        return new AgentAnalysisException(HttpStatus.CONFLICT, "AGENT_JOB_CONFLICT", message);
    }

    public static AgentAnalysisException jobNotFound() {
        return new AgentAnalysisException(HttpStatus.NOT_FOUND, "AGENT_JOB_NOT_FOUND", "AI 작업을 찾을 수 없습니다");
    }
}
