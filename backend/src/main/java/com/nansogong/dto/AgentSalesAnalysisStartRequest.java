package com.nansogong.dto;

import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;

/**
 * 매출 AI 원인 분석 · 운영 제안 시작 (#247). 기간 규칙은 매출 보기와 같다 (양 끝 포함, 최대 366일).
 * compareFrom · compareTo 는 함께 지정하거나 함께 생략한다.
 */
public record AgentSalesAnalysisStartRequest(
        @NotNull LocalDate from,
        @NotNull LocalDate to,
        LocalDate compareFrom,
        LocalDate compareTo
) {}
