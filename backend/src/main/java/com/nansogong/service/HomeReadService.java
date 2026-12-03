package com.nansogong.service;

import com.nansogong.dto.AgentHomeAnalysisResponse;
import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.HomeBriefingResponse;
import com.nansogong.dto.HomeCalendarResponse;
import com.nansogong.dto.HomeDataSection;
import com.nansogong.dto.HomeOverviewResponse;
import com.nansogong.dto.InventoryStockSummaryResponse;
import com.nansogong.dto.PurchaseOrderSummaryResponse;
import com.nansogong.dto.SalesGroupBy;
import com.nansogong.exception.HomeEventLookupException;
import com.nansogong.exception.HomeHolidayLookupException;
import com.nansogong.exception.HomeReadException;
import com.nansogong.exception.WeatherLookupException;
import com.nansogong.model.InventoryStockStatus;
import com.nansogong.model.PurchaseOrderStatus;
import com.nansogong.model.SuggestionStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.function.Supplier;

/** 홈 조회만 조합한다. 외부 호출 중 트랜잭션을 유지하거나 다른 도메인의 Entity/Repository를 읽지 않는다. */
@Slf4j
@Service
public class HomeReadService {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final List<PurchaseOrderStatus> OPEN_ORDERS = List.of(PurchaseOrderStatus.REQUESTED,
            PurchaseOrderStatus.ACCEPTED, PurchaseOrderStatus.SHIPPING, PurchaseOrderStatus.PARTIALLY_RECEIVED);
    private static final List<InventoryStockStatus> CHECK_STOCK = List.of(InventoryStockStatus.CHECK_NEEDED,
            InventoryStockStatus.SHORTAGE, InventoryStockStatus.NOT_INITIALIZED);
    private static final Sort ORDER_SORT = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
    private static final int CALENDAR_ORDER_LIMIT = 1_000;
    /** 브리핑의 운영 제안 칸에 넣는 결정 대기 제안 수. 전체는 제안 목록(GET …/agent/suggestions)에서 본다 */
    static final int SUGGESTION_SIZE = 5;
    private static final EnumSet<SuggestionStatus> WAITING_OWNER = EnumSet.of(SuggestionStatus.PENDING, SuggestionStatus.NEEDS_FIX);

    private final StoreService stores;
    private final SalesSummaryService sales;
    private final WeatherService weather;
    private final InventoryStockService stock;
    private final PurchaseOrderService orders;
    private final HomeHolidayService holidays;
    private final HomeEventService events;
    private final AgentHomeAnalysisService analysis;      // 에이전트 쪽 계약: 홈 AI 운영 분석 조회 (#165)
    private final AgentSuggestionService suggestions;     // 에이전트 쪽 계약: 사장님 제안 목록 (#142)
    private final Clock clock;

    @Autowired
    public HomeReadService(StoreService stores, SalesSummaryService sales, WeatherService weather,
                           InventoryStockService stock, PurchaseOrderService orders,
                           HomeHolidayService holidays, HomeEventService events,
                           AgentHomeAnalysisService analysis, AgentSuggestionService suggestions) {
        this(stores, sales, weather, stock, orders, holidays, events, analysis, suggestions, Clock.systemUTC());
    }

    HomeReadService(StoreService stores, SalesSummaryService sales, WeatherService weather,
                    InventoryStockService stock, PurchaseOrderService orders,
                    HomeHolidayService holidays, HomeEventService events,
                    AgentHomeAnalysisService analysis, AgentSuggestionService suggestions, Clock clock) {
        this.stores = stores; this.sales = sales; this.weather = weather; this.stock = stock;
        this.orders = orders; this.holidays = holidays; this.events = events;
        this.analysis = analysis; this.suggestions = suggestions; this.clock = clock;
    }

