package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.MenuForecastTarget;
import com.nansogong.service.AgentForecastClient.ForecastRequest;
import com.nansogong.service.AgentForecastInputService.ForecastMenu;
import com.nansogong.service.AgentForecastRunService.RunAllResult;
import com.nansogong.service.AgentForecastService.ForecastResponse;
import com.nansogong.service.AgentForecastService.SaveOutcome;
import com.nansogong.service.AgentForecastService.SaveResult;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AgentForecastRunService.runAll (#93): 모든 매장을 돌 때 매장 · 메뉴 · 휴무를 넘기는 방식과 실패 매장 처리.
 * 한 매장 실행(run) 자체는 AgentForecastRunFlowTest 가 실제 DB 로 확인한다.
 */
class AgentForecastRunServiceTest {

    static final Instant NOW = Instant.parse("2026-12-02T19:00:00Z");   // 한국 12-03 04:00
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    final AgentForecastInputService input = mock(AgentForecastInputService.class);
    final AgentForecastClient client = mock(AgentForecastClient.class);
    final AgentForecastService forecasts = mock(AgentForecastService.class);
    final StoreService stores = mock(StoreService.class);
    final MenuService menus = mock(MenuService.class);
    final AppProperties props = mock(AppProperties.class);
    final AgentForecastRunService service = new AgentForecastRunService(input, client, forecasts, stores, menus, props);

    @Test
    void AI_서비스가_설정되지_않았으면_매장을_보지_않는다() {
        when(props.aiService()).thenReturn(new AppProperties.AiService("", "", Duration.ofSeconds(30), Duration.ofMinutes(10)));

        assertThat(service.runAll(CLOCK)).isEqualTo(new RunAllResult(0, 0, 0));
        verifyNoInteractions(stores, menus, input, client);
    }

    @Test
    void 한_매장이_실패해도_다음_매장을_하고_메뉴와_휴무를_그대로_넘긴다() {
        configured();
        Map<Long, List<String>> closedDays = new LinkedHashMap<>();
        closedDays.put(1L, List.of());        // 메뉴를 읽다 오류
        closedDays.put(2L, List.of("mon"));   // 저장
        closedDays.put(3L, List.of());        // Python 호출 실패
        closedDays.put(4L, List.of());        // 판매를 받은 적 없음 → 부르지 않음
        closedDays.put(5L, List.of());        // 모든 메뉴가 INSUFFICIENT_DATA → 저장한 행 0 이라 저장 매장으로 세지 않음
        when(stores.closedDaysByStore()).thenReturn(closedDays);
        when(menus.forecastMenus(anyLong())).thenReturn(List.of(new MenuForecastTarget(10L, "커피"), new MenuForecastTarget(11L, null)));
        when(menus.forecastMenus(1L)).thenThrow(new IllegalStateException("DB 오류"));

        ForecastRequest saved = request(2L), failed = request(3L), empty = request(5L);
        when(input.build(eq(2L), any(), any(), any())).thenReturn(Optional.of(saved));
        when(input.build(eq(3L), any(), any(), any())).thenReturn(Optional.of(failed));
        when(input.build(eq(4L), any(), any(), any())).thenReturn(Optional.empty());
        when(input.build(eq(5L), any(), any(), any())).thenReturn(Optional.of(empty));
        ForecastResponse response = new ForecastResponse("lgbm-v2", NOW, List.of());
        when(client.forecast(saved)).thenReturn(new AgentForecastClient.Result(response, false, null));
        when(client.forecast(empty)).thenReturn(new AgentForecastClient.Result(response, false, null));
        when(client.forecast(failed)).thenReturn(new AgentForecastClient.Result(null, false, "BAD_REQUEST"));   // 4xx: 다시 보내지 않음
        when(forecasts.saveForecasts(eq(2L), any(), any(), any(), any(), eq(response))).thenReturn(new SaveResult(SaveOutcome.SAVED, 28));
        when(forecasts.saveForecasts(eq(5L), any(), any(), any(), any(), eq(response))).thenReturn(new SaveResult(SaveOutcome.SAVED, 0));

        assertThat(service.runAll(CLOCK)).isEqualTo(new RunAllResult(5, 1, 2));
        verify(input).build(2L, List.of(new ForecastMenu(10L, "커피"), new ForecastMenu(11L, null)), List.of("mon"), NOW);
        verify(input).build(eq(4L), any(), eq(List.of()), eq(NOW));
    }

    @Test
    void Python_이_연속으로_응답하지_않으면_나머지_매장은_건너뛴다() {
        configured();
        Map<Long, List<String>> closedDays = new LinkedHashMap<>();
        for (long id = 1; id <= 5; id++) {
            closedDays.put(id, List.of());
            when(input.build(eq(id), any(), any(), any())).thenReturn(Optional.of(request(id)));
        }
        when(stores.closedDaysByStore()).thenReturn(closedDays);
        when(menus.forecastMenus(anyLong())).thenReturn(List.of(new MenuForecastTarget(10L, "커피")));
        // 재시도까지 끝난 상태로 돌려준다 (retryable=false 라 run 이 기다리지 않는다)
        when(client.forecast(any())).thenReturn(new AgentForecastClient.Result(null, false, AgentAiClient.UNAVAILABLE));

        assertThat(service.runAll(CLOCK)).isEqualTo(new RunAllResult(3, 0, 3));
        verify(client, times(3)).forecast(any());
    }

    @Test
    void Python_을_부르지_않은_매장은_연속_횟수를_끊지_않는다() {
        configured();
        Map<Long, List<String>> closedDays = new LinkedHashMap<>();
        for (long id = 1; id <= 6; id++) {
            closedDays.put(id, List.of());
            // 홀수 매장은 Python 을 부르고, 짝수 매장은 판매를 받은 적 없어 부르지 않는다
            when(input.build(eq(id), any(), any(), any())).thenReturn(id % 2 == 1 ? Optional.of(request(id)) : Optional.empty());
        }
        when(stores.closedDaysByStore()).thenReturn(closedDays);
        when(menus.forecastMenus(anyLong())).thenReturn(List.of(new MenuForecastTarget(10L, "커피")));
        when(client.forecast(any())).thenReturn(new AgentForecastClient.Result(null, false, AgentAiClient.UNAVAILABLE));

        assertThat(service.runAll(CLOCK)).isEqualTo(new RunAllResult(5, 0, 3));   // 1 · 3 · 5 실패 뒤 6 은 보지 않는다
        verify(client, times(3)).forecast(any());
    }

    @Test
    void 남은_시간에_매장_하나를_다_마칠_수_없으면_멈춘다() {
        configured();   // 매장 하나 최악 = 3번 × (연결 3초 + 응답 30초) + 재시도 간격 2초 = 101초, 한 회차 25분
        Map<Long, List<String>> closedDays = new LinkedHashMap<>();
        for (long id = 1; id <= 4; id++) {
            closedDays.put(id, List.of());
            when(input.build(eq(id), any(), any(), any())).thenReturn(Optional.of(request(id)));
        }
        when(stores.closedDaysByStore()).thenReturn(closedDays);
        when(menus.forecastMenus(anyLong())).thenReturn(List.of(new MenuForecastTarget(10L, "커피")));
        MovingClock clock = new MovingClock(NOW);
        when(client.forecast(any())).thenAnswer(inv -> {
            clock.now = clock.now.plus(Duration.ofMinutes(12));   // 느리지만 정상인 응답
            return new AgentForecastClient.Result(null, false, "FORECAST_FAILED");
        });

        // 1번 0분 → 12분, 2번 12분 → 24분, 3번은 24분 + 101초 > 25분이라 시작하지 않는다
        assertThat(service.runAll(clock)).isEqualTo(new RunAllResult(2, 0, 2));
        verify(client, times(2)).forecast(any());
    }

    @Test
    void 서버가_멈추는_중이면_매장을_더_보지_않는다() {
        configured();
        when(stores.closedDaysByStore()).thenReturn(Map.of(1L, List.of()));
        Thread.currentThread().interrupt();
        try {
            assertThat(service.runAll(CLOCK)).isEqualTo(new RunAllResult(0, 0, 0));
        } finally {
            Thread.interrupted();   // 다음 테스트에 남기지 않는다
        }
        verifyNoInteractions(menus, input, client);
    }

    private void configured() {
        when(props.aiService()).thenReturn(new AppProperties.AiService("http://ai", "token", Duration.ofSeconds(30), Duration.ofMinutes(10)));
        AppProperties.External external = mock(AppProperties.External.class);
        when(external.connectTimeout()).thenReturn(Duration.ofSeconds(3));
        when(props.external()).thenReturn(external);
    }

    /** 테스트에서 시간을 직접 옮기는 시계 */
    static final class MovingClock extends Clock {
        Instant now;

        MovingClock(Instant now) {
            this.now = now;
        }

        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private static ForecastRequest request(Long storeId) {
        LocalDate day = LocalDate.of(2026, 12, 3);
        return new ForecastRequest(storeId, NOW, day.minusDays(28), day.minusDays(1), day, day.plusDays(13), List.of(), List.of());
    }
}
