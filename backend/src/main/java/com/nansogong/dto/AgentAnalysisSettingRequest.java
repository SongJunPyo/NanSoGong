package com.nansogong.dto;

import com.nansogong.model.AgentAnalysisMode;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** mode를 생략한 기존 클라이언트는 저장된 모드를 유지한다. */
public record AgentAnalysisSettingRequest(
        @NotNull List<AgentSalesAnalysisResult.@NotNull AnalysisCategory> disabledCategories,
        AgentAnalysisMode mode
) {}