    public HomeOverviewResponse overview(Long memberId, Long storeId) {
        stores.checkOwner(memberId, storeId);
        var store = stores.getMine(memberId, storeId);
        Instant fetchedAt = clock.instant();
        LocalDate today = fetchedAt.atZone(SEOUL).toLocalDate();
        var salesData = load(() -> sales.getSummary(memberId, storeId, today, today, SalesGroupBy.DAY,
                today.minusWeeks(1), today.minusWeeks(1)), "HOME_SALES_UNAVAILABLE", "매출을 불러올 수 없어요");
        var weatherData = load(() -> weather.get(memberId, storeId), "HOME_WEATHER_UNAVAILABLE", "날씨를 불러올 수 없어요");
        return new HomeOverviewResponse(storeId, store.name(), today, SEOUL.getId(), fetchedAt,
                "SAME_WEEKDAY_LAST_WEEK_FULL_DAY", salesData, weatherData);
    }

    public HomeBriefingResponse briefing(Long memberId, Long storeId, int inventoryPage, int inventorySize,
                                         int receivingPage, int receivingSize) {
        stores.checkOwner(memberId, storeId);
        checkPage(inventoryPage, inventorySize);
        checkPage(receivingPage, receivingSize);
        Instant fetchedAt = clock.instant();
        var inventory = load(() -> stockPage(memberId, storeId, inventoryPage, inventorySize),
                "HOME_INVENTORY_UNAVAILABLE", "재고 현황을 불러올 수 없어요");
        var receiving = load(() -> orders.getOrders(memberId, storeId, OPEN_ORDERS, PageRequest.of(receivingPage, receivingSize, ORDER_SORT)),
                "HOME_RECEIVING_UNAVAILABLE", "미입고 발주를 불러올 수 없어요");
        List<String> summary = new ArrayList<>();
        summary.add(inventory.available() ? "재고 기록 확인 또는 발주 검토 대상이 " + inventory.data().getTotalElements() + "개 품목이에요."
                : "재고 정보를 확인하지 못했어요. 재고가 없는 것으로 판단하지 마세요.");
        summary.add(receiving.available() ? "입고가 완료되지 않은 발주가 " + receiving.data().getTotalElements() + "건이에요. 실제 도착 후 입고를 확인해 주세요."
                : "입고 대기 현황을 확인하지 못했어요.");
        return new HomeBriefingResponse(storeId, fetchedAt.atZone(SEOUL).toLocalDate(), fetchedAt, "SERVER_DATA", List.copyOf(summary),
                inventory, receiving, aiAnalysis(memberId, storeId),
                load(() -> suggestions.list(memberId, storeId, null, WAITING_OWNER, PageRequest.of(0, SUGGESTION_SIZE)),
                        "HOME_SUGGESTION_UNAVAILABLE", "운영 제안 목록을 불러올 수 없어요"));
    }

    /**
     * 홈 AI 운영 분석 칸 (#165). 결과가 없거나 AI 가 연결되지 않았어도 칸은 available 이다 (result · failedJob 으로 구분한다).
     * 조회 자체가 실패하면 그 칸만 unavailable 이고 홈의 다른 칸은 그대로 준다. 권한 실패는 감추지 않는다.
     */
    private HomeDataSection<AgentHomeAnalysisResponse> aiAnalysis(Long memberId, Long storeId) {
        try {
            return HomeDataSection.available(analysis.view(memberId, storeId));
        } catch (ResponseStatusException error) {
            if (error.getStatusCode().value() == 401 || error.getStatusCode().value() == 403) throw error;
            log.warn("홈 AI 운영 분석 조회 실패: storeId={}", storeId, error);
        } catch (RuntimeException error) {   // 저장된 결과를 읽지 못하는 경우 등. AI 쪽 문제로 홈이 실패하지 않게 한다
            log.warn("홈 AI 운영 분석 조회 실패: storeId={}", storeId, error);
        }
        return HomeDataSection.unavailable("HOME_AI_ANALYSIS_UNAVAILABLE", "AI 운영 분석을 불러올 수 없어요");
    }

