package com.nansogong.dto;

import com.nansogong.model.SuggestionType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;

/**
 * 매출 AI 분석 맥락 (GET /internal/ai-jobs/{jobId}/sales-analysis-context, #247). 예시: contracts/sales-analysis/context.response.json
 *
 * @param sales              매출 · 원가 · 비용 · 예상 이익 · 증감 · 부족한 자료 (매출 쪽 SalesAnalysisContextService.context 그대로)
 * @param pendingSuggestions 이 매장의 검토 대기 제안 (발주 · 쿠폰 · 메뉴, 최근 20개). 운영 제안(actions)은 이 번호만 가리킨다
 */
public record AgentSalesAnalysisContextResponse(SalesAnalysisContextResponse sales, List<PendingSuggestion> pendingSuggestions,
                                               Workflow workflow) {
    public AgentSalesAnalysisContextResponse(SalesAnalysisContextResponse sales, List<PendingSuggestion> pendingSuggestions) {
        this(sales, pendingSuggestions, null);
    }

    public record Workflow(AgentSalesAnalysisStage stage, List<AgentSalesAnalysisResult.ActionType> actionTypes,
                           Long diagnosisJobId, List<AgentSalesAnalysisResult.Cause> diagnosisCauses) {}

    @Schema(name = "AgentSalesAnalysisPendingSuggestion")
    public record PendingSuggestion(Long suggestionId, SuggestionType suggestionType, String title, String summary, LocalDate businessDate) {}
}
