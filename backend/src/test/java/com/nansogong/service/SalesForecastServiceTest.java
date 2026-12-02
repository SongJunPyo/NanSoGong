package com.nansogong.service;

import com.nansogong.dto.*;
import com.nansogong.model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SalesForecastServiceTest {
    final StoreService stores = mock(StoreService.class);
    final MenuService menus = mock(MenuService.class);
    final AgentForecastService forecasts = mock(AgentForecastService.class);
    final SalesSummaryService sales = mock(SalesSummaryService.class);
    final Instant now = Instant.parse("2026-11-14T15:00:00Z"); // 한국 11/15 00시
    final LocalDate today = LocalDate.of(2026, 11, 15);
    final SalesForecastService service = new SalesForecastService(stores, menus, forecasts, sales, Clock.fixed(now, ZoneOffset.UTC));

    @BeforeEach void setUp() {
        var first = menu(10, "1000"); var second = menu(20, "2000");
        when(menus.getMenus(1L, 2L)).thenReturn(List.of(first, second));
        when(forecasts.dailyForecasts(eq(2L), anyCollection(), any(), any())).thenReturn(List.of());
    }
    MenuResponse menu(long id, String price) {
        var m = mock(MenuResponse.class);
        when(m.id()).thenReturn(id); when(m.menuType()).thenReturn(MenuType.MENU);
        when(m.saleStatus()).thenReturn(MenuSaleStatus.ON_SALE); when(m.price()).thenReturn(new BigDecimal(price));
        return m;
    }
    AgentForecastService.DailyForecast row(long id, LocalDate date, String qty, Instant asOf) {
        return new AgentForecastService.DailyForecast(id, date, new BigDecimal(qty), new BigDecimal("999"), "placeholder-ma", asOf);
    }
    void rows(AgentForecastService.DailyForecast... values) {
        when(forecasts.dailyForecasts(eq(2L), anyCollection(), any(), any())).thenReturn(List.of(values));
    }
    void actual(BigDecimal amount, BigDecimal... days) {
        var buckets = java.util.stream.IntStream.range(0, days.length).mapToObj(i -> new SalesSummaryResponse.Bucket(today.minusDays(days.length - i), null, days[i], days[i] == null ? null : 0L)).toList();
        when(sales.getSummary(eq(1L), eq(2L), any(), any(), eq(SalesGroupBy.DAY), isNull(), isNull()))
                .thenReturn(new SalesSummaryResponse(today.minusDays(days.length), today.minusDays(1), SalesGroupBy.DAY,
                        new SalesSummaryResponse.Totals(amount, null, null, null, null), null, buckets, null, null, List.of()));
    }
    @Test void 소수_수량과_현재_가격을_곱하고_합계만_반올림한다() {
        rows(row(10, today, "10.25", now), row(20, today, "2.50", now));
        var result = service.get(1L, 2L, today, today);
        assertEquals(new BigDecimal("15250"), result.totals().forecastAmount());
        assertEquals(result.totals().forecastAmount(), result.totals().total());
        assertEquals("COMPLETE", result.status());
        assertEquals(today, result.today()); assertTrue(result.actual().isEmpty());
        assertTrue(result.limitations().contains("AGGREGATE_UNCERTAINTY_NOT_AVAILABLE"));
    }
    @Test void 기간_합계는_날짜별_표시액을_더하지_않고_마지막에_반올림한다() {
        var first = menu(10, "0.10"); var second = menu(20, "0.10");
        when(menus.getMenus(1L, 2L)).thenReturn(List.of(first, second));
        rows(row(10, today, "2.50", now), row(20, today, "2.50", now),
                row(10, today.plusDays(1), "2.50", now), row(20, today.plusDays(1), "2.50", now));
        var result = service.get(1L, 2L, today, today.plusDays(1));
        assertEquals(new BigDecimal("1"), result.forecast().getFirst().amount());
        assertEquals(new BigDecimal("1"), result.forecast().getLast().amount());
        assertEquals(new BigDecimal("1"), result.totals().forecastAmount());
    }
    @Test void 일부_메뉴_누락이면_전체는_null이고_확보한_메뉴_금액만_따로_준다() {
        rows(row(10, today, "10", now));
        var result = service.get(1L, 2L, today, today);
        assertNull(result.totals().forecastAmount()); assertNull(result.totals().total());
        assertEquals(new BigDecimal("10000"), result.totals().receivedForecastAmount());
        assertEquals(List.of(20L), result.forecast().getFirst().missingMenuIds());
        assertNull(result.forecast().getFirst().amount()); assertEquals("PARTIAL", result.status());
    }
    @Test void 저장된_날짜_밖은_늘리거나_0으로_채우지_않는다() {
        rows(row(10, today, "1", now), row(20, today, "1", now));
        var result = service.get(1L, 2L, today, today.plusDays(20));
        assertEquals(21, result.forecast().size()); assertEquals(1, result.coverage().completeForecastDays());
        assertNull(result.forecast().getLast().amount()); assertNull(result.forecast().getLast().receivedAmount());
        assertNull(result.totals().total()); assertEquals(today, result.coverage().availableForecastTo());
    }
    @Test void 실제_예측_0은_미확보와_다르다() {
        rows(row(10, today, "0", now), row(20, today, "0", now));
        var zero = service.get(1L, 2L, today, today);
        assertEquals(BigDecimal.ZERO, zero.totals().total()); assertEquals("COMPLETE", zero.status());
        rows(); var missing = service.get(1L, 2L, today, today);
        assertNull(missing.totals().total()); assertNull(missing.totals().receivedForecastAmount());
        assertEquals("UNAVAILABLE", missing.status());
    }
    @Test void 이전_실행과_혼합된_집계_시각을_보존한다() {
        rows(row(10, today, "1", now.minusSeconds(3 * 86400)), row(20, today, "1", now.minusSeconds(86400)));
        var result = service.get(1L, 2L, today, today);
        assertEquals(3L, result.forecast().getFirst().dataAgeDays());
        assertEquals(List.of("placeholder-ma"), result.modelVersions());
        assertTrue(result.limitations().containsAll(List.of("EARLIER_DATA_INCLUDED", "MIXED_DATA_AS_OF", "LATEST_RUN_STATUS_NOT_AVAILABLE")));
    }
    @Test void 삭제_판매중지_품절_옵션을_제외하고_판매중인_기본_메뉴만_조회한다() {
        var soldOut = menu(20, "2000"); when(soldOut.saleStatus()).thenReturn(MenuSaleStatus.SOLD_OUT);
        var inactive = menu(30, "3000"); when(inactive.saleStatus()).thenReturn(MenuSaleStatus.INACTIVE);
        var deleted = menu(40, "4000"); when(deleted.deletedAt()).thenReturn(now);
        var option = menu(50, "500"); when(option.menuType()).thenReturn(MenuType.OPTION);
        var selling = menu(10, "1000");
        when(menus.getMenus(1L, 2L)).thenReturn(List.of(selling, soldOut, inactive, deleted, option));
        rows(row(10, today, "1", now)); service.get(1L, 2L, today, today);
        verify(forecasts).dailyForecasts(2L, List.of(10L), today, today);
    }
    @Test void 판매중_메뉴가_없으면_0원_예측으로_만들지_않는다() {
        when(menus.getMenus(1L, 2L)).thenReturn(List.of());
        var result = service.get(1L, 2L, today, today);
        assertNull(result.totals().total()); assertTrue(result.limitations().contains("NO_ON_SALE_MENUS"));
        verifyNoInteractions(forecasts);
    }
    @Test void 미수신_실제_매출은_null이고_오늘은_실제와_예측에_겹치지_않는다() {
        actual(new BigDecimal("100"), new BigDecimal("100"), null);
        rows(row(10, today, "1", now), row(20, today, "1", now));
        var result = service.get(1L, 2L, today.minusDays(2), today);
        assertNull(result.totals().actualAmount()); assertNull(result.totals().total());
        assertEquals(new BigDecimal("100"), result.totals().receivedActualAmount());
        assertEquals(today.minusDays(1), result.actualThrough()); assertEquals(today, result.forecast().getFirst().date());
        assertEquals(1, result.coverage().receivedActualDays());
    }
    @Test void 과거_기간은_실제만_조회하고_현재_가격으로_과거_매출을_재계산하지_않는다() {
        actual(BigDecimal.ZERO, BigDecimal.ZERO);
        var result = service.get(1L, 2L, today.minusDays(1), today.minusDays(1));
        assertEquals(BigDecimal.ZERO, result.totals().total()); assertTrue(result.forecast().isEmpty());
        verifyNoInteractions(menus, forecasts);
    }
    @Test void 남의_매장은_의존_조회_전에_막고_기간은_366일까지다() {
        doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN)).when(stores).checkOwner(9L, 2L);
        assertThrows(ResponseStatusException.class, () -> service.get(9L, 2L, today, today));
        verifyNoInteractions(menus, forecasts, sales);
        assertThrows(ResponseStatusException.class, () -> service.get(1L, 2L, today, today.minusDays(1)));
        assertThrows(ResponseStatusException.class, () -> service.get(1L, 2L, today, today.plusDays(366)));
    }
}
