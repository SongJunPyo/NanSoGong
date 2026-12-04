package com.nansogong.dto;

import java.util.List;

/**
 * 매출 AI 분석 설정 (#304). 로그인한 회원의 이 매장 설정.
 *
 * @param disabledCategories 꺼 둔 분석 분류 (분류 정의 순서). 정한 적이 없으면 빈 배열 (모두 켬)
 */
public record AgentAnalysisSettingResponse(List<AgentSalesAnalysisResult.AnalysisCategory> disabledCategories) {}
