package com.nansogong.dto;

import com.nansogong.model.HomeAnalysisMissing;
import com.nansogong.model.SuggestionStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 홈 AI 운영 분석 (#165, 화면용). 홈 브리핑의 aiAnalysis 칸과 시작 API 응답이 같은 모양이다.
 * 결과 · 진행 · 실패 · 오래됨을 구분한다. AI 가 연결되지 않았거나 실패해도 이전 결과(result)를 계속 준다.
 *
 * @param businessDate     오늘 (한국 날짜)
 * @param result           가장 최근 완료 결과 (오늘 것이 아닐 수 있다 → staleReason DATE_PASSED). 아직 없으면 null
 * @param resultJobId      그 결과를 만든 작업
 * @param resultFinishedAt 그 작업이 끝난 시각
 * @param runningJob       오늘 진행 중 작업. 없으면 null. 진행 상태는 GET …/agent/jobs/{jobId} 로 본다
 * @param failedJob        오늘 마지막 작업이 실패(기한 초과 포함)했고 그 뒤 완료된 결과가 없으면 그 작업. 아니면 null
 * @param stale            결과가 오래됨 (staleReason 이 있으면 true). 결과가 없으면 false
 * @param staleReason      DATE_PASSED 오늘 결과가 아니다 / DATA_CHANGED 결과를 만든 뒤 매출 · 재고 · 발주 자료나 발주 · 쿠폰 · 메뉴 제안이 바뀌었다(결정 포함) / 아니면 null
 */
public record AgentHomeAnalysisResponse(
        LocalDate businessDate,
        Result result,
        Long resultJobId,
        Instant resultFinishedAt,
        AgentJobResponse runningJob,
        AgentJobResponse failedJob,
        boolean stale,
        StaleReason staleReason
) {
    public enum StaleReason { DATE_PASSED, DATA_CHANGED }

    /** 저장된 결과. tasks 는 URGENT 먼저 (같은 긴급도는 저장 순서), 제안을 가리키면 그 제안의 지금 상태가 붙는다 */
    public record Result(
            OffsetDateTime dataAsOf,
            LocalDate businessDate,
            List<String> summary,
            List<Task> tasks,
            List<Conflict> conflicts,
            List<HomeAnalysisMissing> missing
    ) {}

    /** @param suggestionStatus 가리키는 제안의 지금 상태. suggestionId 가 없거나 제안이 사라졌으면 null */
    public record Task(
            AgentHomeAnalysisResult.TaskType type,
            AgentHomeAnalysisResult.Urgency urgency,
            String title,
            String reason,
            Long suggestionId,
            SuggestionStatus suggestionStatus
    ) {}

    /**
     * @param suggestionStatus        충돌 제안의 지금 상태 (분석 뒤 승인 · 반려됐을 수 있다)
     * @param relatedSuggestionStatus 함께 충돌하는 다른 제안(DUPLICATE)의 지금 상태 (#369). relatedSuggestionId 가 없거나 제안이 사라졌으면 null
     */
    public record Conflict(
            AgentHomeAnalysisResult.ConflictKind kind,
            Long suggestionId,
            SuggestionStatus suggestionStatus,
            Long relatedSuggestionId,
            SuggestionStatus relatedSuggestionStatus,
            String reason
    ) {}
}
