package com.nansogong.service;

import com.nansogong.dto.SalesMenuSales;
import com.nansogong.service.AgentForecastClient.CalendarDay;
import com.nansogong.service.AgentForecastClient.DailySales;
import com.nansogong.service.AgentForecastClient.ForecastRequest;
import com.nansogong.service.AgentForecastClient.MenuSales;
import com.nansogong.service.AgentForecastInputService.ForecastMenu;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AgentForecastInputService.build (#100): 예측 요청의 기간 · 판매량 · null · 휴무 달력.
 *
 * 지금 = 한국 12-02 12:00, 마지막 동기화 = 한국 12-02 10:00, 판매 수집 완료일 = 12-01
 * → 분석 기간 11-04 ~ 12-01 (28일), 예측 기간 12-02 ~ 12-15
 * 연결: 연동 1 의 "L1" · "L2" 와 연동 2 의 "L9" → 라떼(10), 연동 1 "C1" → 케이크(20), "X" 는 연결 안 됨
 */
class AgentForecastInputServiceTest {

    static final Long STORE = 1L;
    static final Long LATTE = 10L, CAKE = 20L, TEA = 30L;
    static final Instant NOW = Instant.parse("2026-12-02T03:00:00Z");
    static final LocalDate TODAY = LocalDate.of(2026, 12, 2);
    static final LocalDate FROM = LocalDate.of(2026, 11, 4), TO = LocalDate.of(2026, 12, 1);
    static final List<ForecastMenu> MENUS = List.of(new ForecastMenu(LATTE, "커피"), new ForecastMenu(CAKE, null), new ForecastMenu(TEA, "차"));

    final SalesSummaryService sales = mock(SalesSummaryService.class);
    final MenuService menus = mock(MenuService.class);
    final IntegrationService integrations = mock(IntegrationService.class);
    final AgentForecastInputService service = new AgentForecastInputService(sales, menus, integrations);

    /** 날짜별 판매 줄. 가짜 sumByPosMenu 가 기간 안의 줄을 (연동, 코드)별로 더한다 */
    final Map<LocalDate, List<SalesMenuSales.Line>> salesByDay = new HashMap<>();
    Instant syncedUntil = Instant.parse("2026-12-02T01:00:00Z");
    LocalDate completeThrough = TO;   // null = 완료일 모름

    @BeforeEach
    void setUp() {
        when(integrations.salesCompleteThrough(STORE)).thenAnswer(inv -> Optional.ofNullable(completeThrough));
        when(sales.sumByPosMenu(eq(STORE), any(), any())).thenAnswer(inv -> fakeSum(inv.getArgument(1), inv.getArgument(2)));
        when(menus.resolveBaseMenus(eq(STORE), eq(1L), anyCollection())).thenReturn(Map.of("L1", LATTE, "L2", LATTE, "C1", CAKE));
        when(menus.resolveBaseMenus(eq(STORE), eq(2L), anyCollection())).thenReturn(Map.of("L9", LATTE));
    }

    @Test
    void 기간은_동기화한_날_전날까지_28일이고_예측은_오늘부터_분석_끝_14일_뒤까지다() {
        sell(LocalDate.of(2026, 10, 5), 1L, "L1", 1);

        ForecastRequest request = service.build(STORE, MENUS, List.of(), NOW).orElseThrow();

        assertThat(request.historyFrom()).isEqualTo(FROM);
        assertThat(request.historyTo()).isEqualTo(TO);
        assertThat(request.targetFrom()).isEqualTo(TODAY);
        assertThat(request.targetTo()).isEqualTo(LocalDate.of(2026, 12, 15));
        assertThat(request.dataAsOf()).isEqualTo(NOW);
        assertThat(request.menus()).extracting(MenuSales::menuId).containsExactly(LATTE, CAKE, TEA);
        assertThat(request.menus()).extracting(MenuSales::category).containsExactly("커피", null, "차");
        assertThat(request.menus().getFirst().dailySales()).extracting(DailySales::date)
                .containsExactlyElementsOf(FROM.datesUntil(TO.plusDays(1)).toList());
    }

    @Test
    void 판매량은_지금_연결_기준으로_연동과_코드를_합치고_연결_안_된_코드는_세지_않는다() {
        LocalDate day = LocalDate.of(2026, 11, 20);
        sell(LocalDate.of(2026, 10, 5), 1L, "L1", 1);   // 기간 전에 팔려서 첫날부터 기록이 있다
        sell(day, 1L, "L1", 3);
        sell(day, 1L, "L2", 2);
        sell(day, 2L, "L9", 4);
        sell(day, 1L, "X", 100);

        List<Integer> latte = qty(service.build(STORE, MENUS, List.of(), NOW).orElseThrow(), LATTE);

        assertThat(latte.get(index(day))).isEqualTo(9);
        assertThat(latte.get(index(day) - 1)).isZero();   // 받은 날인데 안 팔림 = 0
    }

    @Test
    void 받지_못한_날과_메뉴_첫_판매일_전은_null이다() {
        sell(LocalDate.of(2026, 11, 10), 1L, "L1", 2);   // 매장 첫 판매 = 판매 수집 시작이 기간 중간
        sell(LocalDate.of(2026, 11, 20), 1L, "C1", 1);   // 케이크는 11-20 첫 판매

        ForecastRequest request = service.build(STORE, MENUS, List.of(), NOW).orElseThrow();
        List<Integer> latte = qty(request, LATTE);
        List<Integer> cake = qty(request, CAKE);

        assertThat(latte.subList(0, index(LocalDate.of(2026, 11, 10)))).containsOnlyNulls();
        assertThat(latte.subList(index(LocalDate.of(2026, 11, 10)), 28)).doesNotContainNull();
        assertThat(cake.subList(0, index(LocalDate.of(2026, 11, 20)))).containsOnlyNulls();
        assertThat(cake.get(index(LocalDate.of(2026, 11, 20)))).isEqualTo(1);
        assertThat(cake.subList(index(LocalDate.of(2026, 11, 20)), 28)).doesNotContainNull();
        assertThat(qty(request, TEA)).containsOnlyNulls();   // 한 번도 안 팔린 메뉴
    }

    @Test
    void 기간_전에_팔린_메뉴는_첫날부터_0이다() {
        sell(LocalDate.of(2026, 10, 5), 1L, "C1", 1);

        List<Integer> cake = qty(service.build(STORE, MENUS, List.of(), NOW).orElseThrow(), CAKE);

        assertThat(cake).hasSize(28).containsOnly(0);
    }

    @Test
    void 전부_취소된_판매는_첫_판매일로_보지_않는다() {
        sell(LocalDate.of(2026, 10, 5), 1L, "L1", 1);
        sell(LocalDate.of(2026, 11, 5), 1L, "C1", 0);    // 잘못 찍고 바로 취소
        sell(LocalDate.of(2026, 11, 25), 1L, "C1", 2);   // 실제 출시

        List<Integer> cake = qty(service.build(STORE, MENUS, List.of(), NOW).orElseThrow(), CAKE);

        assertThat(cake.subList(0, index(LocalDate.of(2026, 11, 25)))).containsOnlyNulls();
        assertThat(cake.get(index(LocalDate.of(2026, 11, 25)))).isEqualTo(2);
    }

    @Test
    void now_를_잡은_뒤_동기화가_돌았으면_예측은_분석_끝_다음_날부터다() {
        Instant beforeMidnight = Instant.parse("2026-12-01T14:50:00Z");   // 한국 12-01 23:50, 동기화는 12-02 10:00

        ForecastRequest request = service.build(STORE, MENUS, List.of(), beforeMidnight).orElseThrow();

        assertThat(request.historyTo()).isEqualTo(TO);
        assertThat(request.targetFrom()).isEqualTo(TODAY);
    }

    @Test
    void 메뉴_번호가_겹치면_요청을_만들지_않고_예외다() {
        List<ForecastMenu> twice = List.of(new ForecastMenu(LATTE, "커피"), new ForecastMenu(LATTE, "커피"));
        assertThatThrownBy(() -> service.build(STORE, twice, List.of(), NOW)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 정기_휴무를_설정하지_않은_매장은_휴무일이_없다() {
        ForecastRequest request = service.build(STORE, MENUS, null, NOW).orElseThrow();
        assertThat(request.calendar()).noneMatch(CalendarDay::closed);
    }

    @Test
    void 달력은_분석_첫날부터_예측_끝날까지이고_정기_휴무_요일은_closed다() {
        ForecastRequest request = service.build(STORE, MENUS, List.of("mon"), NOW).orElseThrow();

        assertThat(request.calendar()).extracting(CalendarDay::date)
                .containsExactlyElementsOf(FROM.datesUntil(LocalDate.of(2026, 12, 16)).toList());
        assertThat(request.calendar()).allSatisfy(day -> {
            assertThat(day.closed()).isEqualTo(day.date().getDayOfWeek() == DayOfWeek.MONDAY);
            assertThat(day.schedules()).isEmpty();
        });
    }

    @Test
    void 동기화가_14일_멈춘_날까지는_오늘_하루만_예측하고_그보다_오래면_만들지_않는다() {
        syncedUntil = Instant.parse("2026-11-19T01:00:00Z");   // 한국 11-19 → 분석 끝 11-18, 예측 끝 12-02 = 오늘
        ForecastRequest request = service.build(STORE, MENUS, List.of(), NOW).orElseThrow();
        assertThat(request.targetFrom()).isEqualTo(TODAY);
        assertThat(request.targetTo()).isEqualTo(TODAY);

        syncedUntil = Instant.parse("2026-11-18T01:00:00Z");
        assertThat(service.build(STORE, MENUS, List.of(), NOW)).isEmpty();
    }

    @Test
    void 판매를_한_번도_받지_않았으면_만들지_않는다() {
        syncedUntil = null;
        assertThat(service.build(STORE, MENUS, List.of(), NOW)).isEmpty();
    }

    @Test
    void 완료일이_동기화_전날보다_이르면_분석은_완료일까지다() {
        completeThrough = LocalDate.of(2026, 11, 30);   // 12-01 판매는 아직 다 받지 못함

        ForecastRequest request = service.build(STORE, MENUS, List.of(), NOW).orElseThrow();

        assertThat(request.historyFrom()).isEqualTo(LocalDate.of(2026, 11, 3));
        assertThat(request.historyTo()).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(request.targetFrom()).isEqualTo(TODAY);                        // 12-01 은 빈 날
        assertThat(request.targetTo()).isEqualTo(LocalDate.of(2026, 12, 14));     // 빈 날만큼 예측이 짧아진다
    }

    @Test
    void 완료일이_동기화_전날보다_늦으면_분석은_동기화_전날까지다() {
        syncedUntil = Instant.parse("2026-11-30T01:00:00Z");   // 한국 11-30, 완료일은 12-01

        assertThat(service.build(STORE, MENUS, List.of(), NOW).orElseThrow().historyTo()).isEqualTo(LocalDate.of(2026, 11, 29));
    }

    @Test
    void 완료일을_모르면_만들지_않는다() {
        completeThrough = null;
        assertThat(service.build(STORE, MENUS, List.of(), NOW)).isEmpty();
    }

    @Test
    void 완료일이_14일_전이면_오늘_하루만_예측하고_그보다_오래면_만들지_않는다() {
        completeThrough = LocalDate.of(2026, 11, 18);   // 예측 끝 12-02 = 오늘
        ForecastRequest request = service.build(STORE, MENUS, List.of(), NOW).orElseThrow();
        assertThat(request.targetFrom()).isEqualTo(TODAY);
        assertThat(request.targetTo()).isEqualTo(TODAY);

        completeThrough = LocalDate.of(2026, 11, 17);
        assertThat(service.build(STORE, MENUS, List.of(), NOW)).isEmpty();
    }

    @Test
    void 기본_메뉴가_없으면_판매를_읽지_않고_만들지_않는다() {
        assertThat(service.build(STORE, List.of(), List.of(), NOW)).isEqualTo(Optional.empty());
        verifyNoInteractions(sales, menus, integrations);
    }

    void sell(LocalDate day, Long integrationId, String code, long quantity) {
        salesByDay.computeIfAbsent(day, k -> new ArrayList<>())
                .add(new SalesMenuSales.Line(integrationId, code, code, quantity, null));
    }

    /**
     * 받은 범위 = 매장 첫 판매일(판매가 없으면 null) ~ 동기화 날짜. 받은 날 = 판매가 있는 날 또는 받은 범위 안
     * (SalesSummaryService.received · SalesReceivedRange 와 같은 기준)
     */
    SalesMenuSales fakeSum(LocalDate from, LocalDate to) {
        LocalDate receivedFrom = salesByDay.keySet().stream().min(LocalDate::compareTo).orElse(null);
        LocalDate lastDate = syncedUntil == null ? null : LocalDate.ofInstant(syncedUntil, java.time.ZoneId.of("Asia/Seoul"));
        Map<List<Object>, Long> sums = new LinkedHashMap<>();
        int receivedDays = 0;
        List<LocalDate> days = from.datesUntil(to.plusDays(1)).toList();
        for (LocalDate day : days) {
            List<SalesMenuSales.Line> lines = salesByDay.getOrDefault(day, List.of());
            lines.forEach(l -> sums.merge(Arrays.asList(l.integrationId(), l.posMenuCode()), l.quantity(), Long::sum));
            if (SalesReceivedRange.received(day, !lines.isEmpty(), receivedFrom, lastDate)) {
                receivedDays++;
            }
        }
        List<SalesMenuSales.Line> lines = sums.entrySet().stream()
                .map(e -> new SalesMenuSales.Line((Long) e.getKey().get(0), (String) e.getKey().get(1), null, e.getValue(), null))
                .toList();
        return new SalesMenuSales(receivedFrom, syncedUntil, receivedDays, days.size(), lines);
    }

    static List<Integer> qty(ForecastRequest request, Long menuId) {
        return request.menus().stream().filter(m -> m.menuId().equals(menuId)).findFirst().orElseThrow()
                .dailySales().stream().map(DailySales::qty).toList();
    }

    static int index(LocalDate day) {
        return (int) java.time.temporal.ChronoUnit.DAYS.between(FROM, day);
    }
}
