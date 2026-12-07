package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.dto.SalesGroupBy;
import com.nansogong.dto.SalesSummaryResponse;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;
import com.nansogong.repository.AgentJobRepository;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AgentWeeklySalesAnalysisServiceTest {
    private final StoreService stores = mock(StoreService.class);
    private final IntegrationService integrations = mock(IntegrationService.class);
    private final SalesSummaryService sales = mock(SalesSummaryService.class);
    private final AgentJobRepository jobs = mock(AgentJobRepository.class);
    private final AgentJobStartService start = mock(AgentJobStartService.class);
    private final AgentWeeklySalesAnalysisService service = new AgentWeeklySalesAnalysisService(stores, integrations, sales,
            jobs, start, mock(AgentAnalysisService.class), mock(AppProperties.class));
    private final Instant monday = Instant.parse("2026-12-07T00:00:00Z");

    @Test
    void 한국_월요일_09시부터_직전_완료_주를_분석한다() {
        var p = AgentWeeklySalesAnalysisService.period(monday);
        assertThat(p.from()).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(p.to()).isEqualTo(LocalDate.of(2026, 12, 6));
        assertThat(p.compareFrom()).isEqualTo(LocalDate.of(2026, 11, 23));
        assertThat(p.compareTo()).isEqualTo(LocalDate.of(2026, 11, 29));
        service.run(1L, 2L, monday.minusSeconds(1));
        verifyNoInteractions(integrations, sales, start);
    }

    @Test
    void 일요일까지_수집_완료되지_않거나_판매가_없으면_AI를_시작하지_않는다() {
        connected();
        when(integrations.salesCompleteThrough(2L)).thenReturn(Optional.empty());
        service.run(1L, 2L, monday);
        verifyNoInteractions(start, sales);
        when(integrations.salesCompleteThrough(2L)).thenReturn(Optional.of(LocalDate.of(2026, 12, 6)));
        summary(0L);
        service.run(1L, 2L, monday);
        verifyNoInteractions(start);
    }

    @Test
    void 수집_완료된_기준_주_판매가_있으면_비교_주_자료와_무관하게_시작한다() {
        connected();
        when(integrations.salesCompleteThrough(2L)).thenReturn(Optional.of(LocalDate.of(2026, 12, 6)));
        summary(5L);
        service.run(1L, 2L, monday);
        var p = AgentWeeklySalesAnalysisService.period(monday);
        verify(start).startWeekly(2L, 1L, p.workflowKey(), p.requestParams(), monday);
    }

    private void connected() {
        when(integrations.getConnections(2L, IntegrationProvider.TOSS_PLACE)).thenReturn(List.of(
                new IntegrationConnectionResponse(3L, IntegrationProvider.TOSS_PLACE, IntegrationStatus.CONNECTED,
                        "test-store", null, null, null, null)));
    }

    private void summary(Long count) {
        var p = AgentWeeklySalesAnalysisService.period(monday);
        var totals = new SalesSummaryResponse.Totals(BigDecimal.ZERO, count, null, BigDecimal.ZERO, BigDecimal.ZERO);
        when(sales.getSummary(1L, 2L, p.from(), p.to(), SalesGroupBy.DAY, null, null)).thenReturn(
                new SalesSummaryResponse(p.from(), p.to(), SalesGroupBy.DAY, totals, null, List.of(), null, null, List.of()));
    }
}
