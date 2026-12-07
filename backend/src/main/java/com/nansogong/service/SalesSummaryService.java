package com.nansogong.service;

import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.dto.SalesCalendarResponse;
import com.nansogong.dto.SalesDayResponse;
import com.nansogong.dto.SalesHourSales;
import com.nansogong.dto.SalesMenuFirstSale;
import com.nansogong.dto.SalesMenuSales;
import com.nansogong.dto.SalesPaymentSummaryResponse;
import com.nansogong.dto.SalesPaymentSummaryResponse.Status;
import com.nansogong.dto.SalesGroupBy;
import com.nansogong.dto.SalesSummaryResponse;
import com.nansogong.dto.SalesSummaryResponse.Bucket;
import com.nansogong.dto.SalesSummaryResponse.Change;
import com.nansogong.dto.SalesSummaryResponse.Comparison;
import com.nansogong.dto.SalesSummaryResponse.Totals;
import com.nansogong.dto.SalesWeekdaySales;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.SalesOrderType;
import com.nansogong.repository.SalesOrderRepository;
import com.nansogong.repository.SalesOrderRepository.SalesSum;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * 매출 조회 (구현-5-1 · 5-2, UF-17 1 ~ 4단계). 계산 기준은 docs/rules/domain.md 매출 집계 (#52).
 * - 날짜는 원래 주문의 영업일(business_date)이다. 나중에 들어온 취소도 원래 영업일 매출에서 뺀다
 * - 받지 못한 날은 0 으로 채우지 않고 null 로 준다 (받은 범위: 첫 판매일 ~ POS 마지막 동기화, 입출금 조회와 같은 방식)
 * - 합계는 반올림하지 않은 날짜별 합을 더한 뒤 마지막에 원 단위로 반올림한다
 * TODO: 공용 BusinessException 이 생기면 ResponseStatusException 을 업무 예외로 바꾼다.
 */
@Service
public class SalesSummaryService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 한 번에 조회할 수 있는 최대 일수 (1년 + 윤일, 입출금 조회와 같음) */
    static final int MAX_DAYS = 366;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final StoreService storeService;
    private final IntegrationService integrationService;     // 연동은 service 로만 부른다
    private final SalesOrderRepository salesOrderRepository;
    private final Clock clock;

    @Autowired
    public SalesSummaryService(StoreService storeService, IntegrationService integrationService, SalesOrderRepository salesOrderRepository) {
        this(storeService, integrationService, salesOrderRepository, Clock.systemUTC());
    }

    public SalesSummaryService(StoreService storeService, IntegrationService integrationService, SalesOrderRepository salesOrderRepository, Clock clock) {
        this.storeService = storeService;
        this.integrationService = integrationService;
        this.salesOrderRepository = salesOrderRepository;
        this.clock = clock;
    }


    /**
     * 메뉴 분석(#116, 메뉴 쪽)이 부른다: 기간 판매를 (POS 연동, POS 메뉴 코드)별로 → 판매량 · 매출(반올림 전) · 마지막 POS 이름,
     * 그리고 그 기간에 받은 날 수 (받지 못한 날을 0 으로 보지 않게, 매출 집계 10). 서버 안에서 부르는 함수라 checkOwner · 기간 검사는 부르는 쪽이 한다.
     */
    @Transactional(readOnly = true)
    public SalesMenuSales sumByPosMenu(Long storeId, LocalDate from, LocalDate to) {
        Received received = received(storeId);
        Period period = period(storeId, from, to, received);
        int receivedDays = (int) period.days().stream().filter(day -> day.sum() != null).count();
        List<SalesMenuSales.Line> menus = salesOrderRepository.sumByPosMenuCode(storeId, from, to).stream()
                .map(row -> new SalesMenuSales.Line(row.getIntegrationId(), row.getPosMenuCode(), row.getPosName(),
                        row.getQuantity(), row.getSalesAmount()))
                .toList();
        return new SalesMenuSales(received.from(), received.syncedUntil(), receivedDays, period.days().size(), menus);
    }

    /** 재고 운영 기준용 순판매량. 줄 주문 유형을 우선하고 없으면 주문 유형을 따른다. 권한과 기간은 부르는 쪽이 확인한다. */
    @Transactional(readOnly = true)
    public MenuOrderTypeMix orderTypeMix(Long storeId, LocalDate from, LocalDate to) {
        Map<Long, OrderTypeCounts> menus = new LinkedHashMap<>();
        OrderTypeCounts store = OrderTypeCounts.EMPTY;
        for (SalesOrderRepository.MenuOrderTypeSum row : salesOrderRepository.sumByMenuAndOrderType(storeId, from, to)) {
            long quantity = row.getQuantity();
            if (quantity <= 0) {
                continue;
            }
            SalesOrderType type = SalesOrderType.valueOf(row.getOrderType());
            store = store.add(type, quantity);
            if (row.getMenuId() != null) {
                menus.merge(row.getMenuId(), OrderTypeCounts.EMPTY.add(type, quantity), OrderTypeCounts::plus);
            }
        }
        return new MenuOrderTypeMix(Map.copyOf(menus), store);
    }

    public record MenuOrderTypeMix(Map<Long, OrderTypeCounts> menus, OrderTypeCounts store) {}

    public record OrderTypeCounts(long dineIn, long takeout, long unknown) {
        public static final OrderTypeCounts EMPTY = new OrderTypeCounts(0, 0, 0);

        public long total() {
            return dineIn + takeout + unknown;
        }

        OrderTypeCounts add(SalesOrderType type, long quantity) {
            return switch (type) {
                case DINE_IN -> new OrderTypeCounts(dineIn + quantity, takeout, unknown);
                case TAKEOUT, DELIVERY -> new OrderTypeCounts(dineIn, takeout + quantity, unknown);
                case UNKNOWN -> new OrderTypeCounts(dineIn, takeout, unknown + quantity);
            };
        }

        OrderTypeCounts plus(OrderTypeCounts other) {
            return new OrderTypeCounts(dineIn + other.dineIn, takeout + other.takeout, unknown + other.unknown);
        }
    }

    /**
     * 메뉴 분석(#311, 메뉴 쪽)이 부른다: 매장의 (POS 연동, POS 메뉴 코드)별 첫 판매 영업일. 모두 취소된 줄은 판매로 보지 않는다.
     * 판매가 있는 코드만 나온다. 서버 안에서 부르는 함수라 checkOwner 는 부르는 쪽이 한다.
     */
    @Transactional(readOnly = true)
    public List<SalesMenuFirstSale> firstSoldByPosMenu(Long storeId) {
        return salesOrderRepository.findFirstSoldByPosMenuCode(storeId).stream()
                .map(row -> new SalesMenuFirstSale(row.getIntegrationId(), row.getPosMenuCode(), LocalDate.parse(row.getFirstSoldDate())))
                .toList();
    }

    /**
     * 쿠폰 제안 맥락(#150, 쿠폰 쪽)이 부른다: 기간 판매를 한국 시간 0 ~ 23시별로 24줄 (매출 보기 groupBy=HOUR 와 같은 기준).
     * 기간에 받은 날이 하나도 없으면 null (판매 0 과 구분). 서버 안에서 부르는 함수라 checkOwner · 기간 검사는 부르는 쪽이 한다.
     */
    @Transactional(readOnly = true)
    public List<SalesHourSales> sumByHour(Long storeId, LocalDate from, LocalDate to) {
        Period period = period(storeId, from, to, received(storeId));
        if (period.total() == null) {
            return null;
        }
        return hours(storeId, period).stream()
                .map(b -> new SalesHourSales(b.hour(), b.orderCount(), b.salesAmount()))
                .toList();
    }

    /**
     * 쿠폰 제안 맥락(#258, 쿠폰 쪽)이 부른다: 기간 판매를 요일별로 (월 → 일, 매출 보기와 같은 기준).
     * 받은 날만 더하고, 그 기간에 받은 날이 없는 요일은 줄을 만들지 않는다 (판매 0 과 구분).
     * 기간에 받은 날이 하나도 없으면 null. 서버 안에서 부르는 함수라 checkOwner · 기간 검사는 부르는 쪽이 한다.
     */
    @Transactional(readOnly = true)
    public List<SalesWeekdaySales> sumByWeekday(Long storeId, LocalDate from, LocalDate to) {
        Period period = period(storeId, from, to, received(storeId));
        if (period.total() == null) {
            return null;
        }
        Map<DayOfWeek, Sum> byDay = new EnumMap<>(DayOfWeek.class);
        Map<DayOfWeek, Integer> days = new EnumMap<>(DayOfWeek.class);
        for (DayValue day : period.days()) {
            if (day.sum() != null) {
                byDay.merge(day.date().getDayOfWeek(), day.sum(), Sum::plus);
                days.merge(day.date().getDayOfWeek(), 1, Integer::sum);
            }
        }
        return byDay.entrySet().stream()
                .map(e -> new SalesWeekdaySales(e.getKey(), e.getValue().orders(), won(e.getValue().sales()), days.get(e.getKey())))
                .toList();
    }

    /** 홈 전용: 조회 시각과 POS 동기화 시각 중 이른 시각까지 오늘·전주 같은 요일 누적을 비교한다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesSummaryResponse getHomeSummary(Long memberId, Long storeId, Instant asOf) {
        storeService.checkOwner(memberId, storeId);
        LocalDate today = asOf.atZone(KST).toLocalDate();
        LocalDate previousDate = today.minusWeeks(1);
        Received received = received(storeId);
        Instant cutoff = received.syncedUntil() != null && received.syncedUntil().isBefore(asOf)
                ? received.syncedUntil() : asOf;
        boolean comparable = received.syncedUntil() != null && cutoff.atZone(KST).toLocalDate().equals(today);
        // 오늘 동기화가 확인되지 않아도 저장된 오늘 매출은 보존하고 비교만 생략한다.
        Period current = period(today, today, received,
                salesOrderRepository.sumByBusinessDateUntil(storeId, today, today, asOf, comparable ? cutoff : asOf));
        Comparison comparison = null;
        if (comparable) {
            // 주문 마감과 달리 취소는 두 기간 모두 현재 조회 시각까지 확인된 상태를 반영한다.
            Period previous = period(previousDate, previousDate, received,
                    salesOrderRepository.sumByBusinessDateUntil(storeId, previousDate, previousDate, asOf,
                            cutoff.atZone(KST).minusWeeks(1).toInstant()));
            comparison = compare(current, previous);
        }
        return new SalesSummaryResponse(today, today, SalesGroupBy.DAY, totals(current.total()),
                comparison, buckets(current, SalesGroupBy.DAY),
                received.from(), received.syncedUntil(), received.connections());
    }

    /** 다른 업무가 사용하는 기간 매출·추이·증감. 대시보드 전용 집계는 조회하지 않는다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesSummaryResponse getSummary(Long memberId, Long storeId, LocalDate from, LocalDate to, SalesGroupBy groupBy,
                                           LocalDate compareFrom, LocalDate compareTo) {
        return summary(memberId, storeId, from, to, groupBy, compareFrom, compareTo, false);
    }

    /** 매출 현황 API: 판매 유형·평균·결제/환불 집계를 함께 조회한다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesSummaryResponse getOverview(Long memberId, Long storeId, LocalDate from, LocalDate to, SalesGroupBy groupBy,
                                            LocalDate compareFrom, LocalDate compareTo) {
        return summary(memberId, storeId, from, to, groupBy, compareFrom, compareTo, true);
    }

    private SalesSummaryResponse summary(Long memberId, Long storeId, LocalDate from, LocalDate to, SalesGroupBy groupBy,
                                         LocalDate compareFrom, LocalDate compareTo, boolean dashboard) {
        storeService.checkOwner(memberId, storeId);
        checkRange(from, to, "조회");
        if ((compareFrom == null) != (compareTo == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "비교 기간은 compareFrom · compareTo 를 함께 보내 주세요");
        }
        if (compareFrom != null) {
            checkRange(compareFrom, compareTo, "비교");
        }

        Instant asOf = clock.instant();
        Received received = received(storeId);
        Period current = period(storeId, from, to, received, asOf);
        Map<Integer, Sum> hourSums = dashboard || groupBy == SalesGroupBy.HOUR ? hourSums(storeId, current, asOf) : Map.of();
        List<Bucket> trend = groupBy == SalesGroupBy.HOUR ? hours(current, hourSums) : buckets(current, groupBy);
        Comparison comparison = compareFrom == null ? null : compare(current, period(storeId, compareFrom, compareTo, received, asOf));
        return new SalesSummaryResponse(from, to, groupBy, totals(current.total()), comparison, trend,
                received.from(), received.syncedUntil(), received.connections(), dashboard ? overview(storeId, current, hourSums, asOf) : null,
                dashboard ? paymentSummary(storeId, from, to, compareFrom, compareTo, asOf) : null);
    }

    private SalesPaymentSummaryResponse paymentSummary(Long storeId, LocalDate from, LocalDate to,
                                                       LocalDate compareFrom, LocalDate compareTo, Instant asOf) {
        var current = paymentTotals(storeId, from, to, asOf);
        SalesPaymentSummaryResponse.Comparison comparison = null;
        if (compareFrom != null) {
            var previous = paymentTotals(storeId, compareFrom, compareTo, asOf);
            comparison = new SalesPaymentSummaryResponse.Comparison(compareFrom, compareTo, previous,
                    change(current.paymentAmount(), previous.paymentAmount()),
                    change(current.refundAmount(), previous.refundAmount()));
        }
        return new SalesPaymentSummaryResponse("STORED_POS_PAYMENT_RECORDS", current, comparison);
    }

    private SalesPaymentSummaryResponse.Totals paymentTotals(Long storeId, LocalDate from, LocalDate to, Instant asOf) {
        var row = salesOrderRepository.sumPaymentsByPeriod(storeId, from, to, asOf);
        Status status = row.getRecordCount() == 0 ? Status.NOT_RECEIVED
                : row.getCoveredOrderCount() < row.getOrderCount() ? Status.PARTIAL
                : row.getUnverifiedCount() > 0 ? Status.UNVERIFIED : Status.RECEIVED;
        // 기본값 0인 주문 refunded_amount나 판매 취소 수량으로 실제 결제 취소액을 추정하지 않는다.
        return new SalesPaymentSummaryResponse.Totals(status,
                status == Status.RECEIVED ? won(row.getPaymentAmount()) : null,
                status == Status.RECEIVED ? won(row.getRefundAmount()) : null,
                row.getRecordCount(), row.getOrderCount(), row.getCoveredOrderCount());
    }

    private SalesSummaryResponse.Overview overview(Long storeId, Period period, Map<Integer, Sum> hourSums, Instant asOf) {
        int receivedDays = (int) period.days().stream().filter(day -> day.sum() != null).count();
        List<SalesSummaryResponse.OrderType> types = List.of();
        if (period.total() != null) {
            Map<String, Long> counts = salesOrderRepository.countByOrderType(storeId, period.from(), period.to(), asOf).stream()
                    .collect(Collectors.toMap(row -> row.getOrderType(), row -> row.getOrderCount()));
            long total = period.total().orders();
            types = java.util.Arrays.stream(SalesOrderType.values()).map(type -> {
                long count = counts.getOrDefault(type.name(), 0L);
                BigDecimal share = total == 0 ? BigDecimal.ZERO
                        : BigDecimal.valueOf(count).multiply(HUNDRED).divide(BigDecimal.valueOf(total), 1, RoundingMode.HALF_UP);
                return new SalesSummaryResponse.OrderType(type.name(), count, share);
            }).toList();
        }
        List<SalesSummaryResponse.AverageBucket> weekdays = IntStream.rangeClosed(1, 7).mapToObj(weekday -> {
            List<DayValue> days = period.days().stream()
                    .filter(day -> day.date().getDayOfWeek().getValue() == weekday && day.sum() != null).toList();
            Sum sum = days.stream().map(DayValue::sum).reduce(Sum.ZERO, Sum::plus);
            return average(weekday, null, sum, days.size());
        }).toList();
        List<SalesSummaryResponse.AverageBucket> hours = IntStream.range(0, 24)
                .mapToObj(hour -> average(null, hour, hourSums.getOrDefault(hour, Sum.ZERO), receivedDays)).toList();
        return new SalesSummaryResponse.Overview(types, weekdays, hours, receivedDays);
    }

    private static SalesSummaryResponse.AverageBucket average(Integer weekday, Integer hour, Sum sum, int days) {
        BigDecimal divisor = BigDecimal.valueOf(Math.max(1, days));
        return new SalesSummaryResponse.AverageBucket(weekday, hour,
                days == 0 ? null : sum.sales().divide(divisor, 0, RoundingMode.HALF_UP),
                days == 0 ? null : BigDecimal.valueOf(sum.orders()).divide(divisor, 1, RoundingMode.HALF_UP), days);
    }

    /** 한 달 캘린더: 1일 ~ 말일 매출 · 건수 · 월 누적 */
    @Transactional(readOnly = true)
    public SalesCalendarResponse getCalendar(Long memberId, Long storeId, YearMonth month) {
        storeService.checkOwner(memberId, storeId);
        Received received = received(storeId);
        Period period = period(storeId, month.atDay(1), month.atEndOfMonth(), received);

        List<SalesCalendarResponse.Day> days = new ArrayList<>();
        BigDecimal cumulative = BigDecimal.ZERO;
        for (DayValue day : period.days()) {
            if (day.sum() == null) {
                days.add(new SalesCalendarResponse.Day(day.date(), null, null, null));
                continue;
            }
            cumulative = cumulative.add(day.sum().sales());
            days.add(new SalesCalendarResponse.Day(day.date(), won(day.sum().sales()), day.sum().orders(), won(cumulative)));
        }
        Totals totals = totals(period.total());
        return new SalesCalendarResponse(month, totals.salesAmount(), totals.orderCount(), days,
                received.from(), received.syncedUntil(), received.connections());
    }

    /** 하루 상세: 합계 · 시간대별 · 전일 대비 · 지난주 같은 요일 대비 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesDayResponse getDay(Long memberId, Long storeId, LocalDate date) {
        storeService.checkOwner(memberId, storeId);
        Instant asOf = clock.instant();
        Received received = received(storeId);
        Period day = period(storeId, date, date, received, asOf);
        var payments = salesOrderRepository.sumPaymentsByMethod(storeId, date, asOf).stream()
                .map(row -> new SalesDayResponse.PaymentMethod(row.getMethod(), row.getApprovedAmount(), row.getCanceledAmount(),
                        row.getApprovedCount(), row.getCanceledCount())).toList();
        return new SalesDayResponse(date, totals(day.total()),
                compare(day, period(storeId, date.minusDays(1), date.minusDays(1), received, asOf)),
                compare(day, period(storeId, date.minusWeeks(1), date.minusWeeks(1), received, asOf)),
                hours(day, hourSums(storeId, day, asOf)), received.from(), received.syncedUntil(), received.connections(),
                new SalesDayResponse.Payments(!payments.isEmpty(), "STORED_POS_PAYMENT_RECORDS", payments));
    }

    // ---- 계산 ----

    /** 반올림 전 합계 */
    private record Sum(BigDecimal sales, BigDecimal gross, BigDecimal discount, long orders) {
        static final Sum ZERO = new Sum(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0);

        static Sum of(SalesSum row) {
            return new Sum(row.getSalesAmount(), row.getGrossAmount(), row.getDiscountAmount(), row.getOrderCount());
        }

        Sum plus(Sum other) {
            return new Sum(sales.add(other.sales), gross.add(other.gross), discount.add(other.discount), orders + other.orders);
        }
    }

    /** 하루. sum 이 null 이면 받지 못한 날 */
    private record DayValue(LocalDate date, Sum sum) {}

    /** 기간의 날짜별 값과 받은 날의 합 (받은 날이 하나도 없으면 total null) */
    private record Period(LocalDate from, LocalDate to, List<DayValue> days, Sum total) {}

    /** 받은 범위: 첫 판매 영업일 ~ POS 마지막 동기화 날짜 */
    private record Received(LocalDate from, Instant syncedUntil, LocalDate lastDate, List<IntegrationConnectionResponse> connections) {}

    private Received received(Long storeId) {
        List<IntegrationConnectionResponse> connections = integrationService.getConnections(storeId, IntegrationProvider.TOSS_PLACE);
        Instant syncedUntil = SalesReceivedRange.syncedUntil(connections);
        String first = salesOrderRepository.findFirstBusinessDate(storeId);
        return new Received(first == null ? null : LocalDate.parse(first), syncedUntil,
                syncedUntil == null ? null : LocalDate.ofInstant(syncedUntil, KST), connections);
    }

    private Period period(Long storeId, LocalDate from, LocalDate to, Received received) {
        return period(storeId, from, to, received, clock.instant());
    }

    private Period period(Long storeId, LocalDate from, LocalDate to, Received received, Instant asOf) {
        return period(from, to, received, salesOrderRepository.sumByBusinessDate(storeId, from, to, asOf));
    }

    private static Period period(LocalDate from, LocalDate to, Received received, List<SalesSum> rows) {
        Map<LocalDate, Sum> byDate = rows.stream()
                .collect(Collectors.toMap(row -> LocalDate.parse(row.getBucket()), Sum::of));
        List<DayValue> days = new ArrayList<>();
        Sum total = null;
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            Sum sum = byDate.get(date);
            // 판매가 들어온 날은 그대로 보여 준다. 판매가 없는 날은 받은 범위 안이면 0, 밖이면 받지 못한 날(null)
            if (!SalesReceivedRange.received(date, sum != null, received.from(), received.lastDate())) {
                days.add(new DayValue(date, null));
                continue;
            }
            Sum value = sum == null ? Sum.ZERO : sum;
            days.add(new DayValue(date, value));
            total = total == null ? value : total.plus(value);
        }
        return new Period(from, to, days, total);
    }

    /** DAY 는 날짜 그대로, WEEK · MONTH 는 받은 날을 더한다. 칸 안에 받은 날이 하나도 없으면 null */
    private static List<Bucket> buckets(Period period, SalesGroupBy groupBy) {
        if (groupBy == SalesGroupBy.DAY) {
            return period.days().stream().map(d -> bucket(d.date(), null, d.sum())).toList();
        }
        Map<LocalDate, Sum> byStart = new LinkedHashMap<>();
        for (DayValue day : period.days()) {
            LocalDate start = groupBy == SalesGroupBy.WEEK
                    ? day.date().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    : day.date().withDayOfMonth(1);
            byStart.putIfAbsent(start, null);
            if (day.sum() != null) {
                byStart.merge(start, day.sum(), Sum::plus);   // 앞의 값이 null 이면 이 값이 들어간다
            }
        }
        return byStart.entrySet().stream().map(e -> bucket(e.getKey(), null, e.getValue())).toList();
    }

    /** 0 ~ 23시. 기간에 받은 날이 하나도 없으면 모두 null, 있으면 판매 없는 시간은 0 */
    private List<Bucket> hours(Long storeId, Period period) {
        return hours(period, hourSums(storeId, period));
    }

    private Map<Integer, Sum> hourSums(Long storeId, Period period) {
        return hourSums(storeId, period, clock.instant());
    }

    private Map<Integer, Sum> hourSums(Long storeId, Period period, Instant asOf) {
        if (period.total() == null) return Map.of();
        return salesOrderRepository.sumByKoreanHour(storeId, period.from(), period.to(), asOf).stream()
                .collect(Collectors.toMap(row -> Integer.parseInt(row.getBucket()), Sum::of));
    }

    private static List<Bucket> hours(Period period, Map<Integer, Sum> byHour) {
        if (period.total() == null) {
            return IntStream.range(0, 24).mapToObj(hour -> bucket(null, hour, null)).toList();
        }
        return IntStream.range(0, 24).mapToObj(hour -> bucket(null, hour, byHour.getOrDefault(hour, Sum.ZERO))).toList();
    }

    private static Bucket bucket(LocalDate start, Integer hour, Sum sum) {
        return sum == null ? new Bucket(start, hour, null, null) : new Bucket(start, hour, won(sum.sales()), sum.orders());
    }

    private static Totals totals(Sum sum) {
        if (sum == null) {
            return Totals.NOT_RECEIVED;
        }
        BigDecimal sales = won(sum.sales());
        BigDecimal averageOrderValue = sum.orders() == 0 ? null
                : sum.sales().divide(BigDecimal.valueOf(sum.orders()), 0, RoundingMode.HALF_UP);
        // 취소액은 줄 금액 합계 − 매출액: 반올림한 값끼리 빼서 매출액 + 취소액 = 줄 금액 합계가 되게 한다
        return new Totals(sales, sum.orders(), averageOrderValue, won(sum.discount()), won(sum.gross()).subtract(sales));
    }

    private static Comparison compare(Period current, Period previous) {
        Totals now = totals(current.total());
        Totals before = totals(previous.total());
        return new Comparison(previous.from(), previous.to(), before,
                change(now.salesAmount(), before.salesAmount()),
                change(decimal(now.orderCount()), decimal(before.orderCount())),
                change(now.averageOrderValue(), before.averageOrderValue()));
    }

    /** 증감액 = 기준 − 비교, 증감률 = 증감액 ÷ 비교 × 100 (소수 첫째 자리). 비교가 0 이거나 어느 한쪽이 없으면 null */
    private static Change change(BigDecimal now, BigDecimal before) {
        if (now == null || before == null) {
            return new Change(null, null);
        }
        BigDecimal amount = now.subtract(before);
        BigDecimal rate = before.signum() == 0 ? null : amount.multiply(HUNDRED).divide(before, 1, RoundingMode.HALF_UP);
        return new Change(amount, rate);
    }

    private static BigDecimal decimal(Long value) {
        return value == null ? null : BigDecimal.valueOf(value);
    }

    /** 원 단위 반올림 (.5 는 올림) */
    private static BigDecimal won(BigDecimal value) {
        return value.setScale(0, RoundingMode.HALF_UP);
    }

    private static void checkRange(LocalDate from, LocalDate to, String what) {
        if (from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, what + " 시작일이 종료일보다 늦습니다");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, what + " 기간은 " + MAX_DAYS + "일까지입니다");
        }
    }
}