    public HomeCalendarResponse calendar(Long memberId, Long storeId, int year, int month, int radiusMeters, int page, int size) {
        stores.checkOwner(memberId, storeId);
        checkPage(page, size);
        if (year < 1000 || year > 9999 || month < 1 || month > 12 || radiusMeters < 1 || radiusMeters > 20_000) {
            throw invalid();
        }
        Instant fetchedAt = clock.instant();
        YearMonth range = YearMonth.of(year, month);
        // 원천 service는 이미 전체 원천을 검증·수집한다. 그 결과 전체를 합친 뒤 홈 페이지를 자른다.
        Pageable all = PageRequest.of(0, Integer.MAX_VALUE);
        var holidayData = load(() -> holidays.get(memberId, storeId, year, month, all),
                "HOME_HOLIDAY_UNAVAILABLE", "공휴일을 불러올 수 없어요");
        var eventData = load(() -> events.get(memberId, storeId, year, month, radiusMeters, all),
                "HOME_EVENT_UNAVAILABLE", "주변 행사를 불러올 수 없어요");
        var deliveryData = load(() -> calendarOrders(memberId, storeId, range),
                "HOME_RECEIVING_UNAVAILABLE", "입고 예정일을 불러올 수 없어요");

        List<HomeCalendarResponse.Entry> entries = new ArrayList<>();
        List<HomeCalendarResponse.Source> sources = new ArrayList<>();
        if (holidayData.available()) {
            var data = holidayData.data();
            data.holidays().forEach(h -> entries.add(new HomeCalendarResponse.Entry("holiday:" + h.date() + ":" + h.name(),
                    "HOLIDAY", data.source(), data.mock(), h.name(), h.date(), h.date(), null, null)));
            sources.add(new HomeCalendarResponse.Source(data.source(), true, data.mock(), data.fetchedAt(), 0, null));
        } else sources.add(failedSource("KASI", holidayData));
        if (eventData.available()) {
            var data = eventData.data();
            data.events().forEach(e -> entries.add(new HomeCalendarResponse.Entry("festival:" + e.externalId(), "EVENT", data.source(),
                    data.mock(), e.title(), e.startDate(), e.endDate(), null, e.externalId())));
            sources.add(new HomeCalendarResponse.Source(data.source(), true, data.mock(), data.fetchedAt(), data.unlocatedEventCount(), null));
        } else sources.add(failedSource("TOUR_API", eventData));
        if (deliveryData.available()) {
            entries.addAll(deliveryData.data());
            sources.add(new HomeCalendarResponse.Source("PURCHASE_ORDER", true, false, fetchedAt, 0, null));
        } else sources.add(failedSource("PURCHASE_ORDER", deliveryData));
        entries.sort(Comparator.comparing(HomeCalendarResponse.Entry::startDate).thenComparing(HomeCalendarResponse.Entry::id));
        int from = (int) Math.min((long) page * size, entries.size());
        int to = Math.min(from + size, entries.size());
        boolean complete = sources.stream().allMatch(s -> s.available() && s.omittedCount() == 0);
        return new HomeCalendarResponse(storeId, year, month, radiusMeters, fetchedAt, complete,
                new PageImpl<>(entries.subList(from, to), PageRequest.of(page, size), entries.size()), List.copyOf(sources));
    }

