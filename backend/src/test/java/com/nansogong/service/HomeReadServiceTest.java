package com.nansogong.service;

import com.nansogong.dto.*;
import com.nansogong.exception.HomeEventLookupException;
import com.nansogong.exception.WeatherLookupException;
import com.nansogong.model.InventoryStockStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HomeReadServiceTest {
    private final StoreService stores = mock(StoreService.class);
    private final SalesSummaryService sales = mock(SalesSummaryService.class);
    private final WeatherService weather = mock(WeatherService.class);
    private final InventoryStockService stock = mock(InventoryStockService.class);
    private final PurchaseOrderService orders = mock(PurchaseOrderService.class);
    private final HomeHolidayService holidays = mock(HomeHolidayService.class);
    private final HomeEventService events = mock(HomeEventService.class);
    private final Instant now = Instant.parse("2026-12-31T15:00:00Z");
    private final HomeReadService homes = new HomeReadService(stores, sales, weather, stock, orders, holidays, events,
            Clock.fixed(now, ZoneOffset.UTC));

    @BeforeEach void defaults() {
        when(stores.getMine(1L, 2L)).thenReturn(new StoreResponse(2L, 1L, "private", "가게", "private", null, null, null,
                "우리 매장", null, null, Map.of(), List.of(), Map.of()));
        when(sales.getSummary(anyLong(), anyLong(), any(), any(), any(), any(), any())).thenReturn(
                new SalesSummaryResponse(null, null, SalesGroupBy.DAY, SalesSummaryResponse.Totals.NOT_RECEIVED,
                        null, List.of(), null, null, List.of()));
        when(weather.get(1L, 2L)).thenReturn(new WeatherResponse(2L, "KMA", true, null));
        when(holidays.get(anyLong(), anyLong(), anyInt(), anyInt(), any())).thenReturn(new HomeHolidayResponse(
                2L, "KASI", true, 2027, 1, now.minusSeconds(60), new PageImpl<>(List.of())));
        when(events.get(anyLong(), anyLong(), anyInt(), anyInt(), anyInt(), any())).thenReturn(new HomeEventResponse(
                2L, "TOUR_API", true, 2027, 1, 3000, now.minusSeconds(30), 0, new PageImpl<>(List.of())));
        when(orders.getOrders(anyLong(), anyLong(), any(), any())).thenReturn(new PageImpl<>(List.of()));
        when(stock.getStockSummaries(anyLong(), anyLong(), any(), any(), any(), any())).thenReturn(new PageImpl<>(List.of()));
    }

    @Test void usesTheKoreanDateAndLastWeeksFullDayAcrossTheYearBoundary() {
        var result = homes.overview(1L, 2L);
        assertThat(result.businessDate()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(result.timezone()).isEqualTo("Asia/Seoul");
        assertThat(result.storeName()).isEqualTo("우리 매장");
        assertThat(result.comparisonBasis()).isEqualTo("SAME_WEEKDAY_LAST_WEEK_FULL_DAY");
        verify(sales).getSummary(1L, 2L, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 1), SalesGroupBy.DAY,
                LocalDate.of(2026, 12, 25), LocalDate.of(2026, 12, 25));
    }

    @Test void aWeatherFailurePreservesSalesAndNeverIncludesTheProviderCause() {
        when(weather.get(1L, 2L)).thenThrow(new WeatherLookupException(HttpStatus.SERVICE_UNAVAILABLE,
                "WEATHER_UNAVAILABLE", "날씨를 조회할 수 없어요"));
        var result = homes.overview(1L, 2L);
        assertThat(result.sales().available()).isTrue();
        assertThat(result.weather().available()).isFalse();
        assertThat(result.weather().data()).isNull();
        assertThat(result.weather().error().code()).isEqualTo("WEATHER_UNAVAILABLE");
    }

    @Test void aSalesDatabaseFailurePreservesWeatherAndRedactsTheDatabaseMessage() {
        when(sales.getSummary(anyLong(), anyLong(), any(), any(), any(), any(), any()))
                .thenThrow(new DataAccessResourceFailureException("secret SQL"));
        var result = homes.overview(1L, 2L);
        assertThat(result.sales().available()).isFalse();
        assertThat(result.sales().error().message()).doesNotContain("secret");
        assertThat(result.weather().available()).isTrue();
    }

    @Test void anOwnershipFailureHappensBeforeAnyOtherLookup() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(stores).checkOwner(1L, 2L);
        assertThatThrownBy(() -> homes.overview(1L, 2L)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> homes.briefing(1L, 2L, 0, 20)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> homes.calendar(1L, 2L, 2027, 1, 3000, 0, 20)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(sales, weather, stock, orders, holidays, events);
    }

    @Test void aDownstreamOwnershipFailureIsNotTurnedIntoAPartialSuccess() {
        when(weather.get(1L, 2L)).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> homes.overview(1L, 2L)).isInstanceOf(ResponseStatusException.class);
    }

    @Test void unavailableInventoryIsNotZeroAndAServerSummaryDoesNotClaimAiWork() {
        when(stock.getStockSummaries(anyLong(), anyLong(), any(), any(), any(), any()))
                .thenThrow(new DataAccessResourceFailureException("private"));
        var result = homes.briefing(1L, 2L, 0, 20);
        assertThat(result.inventory().available()).isFalse();
        assertThat(result.inventory().data()).isNull();
        assertThat(result.receiving().available()).isTrue();
        assertThat(result.dataSummary()).hasSize(2);
        assertThat(result.dataSummary().getFirst()).doesNotContain("0개");
        assertThat(result.summarySource()).isEqualTo("SERVER_DATA");
        assertThat(result.aiAnalysis().available()).isFalse();
        assertThat(result.suggestions().available()).isFalse();
    }

    @Test void calendarSortsAndPagesAfterMergingAllSources() {
        when(holidays.get(anyLong(), anyLong(), anyInt(), anyInt(), any())).thenReturn(new HomeHolidayResponse(
                2L, "KASI", false, 2027, 1, now, new PageImpl<>(List.of(new HomeHolidayResponse.Holiday(LocalDate.of(2027, 1, 1), "신정")))));
        when(events.get(anyLong(), anyLong(), anyInt(), anyInt(), anyInt(), any())).thenReturn(new HomeEventResponse(
                2L, "TOUR_API", true, 2027, 1, 3000, now, 0,
                new PageImpl<>(List.of(event("late", 20), event("early", 2)))));
        var result = homes.calendar(1L, 2L, 2027, 1, 3000, 1, 1);
        assertThat(result.entries().getTotalElements()).isEqualTo(3);
        assertThat(result.entries().getContent()).extracting(HomeCalendarResponse.Entry::id).containsExactly("festival:early");
        assertThat(result.sources()).extracting(HomeCalendarResponse.Source::mock).containsExactly(false, true, false);
        assertThat(result.complete()).isTrue();
    }

    @Test void externalFailureIsVisibleEvenWhenTheRemainingCalendarHasNoEntries() {
        when(events.get(anyLong(), anyLong(), anyInt(), anyInt(), anyInt(), any())).thenThrow(
                new HomeEventLookupException(HttpStatus.SERVICE_UNAVAILABLE, "EVENT_UNAVAILABLE", "행사를 조회할 수 없어요"));
        var result = homes.calendar(1L, 2L, 2027, 1, 3000, 0, 20);
        assertThat(result.complete()).isFalse();
        assertThat(result.entries()).isEmpty();
        assertThat(result.sources().get(1).available()).isFalse();
        assertThat(result.sources().get(1).mock()).isNull();
        assertThat(result.sources().get(1).error().code()).isEqualTo("EVENT_UNAVAILABLE");
    }

    @Test void successfullyEmptySourcesAreDistinguishedFromFailure() {
        var result = homes.calendar(1L, 2L, 2027, 1, 3000, 0, 20);
        assertThat(result.complete()).isTrue();
        assertThat(result.entries()).isEmpty();
        assertThat(result.sources()).allMatch(HomeCalendarResponse.Source::available);
    }

    @Test void eventsWithoutCoordinatesMakeCompletenessExplicit() {
        when(events.get(anyLong(), anyLong(), anyInt(), anyInt(), anyInt(), any())).thenReturn(new HomeEventResponse(
                2L, "TOUR_API", false, 2027, 1, 3000, now, 3, new PageImpl<>(List.of())));
        var result = homes.calendar(1L, 2L, 2027, 1, 3000, 0, 20);
        assertThat(result.complete()).isFalse();
        assertThat(result.sources().get(1).omittedCount()).isEqualTo(3);
    }

    @Test void invalidDatesRadiusAndPageSizeFailBeforeLookingUpAnySource() {
        for (int[] args : List.of(new int[]{999, 1, 3000, 0, 20}, new int[]{2027, 13, 3000, 0, 20},
                new int[]{2027, 1, 0, 0, 20}, new int[]{2027, 1, 20001, 0, 20},
                new int[]{2027, 1, 3000, -1, 20}, new int[]{2027, 1, 3000, 0, 101})) {
            assertThatThrownBy(() -> homes.calendar(1L, 2L, args[0], args[1], args[2], args[3], args[4]))
                    .isInstanceOf(ResponseStatusException.class);
        }
        assertThatThrownBy(() -> homes.briefing(1L, 2L, 0, 0)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(holidays, events, orders, stock);
    }

    @Test void tooManyPendingOrdersAreNotSilentlyDroppedFromTheCalendar() {
        when(orders.getOrders(anyLong(), anyLong(), any(), any())).thenReturn(
                new PageImpl<>(List.of(order(1L, LocalDate.of(2027, 1, 1))), PageRequest.of(0, 100), 1001));
        var result = homes.calendar(1L, 2L, 2027, 1, 3000, 0, 20);
        assertThat(result.complete()).isFalse();
        assertThat(result.sources().get(2).error().code()).isEqualTo("HOME_CALENDAR_LIMIT_EXCEEDED");
        assertThat(result.entries()).isEmpty();
    }

    @Test void readsLaterOrderPagesBeforeFilteringTheCalendarMonth() {
        var old = java.util.stream.LongStream.rangeClosed(1, 100).mapToObj(id -> order(id, LocalDate.of(2026, 12, 1))).toList();
        when(orders.getOrders(anyLong(), anyLong(), any(), any())).thenReturn(
                new PageImpl<>(old, PageRequest.of(0, 100), 101),
                new PageImpl<>(List.of(order(101L, LocalDate.of(2027, 1, 4))), PageRequest.of(1, 100), 101));
        var result = homes.calendar(1L, 2L, 2027, 1, 3000, 0, 20);
        assertThat(result.entries().getContent()).extracting(HomeCalendarResponse.Entry::purchaseOrderId).containsExactly(101L);
        assertThat(result.complete()).isTrue();
    }

    @Test void concurrentOrderListChangesDoNotProduceACompleteCalendarWithDuplicateEntries() {
        var first = java.util.stream.LongStream.rangeClosed(1, 100).mapToObj(id -> order(id, LocalDate.of(2027, 1, 1))).toList();
        when(orders.getOrders(anyLong(), anyLong(), any(), any())).thenReturn(
                new PageImpl<>(first, PageRequest.of(0, 100), 101),
                new PageImpl<>(List.of(order(100L, LocalDate.of(2027, 1, 1))), PageRequest.of(1, 100), 101));
        var result = homes.calendar(1L, 2L, 2027, 1, 3000, 0, 20);
        assertThat(result.complete()).isFalse();
        assertThat(result.entries()).isEmpty();
        assertThat(result.sources().get(2).error().code()).isEqualTo("HOME_CALENDAR_DATA_CHANGED");
    }

    @Test void inventoryPrioritizesAllCheckTargetsBeforeTakingAPage() {
        when(stock.getStockSummaries(anyLong(), anyLong(), any(), any(), any(), any())).thenReturn(new PageImpl<>(List.of(
                stockItem(1L, InventoryStockStatus.NO_THRESHOLD), stockItem(2L, InventoryStockStatus.NOT_INITIALIZED),
                stockItem(3L, InventoryStockStatus.SHORTAGE), stockItem(4L, InventoryStockStatus.CHECK_NEEDED))));
        var result = homes.briefing(1L, 2L, 0, 1);
        assertThat(result.inventory().data().getTotalElements()).isEqualTo(4);
        assertThat(result.inventory().data().getContent()).extracting(InventoryStockSummaryResponse::itemId).containsExactly(4L);
    }

    private InventoryStockSummaryResponse stockItem(Long id, InventoryStockStatus status) {
        return new InventoryStockSummaryResponse(id, "품목" + id, null, null, null, null, null, true, status, null, null, null, null, null);
    }

    private HomeEventResponse.LocalEvent event(String id, int day) {
        return new HomeEventResponse.LocalEvent(id, "행사", LocalDate.of(2027, 1, day), LocalDate.of(2027, 1, day), "", 37, 127, 100);
    }

    private PurchaseOrderSummaryResponse order(Long id, LocalDate arrival) {
        return new PurchaseOrderSummaryResponse(id, 1L, "공급처", null, null, null, null, null, null, now, arrival, null, now);
    }
}
