package com.nansogong.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.nansogong.model.SalesAnalysisMissing;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 매출 AI 원인 분석 · 운영 제안 결과 (#247, scope SALES). Python 이 POST /internal/ai-jobs/{jobId}/analysis-result 로 보내고,
 * Spring 이 검증한 뒤 ai_job.result 에 이 모양 그대로 저장한다. 예시: contracts/sales-analysis/result.request.json
 * 개수 · 글자 수 한도는 화면 팝업에 맞춘 값이다 (가정, 화면 연결 #215 에서 바뀔 수 있다).
 *
 * @param dataAsOf      맥락에 반영된 매출 · 비용 자료의 기준 시각 (맥락 응답 값 그대로). 오래된 결과(stale) 판단에 쓴다
 * @param period        분석 기간. 작업을 시작할 때의 기간과 같아야 한다
 * @param comparePeriod 비교 기간. 작업에 비교 기간이 없으면 null
 * @param causes        관측된 변화와 함께 나타난 요인. 인과를 단정하지 않는다 (domain.md 운영 분석)
 * @param actions       운영 제안. 새 제안을 만들지 않고 이미 있는 제안을 suggestionId 로만 가리킨다
 * @param missing       부족한 자료 코드 (맥락의 missing 그대로). 모르는 코드는 400
 */
public record AgentSalesAnalysisResult(
        @NotNull OffsetDateTime dataAsOf,
        @NotNull @Valid Period period,
        @Valid Period comparePeriod,
        @NotNull @Size(max = 5) List<@NotNull @Valid Cause> causes,
        @NotNull @Size(max = 5) List<@NotNull @Valid Action> actions,
        @NotNull @Size(max = 50) List<@NotNull SalesAnalysisMissing> missing
) {
    public record Period(@NotNull LocalDate from, @NotNull LocalDate to) {}

    /**
     * @param observed 화면에 보일 한 문장. 숫자는 맥락 값만 쓴다 (Python 이 검사)
     * @param basis    무엇과 비교했는지 · 어느 자료인지
     * @param category 분석 분류 (#304). 새로 저장할 때는 필수다 (없으면 400). 이 칸을 넣기 전에 저장된 결과는 읽을 때 null 이다 (저장된 값을 읽을 때는 검증하지 않는다: toResult)
     */
    public record Cause(
            @NotBlank @Size(max = 200) String observed,
            @NotBlank @Size(max = 200) String basis,
            @NotNull CauseKind kind,
            @NotNull AnalysisCategory category
    ) {}

    /** OBSERVED 서버 수치로 확인한 변화 / POSSIBLE 함께 나타난 요인 (원인으로 단정하지 않음) */
    public enum CauseKind { OBSERVED, POSSIBLE }

    /**
     * @param suggestionId 가리키는 이 매장의 제안. 새 제안이 필요하면 null (화면은 해당 메뉴로 이동만 안내한다). REVIEW 는 항상 null
     * @param category     분석 분류 (#304). 새로 저장할 때는 필수다 (없으면 400). 이 칸을 넣기 전에 저장된 결과는 읽을 때 null 이다
     */
    public record Action(
            @NotNull ActionType type,
            @NotBlank @Size(max = 100) String title,
            @NotBlank @Size(max = 300) String reason,
            Long suggestionId,
            @NotNull AnalysisCategory category
    ) {}

    /** PURCHASE 발주 · COUPON 쿠폰 · MENU 메뉴 · REVIEW 자료 확인 · 보완 (가리킬 제안이 없다) */
    public enum ActionType { PURCHASE, COUPON, MENU, REVIEW }

    /**
     * 분석 분류 (#304). 회원이 분류별로 끄면 화면이 그 분류의 원인 · 제안을 숨긴다.
     * SALES_TREND 매출 추이 · COST_LABOR 비용 · 인건비 · PROMOTION 프로모션 · PURCHASE_INVENTORY 발주 · 재고 · CASH_FLOW 자금 흐름.
     * CASH_FLOW 는 맥락에 입출금 자료가 들어오기 전까지 Python 이 쓰지 않는다 (contracts/sales-analysis/README.md)
     */
    public enum AnalysisCategory {
        SALES_TREND, COST_LABOR, PROMOTION, PURCHASE_INVENTORY, CASH_FLOW;

        /** 분류 코드 문자열만 받는다. Jackson 기본값은 숫자를 순서로 읽어 0 이 SALES_TREND 가 된다 */
        @JsonCreator
        public static AnalysisCategory from(String code) {
            return valueOf(code);
        }
    }
}
