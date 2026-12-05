package com.nansogong.dto;

import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * 매출 AI 분석 설정 저장 (#304). 꺼 둘 분류 전체를 보낸다 (빈 배열이면 모두 켬). 같은 값이 여러 번 있으면 하나로 본다
 */
public record AgentAnalysisSettingRequest(
        @NotNull List<AgentSalesAnalysisResult.@NotNull AnalysisCategory> disabledCategories
) {}