    private List<HomeCalendarResponse.Entry> calendarOrders(Long memberId, Long storeId, YearMonth month) {
        List<HomeCalendarResponse.Entry> result = new ArrayList<>();
        var seen = new HashSet<Long>();
        Long expectedTotal = null;
        for (int page = 0; page < CALENDAR_ORDER_LIMIT / 100; page++) {
            Page<PurchaseOrderSummaryResponse> data = orders.getOrders(memberId, storeId, OPEN_ORDERS, PageRequest.of(page, 100, ORDER_SORT));
            if (data.getTotalElements() > CALENDAR_ORDER_LIMIT) {
                throw new HomeReadException(HttpStatus.SERVICE_UNAVAILABLE, "HOME_CALENDAR_LIMIT_EXCEEDED", "입고 예정 일정이 많아 조회할 수 없어요");
            }
            if (expectedTotal != null && expectedTotal != data.getTotalElements()
                    || data.stream().anyMatch(o -> !seen.add(o.id()))) {
                throw new HomeReadException(HttpStatus.SERVICE_UNAVAILABLE, "HOME_CALENDAR_DATA_CHANGED", "입고 일정이 변경됐어요. 다시 조회해 주세요");
            }
            expectedTotal = data.getTotalElements();
            data.stream().filter(o -> o.expectedArrival() != null && YearMonth.from(o.expectedArrival()).equals(month))
                    .forEach(o -> result.add(new HomeCalendarResponse.Entry("delivery:" + o.id(), "DELIVERY", "PURCHASE_ORDER", false,
                            "입고 예정 · " + o.supplierName(), o.expectedArrival(), o.expectedArrival(), o.id(), null)));
            if (!data.hasNext()) return result;
        }
        // 조회 중 목록이 늘어났어도 일부만 성공한 것처럼 반환하지 않는다.
        throw new HomeReadException(HttpStatus.SERVICE_UNAVAILABLE, "HOME_CALENDAR_LIMIT_EXCEEDED", "입고 예정 일정을 다시 조회해 주세요");
    }

    private Page<InventoryStockSummaryResponse> stockPage(Long memberId, Long storeId, int page, int size) {
        // 재고 service는 한 스냅샷에서 품목 전체를 계산한다. 페이지를 자르기 전에 모든 확인 대상을 우선순위로 정렬한다.
        var data = stock.getStockSummaries(memberId, storeId, null, true, CHECK_STOCK, PageRequest.of(0, Integer.MAX_VALUE));
        var sorted = data.stream().sorted(Comparator.comparingInt((InventoryStockSummaryResponse item) -> CHECK_STOCK.indexOf(item.status()))
                .thenComparing(InventoryStockSummaryResponse::name).thenComparing(InventoryStockSummaryResponse::itemId)).toList();
        int from = (int) Math.min((long) page * size, sorted.size());
        return new PageImpl<>(sorted.subList(from, Math.min(from + size, sorted.size())), PageRequest.of(page, size), sorted.size());
    }

    private HomeCalendarResponse.Source failedSource(String source, HomeDataSection<?> data) {
        return new HomeCalendarResponse.Source(source, false, null, null, 0, data.error());
    }

    private <T> HomeDataSection<T> load(Supplier<T> query, String fallbackCode, String fallbackMessage) {
        try { return HomeDataSection.available(query.get()); }
        catch (ResponseStatusException error) {
            // 권한 실패를 홈 일부 실패로 감추지 않는다.
            if (error.getStatusCode().value() == 401 || error.getStatusCode().value() == 403) throw error;
            String code = error instanceof WeatherLookupException e ? e.getCode()
                    : error instanceof HomeHolidayLookupException e ? e.getCode()
                    : error instanceof HomeEventLookupException e ? e.getCode()
                    : error instanceof HomeReadException e ? e.getCode() : fallbackCode;
            // 도메인에서 안전하게 정의한 오류만 표시한다. 그 밖의 원문은 노출하지 않는다.
            String message = error instanceof WeatherLookupException || error instanceof HomeHolidayLookupException
                    || error instanceof HomeEventLookupException || error instanceof HomeReadException ? error.getReason() : fallbackMessage;
            return HomeDataSection.unavailable(code, message);
        } catch (DataAccessException | CannotCreateTransactionException error) {
            return HomeDataSection.unavailable(fallbackCode, fallbackMessage);
        }
    }

    private void checkPage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw invalid();
    }

    private HomeReadException invalid() {
        return new HomeReadException(HttpStatus.BAD_REQUEST, "HOME_INVALID_REQUEST", "연도·월·반경·페이지(0 이상)·크기(1~100)를 확인해 주세요");
    }
}
