package com.nansogong.service;

import com.nansogong.dto.SalesGroupBy;
import com.nansogong.repository.SalesOrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** AI·홈·예측의 기존 조회가 대시보드 집계의 지연/실패에 의존하지 않게 한다. */
class SalesSummaryServiceTest {
    final StoreService stores = mock(StoreService.class);
    final IntegrationService integrations = mock(IntegrationService.class);
    final SalesOrderRepository orders = mock(SalesOrderRepository.class);
    final SalesSummaryService service = new SalesSummaryService(stores, integrations, orders);
    final LocalDate day = LocalDate.of(2026, 11, 2);

    @BeforeEach void setUp() {
        var row = mock(SalesOrderRepository.SalesSum.class);
        when(row.getBucket()).thenReturn(day.toString());
        when(row.getSalesAmount()).thenReturn(BigDecimal.TEN);
        when(row.getGrossAmount()).thenReturn(BigDecimal.TEN);
        when(row.getDiscountAmount()).thenReturn(BigDecimal.ZERO);
        when(row.getOrderCount()).thenReturn(1L);
        when(orders.sumByBusinessDate(anyLong(), any(), any(), any())).thenReturn(List.of(row));
        when(orders.findFirstBusinessDate(2L)).thenReturn(day.toString());
    }

    @Test void 기본조회는_결제유형평균_집계가_실패해도_영향받지않는다() {
        when(orders.sumPaymentsByPeriod(anyLong(), any(), any(), any())).thenThrow(new IllegalStateException("payment unavailable"));
        when(orders.sumByKoreanHour(anyLong(), any(), any(), any())).thenThrow(new IllegalStateException("hour unavailable"));
        when(orders.countByOrderType(anyLong(), any(), any(), any())).thenThrow(new IllegalStateException("types unavailable"));
        var result = service.getSummary(1L, 2L, day, day, SalesGroupBy.DAY, day.minusDays(1), day.minusDays(1));
        assertEquals(BigDecimal.TEN.setScale(0), result.totals().salesAmount());
        assertEquals(1, result.trend().size());
        assertNull(result.overview());
        assertNull(result.payments());
        verify(stores).checkOwner(1L, 2L);
        verify(orders, never()).sumPaymentsByPeriod(anyLong(), any(), any(), any());
        verify(orders, never()).sumByKoreanHour(anyLong(), any(), any(), any());
        verify(orders, never()).countByOrderType(anyLong(), any(), any(), any());
    }

    @Test void 기본조회도_시간대가_명시되면_해당추이는_조회한다() {
        var result = service.getSummary(1L, 2L, day, day, SalesGroupBy.HOUR, null, null);
        assertEquals(24, result.trend().size());
        verify(orders).sumByKoreanHour(eq(2L), eq(day), eq(day), any());
        verify(orders, never()).sumPaymentsByPeriod(anyLong(), any(), any(), any());
        verify(orders, never()).countByOrderType(anyLong(), any(), any(), any());
    }

    @Test void 하루상세의_판매와비교와시간대와결제는_한번읽은시각을_공유한다() {
        Clock clock = mock(Clock.class);
        Instant asOf = Instant.parse("2026-12-04T04:00:00Z");
        when(clock.instant()).thenReturn(asOf, asOf.plusSeconds(7200));
        new SalesSummaryService(stores, integrations, orders, clock).getDay(1L, 2L, day);
        verify(clock, times(1)).instant();
        verify(orders).sumByBusinessDate(2L, day, day, asOf);
        verify(orders).sumByBusinessDate(2L, day.minusDays(1), day.minusDays(1), asOf);
        verify(orders).sumByBusinessDate(2L, day.minusWeeks(1), day.minusWeeks(1), asOf);
        verify(orders).sumByKoreanHour(2L, day, day, asOf);
        verify(orders).sumPaymentsByMethod(2L, day, asOf);
    }

    @Test void 재고_주문_유형_판매는_메뉴와_매장_전체를_함께_센다() {
        var dineIn = orderTypeRow(10L, "DINE_IN", 20L);
        var takeout = orderTypeRow(10L, "TAKEOUT", 20L);
        var unknown = orderTypeRow(10L, "UNKNOWN", 10L);
        var unmapped = orderTypeRow(null, "DELIVERY", 2L);
        when(orders.sumByMenuAndOrderType(2L, day.minusDays(27), day))
                .thenReturn(List.of(dineIn, takeout, unknown, unmapped));

        var mix = service.orderTypeMix(2L, day.minusDays(27), day);

        assertEquals(new SalesSummaryService.OrderTypeCounts(20, 20, 10), mix.menus().get(10L));
        assertEquals(new SalesSummaryService.OrderTypeCounts(20, 22, 10), mix.store());
    }

    private static SalesOrderRepository.MenuOrderTypeSum orderTypeRow(Long menuId, String type, Long quantity) {
        var row = mock(SalesOrderRepository.MenuOrderTypeSum.class);
        when(row.getMenuId()).thenReturn(menuId);
        when(row.getOrderType()).thenReturn(type);
        when(row.getQuantity()).thenReturn(quantity);
        return row;
    }
}
