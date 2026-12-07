package com.nansogong.dto;

import com.nansogong.model.AgentAnalysisMode;
import java.util.List;

/** 회원 × 매장별 표시·수신 설정. 기본값은 모두 켬 · 골고루다. */
public record AgentAnalysisSettingResponse(List<AgentSalesAnalysisResult.AnalysisCategory> disabledCategories,
                                           AgentAnalysisMode mode) {}
