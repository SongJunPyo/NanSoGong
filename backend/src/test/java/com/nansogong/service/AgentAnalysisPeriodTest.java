package com.nansogong.service;

import com.nansogong.dto.AgentSalesAnalysisResult;
import com.nansogong.model.SuggestionType;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 매출 분석 기간 · 업무 키 (#247). DB 없이 */
class AgentAnalysisPeriodTest {

    private static final LocalDate NOV_1 = LocalDate.of(2026, 11, 1);
    private static final LocalDate NOV_30 = LocalDate.of(2026, 11, 30);

    @Test
    void 업무_키는_날짜를_yyyyMMdd로_붙이고_비교_기간이_없으면_none() {
        String withCompare = AgentAnalysisService.SalesPeriods.of(NOV_1, NOV_30, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)).workflowKey();
        assertThat(withCompare).isEqualTo("sales-analysis:20261101-20261130:20261001-20261031");
        assertThat(withCompare).hasSizeLessThanOrEqualTo(64);   // db.md workflow_key 64자, 날짜가 고정 길이라 항상 50자
        assertThat(AgentAnalysisService.SalesPeriods.of(NOV_1, NOV_30, null, null).workflowKey())
                .isEqualTo("sales-analysis:20261101-20261130:none");
    }

    @Test
    void 기간은_양_끝_포함_366일까지_하루짜리도_된다() {
        LocalDate start = LocalDate.of(2025, 1, 1);
        AgentAnalysisService.SalesPeriods.of(start, start.plusDays(365), null, null);   // 366일
        AgentAnalysisService.SalesPeriods.of(NOV_1, NOV_1, NOV_1, NOV_1);               // 하루
        assertThatThrownBy(() -> AgentAnalysisService.SalesPeriods.of(start, start.plusDays(366), null, null))   // 367일
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> AgentAnalysisService.SalesPeriods.of(NOV_1, NOV_30, start, start.plusDays(366)))   // 비교 기간도 같은 한도
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> AgentAnalysisService.SalesPeriods.of(NOV_30, NOV_1, null, null))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> AgentAnalysisService.SalesPeriods.of(NOV_1, NOV_30, NOV_1, null))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void 기간_비교_기간은_어제까지만_된다() {
        LocalDate today = LocalDate.of(2026, 12, 3);
        AgentAnalysisService.SalesPeriods.of(NOV_1, today.minusDays(1), null, null).requireEnded(today);   // 어제까지
        assertThatThrownBy(() -> AgentAnalysisService.SalesPeriods.of(NOV_1, today, null, null).requireEnded(today))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode().value()).isEqualTo(400));
        assertThatThrownBy(() -> AgentAnalysisService.SalesPeriods.of(NOV_1, NOV_30, today, today).requireEnded(today))   // 비교 기간도
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void 작업_입력에서_다시_읽으면_같은_기간이고_틀린_입력은_409() {
        var periods = AgentAnalysisService.SalesPeriods.of(NOV_1, NOV_30, null, null);
        assertThat(AgentAnalysisService.SalesPeriods.from(periods.requestParams())).isEqualTo(periods);
        assertThat(periods.requestParams()).containsEntry("scope", "SALES").containsEntry("compareFrom", null);
        assertThatThrownBy(() -> AgentAnalysisService.SalesPeriods.from(Map.of("scope", "SALES", "from", "x", "to", "2026-11-30")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode().value()).isEqualTo(409));
    }

    @Test
    void 운영_제안_종류마다_가리킬_수_있는_제안_유형() {
        assertThat(AgentAnalysisService.suggestionTypeOf(AgentSalesAnalysisResult.ActionType.PURCHASE)).isEqualTo(SuggestionType.PURCHASE);
        assertThat(AgentAnalysisService.suggestionTypeOf(AgentSalesAnalysisResult.ActionType.COUPON)).isEqualTo(SuggestionType.COUPON);
        assertThat(AgentAnalysisService.suggestionTypeOf(AgentSalesAnalysisResult.ActionType.MENU)).isEqualTo(SuggestionType.MENU);
        assertThat(AgentAnalysisService.suggestionTypeOf(AgentSalesAnalysisResult.ActionType.REVIEW)).isNull();
    }
}
