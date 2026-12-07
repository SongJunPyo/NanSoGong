package com.nansogong.dto;

import java.time.Instant;

/** targetPeriod는 이번 회차, analysis.result.period는 실제 표시 결과의 기간이다. 조회는 AI를 시작하지 않는다. */
public record AgentWeeklySalesAnalysisResponse(
        Status status, AgentSalesAnalysisResult.Period targetPeriod, AgentSalesAnalysisResult.Period comparePeriod,
        Instant scheduledFor, int attempts, Instant nextRetryAt, AgentJobResponse job,
        AgentSalesAnalysisResponse analysis, boolean fallbackToPreviousResult, Notification notification
) {
    public enum Status { SCHEDULED, WAITING_FOR_DATA, PENDING, RUNNING, SUCCESS, FAILED, INSUFFICIENT_DATA, NOT_CONNECTED }
    public record Notification(String id, String title, String description, String to, Instant createdAt) {}
}
