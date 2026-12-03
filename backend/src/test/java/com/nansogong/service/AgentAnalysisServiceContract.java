package com.nansogong.service;

import java.time.LocalDate;
import java.util.Map;

/** 계약 테스트(com.nansogong.contract)가 패키지 안 작업 입력 규칙(AgentAnalysisService.SalesPeriods · AgentHomeAnalysisService)을 쓰게 여는 테스트 전용 다리 */
public final class AgentAnalysisServiceContract {

    private AgentAnalysisServiceContract() {}

    public static Map<String, Object> salesRequestParams(LocalDate from, LocalDate to, LocalDate compareFrom, LocalDate compareTo) {
        return AgentAnalysisService.SalesPeriods.of(from, to, compareFrom, compareTo).requestParams();
    }

    /** 홈 분석 작업 입력 (#165, AgentHomeAnalysisService.requestParams) */
    public static Map<String, Object> homeRequestParams(LocalDate businessDate) {
        return AgentHomeAnalysisService.requestParams(businessDate);
    }
}
