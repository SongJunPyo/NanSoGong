package com.nansogong.dto;

import com.nansogong.model.SalesAnalysisMissing;
import com.nansogong.model.SuggestionStatus;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 매출 AI 분석 결과 조회 (#247, 화면용). 같은 기간 · 비교 기간(같은 업무 키)의 가장 최근 완료 결과와 진행 중 작업을 함께 준다.
 * 재생성 중이거나 새 작업이 실패해도 이전 결과(result)를 계속 보여 준다.
 *
 * @param result           가장 최근 완료 결과. 아직 없으면 null
 * @param resultJobId      그 결과를 만든 작업
 * @param resultFinishedAt 그 작업이 끝난 시각
 * @param runningJob       진행 중 작업. 없으면 null. 진행 상태는 GET …/agent/jobs/{jobId} 로 본다
 * @param stale            결과가 오래됨: 결과를 만든 뒤 매출 · 비용 자료가 바뀌었다 (지금 자료 기준 시각 &gt; result.dataAsOf). 결과가 없으면 false
 */
public record AgentSalesAnalysisResponse(
        Result result,
        Long resultJobId,
        Instant resultFinishedAt,
        AgentJobResponse runningJob,
        boolean stale
) {
    /** 저장된 결과 + 운영 제안마다 그 제안의 지금 상태 */
    public record Result(
            OffsetDateTime dataAsOf,
            AgentSalesAnalysisResult.Period period,
            AgentSalesAnalysisResult.Period comparePeriod,
            List<AgentSalesAnalysisResult.Cause> causes,
            List<Action> actions,
            List<SalesAnalysisMissing> missing
    ) {}

    /**
     * @param suggestionStatus 가리키는 제안의 지금 상태 (분석 뒤 승인 · 반려됐을 수 있다). suggestionId 가 없거나 제안이 사라졌으면 null
     */
    public record Action(
            AgentSalesAnalysisResult.ActionType type,
            String title,
            String reason,
            Long suggestionId,
            SuggestionStatus suggestionStatus
    ) {}
}
