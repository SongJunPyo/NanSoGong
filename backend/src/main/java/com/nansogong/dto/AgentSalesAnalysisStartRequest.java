package com.nansogong.dto;

import com.nansogong.dto.AgentSalesAnalysisResult.ActionType;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

/**
 * 매출 AI 원인 분석 · 운영 제안 시작 (#247). 기간 규칙은 매출 보기와 같다 (양 끝 포함, 최대 366일).
 * compareFrom · compareTo 는 함께 지정하거나 함께 생략한다.
 */
public record AgentSalesAnalysisStartRequest(
        @NotNull LocalDate from,
        @NotNull LocalDate to,
        LocalDate compareFrom,
        LocalDate compareTo,
        AgentSalesAnalysisStage stage,
        @Size(max = 3) List<@NotNull ActionType> actionTypes,
        @Positive Long diagnosisJobId
) {
    public AgentSalesAnalysisStartRequest(LocalDate from, LocalDate to, LocalDate compareFrom, LocalDate compareTo) {
        this(from, to, compareFrom, compareTo, null, null, null);
    }
}
