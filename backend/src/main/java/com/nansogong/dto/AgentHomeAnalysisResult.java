package com.nansogong.dto;

import com.nansogong.model.HomeAnalysisMissing;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 홈 AI 운영 분석 결과 (#165, scope HOME). Python 이 POST /internal/ai-jobs/{jobId}/home-analysis-result 로 보내고,
 * Spring 이 검증한 뒤 ai_job.result 에 이 모양 그대로 저장한다. 예시: contracts/home-analysis/result.request.json
 * 개수 · 글자 수 한도는 홈 카드 크기에 맞춘 값이다 (가정, 홈 화면 연결에서 바뀔 수 있다).
 *
 * @param dataAsOf     맥락의 dataAsOf 그대로. 오래된 결과(stale) 판단에 쓴다
 * @param businessDate 분석 기준 한국 날짜. 작업 입력과 같아야 한다
 * @param summary      오늘의 요약, 1 ~ 3줄. 숫자는 맥락 값만 쓴다 (Python 이 검사)
 * @param tasks        처리할 일, 최대 5개. 화면은 URGENT 를 먼저 보여 준다
 * @param conflicts    검토 대기 제안 사이 · 제안과 재고 사이의 충돌 표시, 최대 5개. 승인을 막지 않는다 (표시만)
 * @param missing      부족한 자료 코드 (맥락의 missing 그대로). 모르는 코드는 400
 */
public record AgentHomeAnalysisResult(
        @NotNull OffsetDateTime dataAsOf,
        @NotNull LocalDate businessDate,
        @NotNull @Size(min = 1, max = 3) List<@NotBlank @Size(max = 100) String> summary,
        @NotNull @Size(max = 5) List<@NotNull @Valid Task> tasks,
        @NotNull @Size(max = 5) List<@NotNull @Valid Conflict> conflicts,
        @NotNull @Size(max = 20) List<@NotNull HomeAnalysisMissing> missing
) {
    /**
     * @param suggestionId 가리키는 이 매장의 제안 (PURCHASE · COUPON · MENU 만). 새 제안이 필요하거나 다른 종류면 null
     */
    public record Task(
            @NotNull TaskType type,
            @NotNull Urgency urgency,
            @NotBlank @Size(max = 100) String title,
            @NotBlank @Size(max = 300) String reason,
            Long suggestionId
    ) {}

    /**
     * PURCHASE 발주 · COUPON 쿠폰 · MENU 메뉴 (제안을 가리킬 수 있다) /
     * RECEIVING 입고 확인 · INVENTORY 재고 기록 확인 · REVIEW 자료 확인 · 보완 (가리킬 제안이 없다, 화면은 해당 탭으로 이동)
     */
    public enum TaskType { PURCHASE, COUPON, MENU, RECEIVING, INVENTORY, REVIEW }

    /** URGENT 오늘 처리할 일 / NORMAL 그 밖 */
    public enum Urgency { URGENT, NORMAL }

    /**
     * @param suggestionId        충돌이 있는 이 매장의 제안 (PURCHASE · COUPON · MENU)
     * @param relatedSuggestionId 함께 충돌하는 다른 제안 (DUPLICATE 일 때). 없으면 null
     * @param reason              화면에 보일 이유. 숫자는 맥락 값만 쓴다
     */
    public record Conflict(
            @NotNull ConflictKind kind,
            @NotNull Long suggestionId,
            Long relatedSuggestionId,
            @NotBlank @Size(max = 300) String reason
    ) {}

    /** STOCK_SHORTAGE 부족 · 확인 대상 재료를 더 쓰는 제안 / DUPLICATE 같은 목적 · 대상이 겹치는 제안 */
    public enum ConflictKind { STOCK_SHORTAGE, DUPLICATE }
}
