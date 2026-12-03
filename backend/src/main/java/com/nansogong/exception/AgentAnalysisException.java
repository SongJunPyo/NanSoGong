package com.nansogong.exception;

import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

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

    /**
     * 다른 서비스가 던진 ResponseStatusException(매장 권한 · AI 접수 실패)을 { code, message } 로 바꾼다 (#165 PR #308 리뷰).
     * 코드는 매출 분석(AgentAnalysisExceptionHandler)과 같다: 403 FORBIDDEN, 그 밖 REQUEST_FAILED. 상태 · 문구는 그대로 둔다.
     */
    public static AgentAnalysisException from(ResponseStatusException exception) {
        HttpStatus status = HttpStatus.valueOf(exception.getStatusCode().value());
        String code = status == HttpStatus.FORBIDDEN ? "FORBIDDEN" : "REQUEST_FAILED";
        String message = StringUtils.hasText(exception.getReason()) ? exception.getReason() : "요청을 처리할 수 없어요";
        return new AgentAnalysisException(status, code, message);
    }

    public static AgentAnalysisException jobNotFound() {
        return new AgentAnalysisException(HttpStatus.NOT_FOUND, "AGENT_JOB_NOT_FOUND", "AI 작업을 찾을 수 없습니다");
    }
}
