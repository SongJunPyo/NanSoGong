package com.nansogong.dto;

import com.nansogong.model.SuggestionStatus;
import com.nansogong.model.SuggestionType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;

/**
 * 홈 AI 운영 분석 맥락 (GET /internal/ai-jobs/{jobId}/home-analysis-context, #165). 예시: contracts/home-analysis/context.response.json
 *
 * @param home               홈 쪽 맥락 (HomeAnalysisContextService.context 그대로)
 * @param pendingSuggestions 이 매장의 사장님 결정 대기 제안 (발주 · 쿠폰 · 메뉴, PENDING · NEEDS_FIX, 최대 20개). tasks · conflicts 는 이 번호만 가리킨다
 */
public record AgentHomeAnalysisContextResponse(HomeAnalysisContextResponse home, List<PendingSuggestion> pendingSuggestions) {

    @Schema(name = "AgentHomeAnalysisPendingSuggestion")
    public record PendingSuggestion(Long suggestionId, SuggestionType suggestionType, SuggestionStatus status, String title,
                                    String summary, LocalDate businessDate) {}
}
