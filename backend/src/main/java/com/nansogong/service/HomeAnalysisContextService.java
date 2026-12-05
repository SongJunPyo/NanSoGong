package com.nansogong.service;

import com.nansogong.dto.HomeAnalysisContextResponse;
import com.nansogong.dto.HomeHolidayResponse;
import com.nansogong.dto.InventoryStockSummaryResponse;
import com.nansogong.dto.PurchaseOrderSummaryResponse;
import com.nansogong.dto.SalesGroupBy;
import com.nansogong.dto.SalesSummaryResponse;
import com.nansogong.dto.WeatherResponse;
import com.nansogong.model.HomeAnalysisMissing;
import com.nansogong.model.InventoryStockStatus;
import com.nansogong.model.PurchaseOrderStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 홈 AI 운영 분석 맥락 (#165). 홈 공개 응답 전체가 아니라 AI 에 필요한 집계 · 기준 시각 · 누락만 골라 담는다.
 * 각 원천은 그 도메인의 service 로만 읽는다 (domain.md 도메인 사이 메서드 계약). 읽지 못한 원천은 null + missing 코드로 남기고
 * 맥락 전체를 실패시키지 않는다. 권한 실패(401 · 403)는 감추지 않는다.
 *
 * 트랜잭션을 열지 않는다: 날씨 · 공휴일은 외부 호출이라 DB 연결을 잡은 채 부르지 않는다 (HomeReadService 와 같음).
 * 그래서 원천마다 다른 시점에 읽힌다. 자료 기준 시각(dataAsOf)을 숫자보다 먼저 읽어서, 읽는 도중 바뀐 자료는 결과가 오래된(stale) 쪽으로 보이게 한다.
 *
 * 자료 기준 시각 = 아래 중 가장 늦은 시각 (맥락 숫자를 바꿀 수 있는 자료가 마지막으로 바뀐 시각):
 * 매출 쪽 SalesAnalysisContextService.dataAsOf (오늘 · 지난주 같은 요일. 매장 비용 변경도 들어간다),
 * 사용 중인 재고 품목의 마지막 장부 변동 · 기준점 시각, 미입고 발주의 생성 · 주문 시각,
 * 매장 발주 · 발주 줄의 마지막 변경 시각 (PurchaseOrderService.lastChangedAt. 취소 · 줄 정리처럼 미입고 목록에서 빠지는 변경도 잡는다, #369 · #412).
 * 반영하지 못하는 것: 재고 운영 기준(발주 검토 기준)만 바뀐 것, 날씨 · 공휴일.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HomeAnalysisContextService {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static final String COMPARISON_BASIS = "SAME_WEEKDAY_LAST_WEEK_FULL_DAY";
    static final int HOLIDAY_DAYS = 7;

    private static final List<InventoryStockStatus> CHECK_STOCK = List.of(InventoryStockStatus.SHORTAGE,
            InventoryStockStatus.CHECK_NEEDED, InventoryStockStatus.NOT_INITIALIZED);
    private static final List<PurchaseOrderStatus> OPEN_ORDERS = List.of(PurchaseOrderStatus.REQUESTED,
            PurchaseOrderStatus.ACCEPTED, PurchaseOrderStatus.SHIPPING, PurchaseOrderStatus.PARTIALLY_RECEIVED);
    private static final Sort ORDER_SORT = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

    private final SalesSummaryService salesSummaryService;
    private final SalesAnalysisContextService salesAnalysisContextService;
    private final InventoryStockService inventoryStockService;
    private final PurchaseOrderService purchaseOrderService;
    private final WeatherService weatherService;
    private final HomeHolidayService homeHolidayService;

    /**
     * 홈 분석 맥락. memberId 는 작업을 시작한 사장님 (각 원천이 매장 권한을 확인한다).
     */
    public HomeAnalysisContextResponse context(Long memberId, Long storeId, LocalDate businessDate) {
        Set<HomeAnalysisMissing> missing = new LinkedHashSet<>();
        Instant readAt = Instant.now();

        // 기준 시각에 쓰는 자료를 숫자보다 먼저 읽는다 (재고 · 발주는 같은 읽기에서 목록과 기준 시각을 함께 뽑는다)
        Instant salesChangedAt = read(() -> salesChangedAt(storeId, businessDate));
        Instant purchaseChangedAt = read(() -> purchaseOrderService.lastChangedAt(storeId));
        List<InventoryStockSummaryResponse> stock = read(() -> activeStock(memberId, storeId));
        Page<PurchaseOrderSummaryResponse> orders = read(() -> openOrders(memberId, storeId));
        SalesSummaryResponse summary = read(() -> salesSummaryService.getSummary(memberId, storeId, businessDate, businessDate,
                SalesGroupBy.DAY, businessDate.minusWeeks(1), businessDate.minusWeeks(1)));
        WeatherResponse weather = read(() -> weatherService.get(memberId, storeId));
        List<HomeAnalysisContextResponse.Holiday> holidays = read(() -> holidays(memberId, storeId, businessDate));

        Instant changedAt = latest(salesChangedAt, purchaseChangedAt,
                stock == null ? null : stockChangedAt(stock), orders == null ? null : ordersChangedAt(orders));
        OffsetDateTime dataAsOf = (changedAt == null ? readAt.truncatedTo(ChronoUnit.MICROS) : changedAt).atZone(SEOUL).toOffsetDateTime();

        return new HomeAnalysisContextResponse(businessDate, SEOUL.getId(), dataAsOf,
                sales(summary, businessDate, missing), inventory(stock, missing), receiving(orders, missing),
                weather(weather, missing), holidaysOrMissing(holidays, missing), List.copyOf(missing));
    }

    /**
     * 지금 자료 기준 시각 (결과의 오래됨 판단용, context 의 dataAsOf 와 같은 기준). 반영된 자료가 하나도 없거나 읽지 못하면 null
     * (부르는 쪽은 null 이면 자료 변경으로는 오래되지 않은 것으로 본다).
     */
    public OffsetDateTime dataAsOf(Long memberId, Long storeId, LocalDate businessDate) {
        List<InventoryStockSummaryResponse> stock = read(() -> activeStock(memberId, storeId));
        Page<PurchaseOrderSummaryResponse> orders = read(() -> openOrders(memberId, storeId));
        Instant changedAt = latest(read(() -> salesChangedAt(storeId, businessDate)),
                read(() -> purchaseOrderService.lastChangedAt(storeId)),
                stock == null ? null : stockChangedAt(stock), orders == null ? null : ordersChangedAt(orders));
        return changedAt == null ? null : changedAt.atZone(SEOUL).toOffsetDateTime();
    }

    // ---- 원천 읽기 ----

    private Instant salesChangedAt(Long storeId, LocalDate businessDate) {
        OffsetDateTime at = salesAnalysisContextService.dataAsOf(storeId, businessDate, businessDate,
                businessDate.minusWeeks(1), businessDate.minusWeeks(1));
        return at == null ? null : at.toInstant();
    }

    /** 사용 중인 품목 전체 (기준 시각은 확인 대상에서 빠진 품목의 변동도 봐야 해서 상태로 거르지 않는다) */
    private List<InventoryStockSummaryResponse> activeStock(Long memberId, Long storeId) {
        return inventoryStockService.getStockSummaries(memberId, storeId, null, true, null, PageRequest.of(0, Integer.MAX_VALUE)).getContent();
    }

    /** 미입고 발주, 최근 순 첫 페이지 (전체 수는 totalElements. 가장 늦은 생성 시각도 첫 페이지에 있다) */
    private Page<PurchaseOrderSummaryResponse> openOrders(Long memberId, Long storeId) {
        return purchaseOrderService.getOrders(memberId, storeId, OPEN_ORDERS, PageRequest.of(0, HomeAnalysisContextResponse.LIST_LIMIT, ORDER_SORT));
    }

    private List<HomeAnalysisContextResponse.Holiday> holidays(Long memberId, Long storeId, LocalDate from) {
        LocalDate to = from.plusDays(HOLIDAY_DAYS - 1L);
        List<HomeAnalysisContextResponse.Holiday> result = new ArrayList<>();
        for (YearMonth month = YearMonth.from(from); !month.isAfter(YearMonth.from(to)); month = month.plusMonths(1)) {
            HomeHolidayResponse data = homeHolidayService.get(memberId, storeId, month.getYear(), month.getMonthValue(),
                    PageRequest.of(0, Integer.MAX_VALUE));
            data.holidays().stream()
                    .filter(h -> !h.date().isBefore(from) && !h.date().isAfter(to))
                    .forEach(h -> result.add(new HomeAnalysisContextResponse.Holiday(h.date(), h.name())));
        }
        result.sort(Comparator.comparing(HomeAnalysisContextResponse.Holiday::date).thenComparing(HomeAnalysisContextResponse.Holiday::name));
        return List.copyOf(result);
    }

    // ---- 골라 담기 ----

    private static HomeAnalysisContextResponse.Sales sales(SalesSummaryResponse s, LocalDate businessDate, Set<HomeAnalysisMissing> missing) {
        if (s == null) {
            missing.add(HomeAnalysisMissing.SALES_UNAVAILABLE);
            return null;
        }
        SalesSummaryResponse.Totals today = s.totals() == null ? SalesSummaryResponse.Totals.NOT_RECEIVED : s.totals();
        SalesSummaryResponse.Comparison c = s.comparison();
        SalesSummaryResponse.Totals compare = c == null || c.totals() == null ? SalesSummaryResponse.Totals.NOT_RECEIVED : c.totals();
        if (today.salesAmount() == null) {
            missing.add(HomeAnalysisMissing.SALES_NOT_RECEIVED);
        }
        if (compare.salesAmount() == null) {
            missing.add(HomeAnalysisMissing.COMPARE_SALES_NOT_RECEIVED);
        }
        return new HomeAnalysisContextResponse.Sales(COMPARISON_BASIS, businessDate.minusWeeks(1),
                today.salesAmount(), today.orderCount(), compare.salesAmount(), compare.orderCount(),
                c == null ? null : c.salesAmount(), c == null ? null : c.orderCount(), s.syncedUntil());
    }

    private static HomeAnalysisContextResponse.Inventory inventory(List<InventoryStockSummaryResponse> stock, Set<HomeAnalysisMissing> missing) {
        if (stock == null) {
            missing.add(HomeAnalysisMissing.INVENTORY_UNAVAILABLE);
            return null;
        }
        List<InventoryStockSummaryResponse> check = stock.stream()
                .filter(i -> CHECK_STOCK.contains(i.status()))
                .sorted(Comparator.comparingInt((InventoryStockSummaryResponse i) -> CHECK_STOCK.indexOf(i.status()))
                        .thenComparing(InventoryStockSummaryResponse::name).thenComparing(InventoryStockSummaryResponse::itemId))
                .toList();
        Map<InventoryStockStatus, Long> counts = check.stream().collect(Collectors.groupingBy(InventoryStockSummaryResponse::status, Collectors.counting()));
        long notInitialized = counts.getOrDefault(InventoryStockStatus.NOT_INITIALIZED, 0L);
        if (notInitialized > 0) {
            missing.add(HomeAnalysisMissing.INVENTORY_NOT_INITIALIZED);
        }
        List<HomeAnalysisContextResponse.Item> items = check.stream().limit(HomeAnalysisContextResponse.LIST_LIMIT)
                .map(i -> new HomeAnalysisContextResponse.Item(i.itemId(), i.name(), i.status(), i.unit(), i.estimatedQty(),
                        i.reorderPoint(), i.incomingQty(), i.expectedDepletionDate()))
                .toList();
        return new HomeAnalysisContextResponse.Inventory(check.size(), counts.getOrDefault(InventoryStockStatus.SHORTAGE, 0L),
                counts.getOrDefault(InventoryStockStatus.CHECK_NEEDED, 0L), notInitialized, items);
    }

    private static HomeAnalysisContextResponse.Receiving receiving(Page<PurchaseOrderSummaryResponse> orders, Set<HomeAnalysisMissing> missing) {
        if (orders == null) {
            missing.add(HomeAnalysisMissing.RECEIVING_UNAVAILABLE);
            return null;
        }
        return new HomeAnalysisContextResponse.Receiving(orders.getTotalElements(), orders.getContent().stream()
                .map(o -> new HomeAnalysisContextResponse.Order(o.id(), o.supplierName(), o.status(), o.expectedArrival()))
                .toList());
    }

    private static HomeAnalysisContextResponse.Weather weather(WeatherResponse w, Set<HomeAnalysisMissing> missing) {
        if (w == null || w.forecast() == null) {
            missing.add(HomeAnalysisMissing.WEATHER_UNAVAILABLE);
            return null;
        }
        WeatherResponse.Forecast f = w.forecast();
        return new HomeAnalysisContextResponse.Weather(w.source(), w.mock(), f.kind(), f.forecastAt(), f.temperatureC(),
                f.sky(), f.precipitationType(), f.precipitationProbability());
    }

    private static List<HomeAnalysisContextResponse.Holiday> holidaysOrMissing(List<HomeAnalysisContextResponse.Holiday> holidays,
                                                                               Set<HomeAnalysisMissing> missing) {
        if (holidays == null) {
            missing.add(HomeAnalysisMissing.HOLIDAY_UNAVAILABLE);
        }
        return holidays;
    }

    // ---- 기준 시각 ----

    private static Instant stockChangedAt(List<InventoryStockSummaryResponse> stock) {
        return latest(stock.stream().flatMap(i -> Stream.of(i.lastChangedAt(), i.baseAt())));
    }

    private static Instant ordersChangedAt(Page<PurchaseOrderSummaryResponse> orders) {
        return latest(orders.getContent().stream().flatMap(o -> Stream.of(o.createdAt(), o.orderedAt())));
    }

    private static Instant latest(Instant... values) {
        return latest(Stream.of(values));
    }

    private static Instant latest(Stream<Instant> values) {
        return values.filter(Objects::nonNull).map(t -> t.truncatedTo(ChronoUnit.MICROS)).max(Comparator.naturalOrder()).orElse(null);
    }

    /**
     * 원천 하나를 읽는다. 읽지 못하면 null (맥락의 missing 으로 남는다). 권한 실패(401 · 403)는 감추지 않는다.
     * 원문 오류는 AI 입력에 넣지 않고 로그에만 남긴다.
     */
    private static <T> T read(Supplier<T> query) {
        try {
            return query.get();
        } catch (ResponseStatusException e) {
            int status = e.getStatusCode().value();
            if (status == 401 || status == 403) {
                throw e;
            }
            log.info("홈 분석 맥락 원천을 읽지 못함: {}", e.getStatusCode());
            return null;
        } catch (DataAccessException | CannotCreateTransactionException e) {
            log.warn("홈 분석 맥락 원천을 읽지 못함", e);
            return null;
        }
    }
}
