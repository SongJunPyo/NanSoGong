package com.nansogong.service;

import com.nansogong.dto.SalesMenuSales;
import com.nansogong.service.AgentForecastClient.CalendarDay;
import com.nansogong.service.AgentForecastClient.DailySales;
import com.nansogong.service.AgentForecastClient.ForecastRequest;
import com.nansogong.service.AgentForecastClient.MenuSales;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 수요 예측 입력 집계 (#100): 한 매장의 Python /forecast 요청을 만든다. 모양은 contracts/forecast/README.md 요청.
 * <ul>
 *   <li>판매량은 매출 도메인 sumByPosMenu 를 하루씩 불러, 지금 기본 메뉴 연결(MenuService.resolveBaseMenus)로 묶는다</li>
 *   <li>historyTo = 마지막 동기화 날짜(한국)의 전날과 판매 수집 완료일(IntegrationService.salesCompleteThrough) 중 이른 날 (#296).
 *       동기화한 당일은 판매가 덜 들어왔을 수 있다. 완료일을 모르는 매장은 요청을 만들지 않는다 (덜 받은 판매를 0 으로 보내지 않는다)</li>
 *   <li>POS 연동이 여럿이면 매장 전체의 첫 판매일 · 연결된 연동 중 가장 이른 동기화 시각을 쓴다 (매출 조회의 받은 범위와 같다).
 *       수집 시작을 어느 연동 기준으로 할지는 미정이라 가정이다 (architecture.md 미정 사항)</li>
 *   <li>qty null = 그날 판매를 받지 못함, 또는 그 메뉴의 첫 판매일(지금 연결 기준, 전부 취소된 판매는 빼고) 전</li>
 *   <li>매장 일정은 Spring 에 아직 없어 schedules 는 빈 목록이다 (임시휴무도 아직 반영하지 않는다)</li>
 * </ul>
 * 기본 메뉴 목록 · 정기 휴무 요일은 부르는 쪽이 메뉴 · 매장 도메인에서 읽어 넘긴다.
 */
@Service
@RequiredArgsConstructor
public class AgentForecastInputService {

    static final int HISTORY_DAYS = 28;
    static final int MAX_TARGET_DAYS = 14;   // targetTo ≤ historyTo + 14 (모델이 데이터 마지막 날 다음 14일만 예측)
    /** 기준일 요청의 dataAsOf 시각 (매일 예측 작업 AgentForecastJob 04:00 과 같다) */
    static final int BACKFILL_HOUR = 4;
    /** Python 이 메뉴를 예측하는 최소 받은 날 수 (contracts/forecast: 14일 미만이면 INSUFFICIENT_DATA) */
    static final int MIN_RECEIVED_DAYS = 14;
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final SalesSummaryService salesSummaryService;
    private final MenuService menuService;
    private final IntegrationService integrationService;

    /** 예측할 기본 메뉴. category = menu.category (없으면 null) */
    public record ForecastMenu(Long menuId, String category) {}

    /**
     * 요청을 만든다. 기본 메뉴가 없거나 · 판매를 한 번도 받지 않았거나 · 수집 완료일을 모르거나 ·
     * 수집이 14일 넘게 멈춰 예측할 날이 없으면 empty.
     * 하루씩 여러 번 읽는 동안 판매가 새로 들어와 섞이지 않게 한 시점의 DB 로 읽는다.
     *
     * @param menus      메뉴 번호가 겹치면 IllegalArgumentException (겹치면 Python 이 400 을 준다)
     * @param closedDays 정기 휴무 요일 (store.closed_days, "mon" ~ "sun"). null 이면 휴무 없음
     * @param now        집계 시각. 요청의 dataAsOf 가 되고, 한국 날짜로 오늘(예측 시작일)을 정한다
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<ForecastRequest> build(Long storeId, List<ForecastMenu> menus, Collection<String> closedDays, Instant now) {
        if (!validMenus(storeId, menus)) {
            return Optional.empty();
        }
        LocalDate today = LocalDate.ofInstant(now, KST);
        SalesMenuSales range = salesSummaryService.sumByPosMenu(storeId, today, today);   // 받은 범위(첫 판매일 · 마지막 동기화)만 쓴다
        if (range.syncedUntil() == null) {
            return Optional.empty();
        }
        Optional<LocalDate> complete = integrationService.salesCompleteThrough(storeId);
        if (complete.isEmpty()) {
            return Optional.empty();
        }
        LocalDate dayBeforeSync = LocalDate.ofInstant(range.syncedUntil(), KST).minusDays(1);
        LocalDate historyTo = complete.get().isBefore(dayBeforeSync) ? complete.get() : dayBeforeSync;
        LocalDate historyFrom = historyTo.minusDays(HISTORY_DAYS - 1);
        // 부르는 쪽이 now 를 잡은 뒤에 동기화가 돌면 historyTo 가 오늘일 수 있다. 예측은 historyTo 다음 날부터
        LocalDate targetFrom = today.isAfter(historyTo) ? today : historyTo.plusDays(1);
        LocalDate targetTo = historyTo.plusDays(MAX_TARGET_DAYS);
        if (targetTo.isBefore(targetFrom)) {
            return Optional.empty();
        }
        return Optional.of(request(storeId, menus, closedDays, now, historyFrom, historyTo, targetFrom, targetTo, range, historyTo));
    }

    /**
     * 기준일 startDay 의 요청 (#356 과거 예측 백필): 그날 새벽 매일 작업이 돌았다면 보냈을 입력.
     * historyTo = startDay − 1, 분석 28일, 예측 startDay ~ startDay + 13, dataAsOf = startDay 04:00 (한국).
     * 판매 수집 완료일(마지막 동기화 전날과 salesCompleteThrough 중 이른 날) 뒤의 날은 받지 못한 날(null)로 보낸다.
     * 기본 메뉴가 없거나 · 판매 기록이 없거나 · 완료일을 모르거나 · 분석 기간 중 받은 날이 14일 미만이면 empty.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<ForecastRequest> buildAsOf(Long storeId, List<ForecastMenu> menus, Collection<String> closedDays, LocalDate startDay) {
        if (!validMenus(storeId, menus)) {
            return Optional.empty();
        }
        LocalDate historyTo = startDay.minusDays(1);
        SalesMenuSales range = salesSummaryService.sumByPosMenu(storeId, historyTo, historyTo);
        if (range.syncedUntil() == null || range.receivedFrom() == null || range.receivedFrom().isAfter(historyTo)) {
            return Optional.empty();
        }
        Optional<LocalDate> complete = integrationService.salesCompleteThrough(storeId);
        if (complete.isEmpty()) {
            return Optional.empty();
        }
        LocalDate dayBeforeSync = LocalDate.ofInstant(range.syncedUntil(), KST).minusDays(1);
        LocalDate completeTo = complete.get().isBefore(dayBeforeSync) ? complete.get() : dayBeforeSync;
        LocalDate historyFrom = historyTo.minusDays(HISTORY_DAYS - 1);
        // 받은 날(첫 판매일 ~ 수집 완료일 ∩ 분석 기간)이 14일 미만이면 Python 이 INSUFFICIENT_DATA 로 답해 저장되지 않는다.
        // 그런 날을 보내면 백필이 빠진 날로 보고 매번 다시 부르므로 요청을 만들지 않는다
        LocalDate receivedFrom = range.receivedFrom().isAfter(historyFrom) ? range.receivedFrom() : historyFrom;
        LocalDate receivedTo = completeTo.isBefore(historyTo) ? completeTo : historyTo;
        if (receivedTo.isBefore(receivedFrom) || ChronoUnit.DAYS.between(receivedFrom, receivedTo) + 1 < MIN_RECEIVED_DAYS) {
            return Optional.empty();
        }
        Instant dataAsOf = startDay.atTime(BACKFILL_HOUR, 0).atZone(KST).toInstant();
        ForecastRequest request = request(storeId, menus, closedDays, dataAsOf, historyFrom, historyTo,
                startDay, startDay.plusDays(MAX_TARGET_DAYS - 1), range, completeTo);
        // Python 은 메뉴마다 기록 있는 날(qty != null)이 14일 미만이면 INSUFFICIENT_DATA 다. 그런 메뉴뿐이면 0행 저장 → 빈 기준일로 남아
        // 백필이 매번 다시 부른다 (판매는 있지만 기본 메뉴에 연결되지 않은 코드뿐인 매장 등)
        boolean anyForecastable = request.menus().stream()
                .anyMatch(m -> m.dailySales().stream().filter(day -> day.qty() != null).count() >= MIN_RECEIVED_DAYS);
        return anyForecastable ? Optional.of(request) : Optional.empty();
    }

    /**
     * 메뉴의 최근 판매 (#327 후속, 재고 부족 기준이 예측 없는 메뉴 몫을 채울 때).
     *
     * @param firstSaleDay 기간 안 첫 판매일 (판매량 0 보다 큰 날). soldBefore 면 null
     * @param soldBefore   기간 전에도 팔린 메뉴
     * @param maxDailyQty  기간 안 하루 최대 판매량 (취소 뺀 수량)
     */
    public record MenuRecentSales(LocalDate firstSaleDay, boolean soldBefore, int maxDailyQty) {}

    /**
     * 메뉴별 from ~ to (한국 날짜, 양 끝 포함) 판매. 예측 요청과 같은 방식으로 센다: 매출 도메인 sumByPosMenu 를 하루씩,
     * 지금 기본 메뉴 연결(MenuService.resolveBaseMenus)로 묶는다. 판매를 받지 못한 날은 건너뛴다.
     * 한 번도 팔리지 않은 메뉴는 빠진다. 매장 권한은 부르는 쪽이 확인한다. 날 수만큼 매출을 읽으므로 기간은 짧게 (재고는 14일)
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<Long, MenuRecentSales> recentSales(Long storeId, Collection<Long> menuIds, LocalDate from, LocalDate to) {
        if (menuIds.isEmpty() || to.isBefore(from)) {
            return Map.of();
        }
        SalesMenuSales range = salesSummaryService.sumByPosMenu(storeId, to, to);   // 받은 범위(첫 판매일)만 쓴다
        List<LocalDate> dates = from.datesUntil(to.plusDays(1)).toList();
        List<SalesMenuSales> daily = dates.stream().map(day -> salesSummaryService.sumByPosMenu(storeId, day, day)).toList();
        List<SalesMenuSales.Line> before = range.receivedFrom() != null && range.receivedFrom().isBefore(from)
                ? salesSummaryService.sumByPosMenu(storeId, range.receivedFrom(), from.minusDays(1)).menus()
                : List.of();
        Map<Long, Map<String, Long>> menuByCode = resolve(storeId,
                Stream.concat(before.stream(), daily.stream().flatMap(d -> d.menus().stream())).toList());
        Set<Long> soldBefore = soldMenus(qtyByMenu(before, menuByCode));
        Map<Long, LocalDate> first = new HashMap<>();
        Map<Long, Long> max = new HashMap<>();
        for (int i = 0; i < dates.size(); i++) {
            if (daily.get(i).receivedDays() == 0) {
                continue;
            }
            Map<Long, Long> qty = qtyByMenu(daily.get(i).menus(), menuByCode);
            for (Long menuId : menuIds) {
                long q = qty.getOrDefault(menuId, 0L);
                if (q > 0) {
                    first.putIfAbsent(menuId, dates.get(i));
                    max.merge(menuId, q, Math::max);
                }
            }
        }
        Map<Long, MenuRecentSales> result = new HashMap<>();
        for (Long menuId : menuIds) {
            int top = Math.toIntExact(max.getOrDefault(menuId, 0L));
            if (soldBefore.contains(menuId)) {
                result.put(menuId, new MenuRecentSales(null, true, top));
            } else if (first.containsKey(menuId)) {
                result.put(menuId, new MenuRecentSales(first.get(menuId), false, top));
            }
        }
        return result;
    }

    /** 메뉴가 없으면 false (Python 이 400 을 준다). 메뉴 번호가 겹치면 IllegalArgumentException */
    private static boolean validMenus(Long storeId, List<ForecastMenu> menus) {
        if (menus.isEmpty()) {
            return false;
        }
        if (menus.stream().map(ForecastMenu::menuId).distinct().count() != menus.size()) {
            throw new IllegalArgumentException("예측 메뉴 번호가 겹침: storeId=" + storeId);
        }
        return true;
    }

    /** 요청 본문. completeTo 뒤의 날은 판매를 받지 못한 날(null)로 둔다 */
    private ForecastRequest request(Long storeId, List<ForecastMenu> menus, Collection<String> closedDays, Instant dataAsOf,
                                    LocalDate historyFrom, LocalDate historyTo, LocalDate targetFrom, LocalDate targetTo,
                                    SalesMenuSales range, LocalDate completeTo) {
        List<LocalDate> dates = historyFrom.datesUntil(historyTo.plusDays(1)).toList();
        List<SalesMenuSales> daily = dates.stream().map(day -> salesSummaryService.sumByPosMenu(storeId, day, day)).toList();
        // 분석 기간 전에 팔린 메뉴는 기간 첫날부터 기록이 있는 메뉴다
        List<SalesMenuSales.Line> before = range.receivedFrom() != null && range.receivedFrom().isBefore(historyFrom)
                ? salesSummaryService.sumByPosMenu(storeId, range.receivedFrom(), historyFrom.minusDays(1)).menus()
                : List.of();
        Map<Long, Map<String, Long>> menuByCode = resolve(storeId,
                Stream.concat(before.stream(), daily.stream().flatMap(d -> d.menus().stream())).toList());

        Set<Long> sold = soldMenus(qtyByMenu(before, menuByCode));   // 첫 판매일이 지난 메뉴
        Map<Long, List<DailySales>> sales = new HashMap<>();
        for (int i = 0; i < dates.size(); i++) {
            Map<Long, Long> qty = qtyByMenu(daily.get(i).menus(), menuByCode);
            sold.addAll(soldMenus(qty));
            boolean received = daily.get(i).receivedDays() > 0 && !dates.get(i).isAfter(completeTo);
            for (ForecastMenu menu : menus) {
                Integer q = received && sold.contains(menu.menuId())
                        ? Math.toIntExact(qty.getOrDefault(menu.menuId(), 0L)) : null;
                sales.computeIfAbsent(menu.menuId(), k -> new ArrayList<>()).add(new DailySales(dates.get(i), q));
            }
        }
        List<MenuSales> menuSales = menus.stream()
                .map(m -> new MenuSales(m.menuId(), m.category(), sales.get(m.menuId())))
                .toList();
        List<CalendarDay> calendar = historyFrom.datesUntil(targetTo.plusDays(1))
                .map(day -> new CalendarDay(day, closedDays != null && closedDays.contains(dayCode(day)), List.of()))
                .toList();
        return new ForecastRequest(storeId, dataAsOf, historyFrom, historyTo, targetFrom, targetTo, menuSales, calendar);
    }

    /** 판매량이 0 보다 큰 메뉴. 전부 취소된 판매만 있는 날은 첫 판매일로 보지 않는다 */
    private static Set<Long> soldMenus(Map<Long, Long> qty) {
        Set<Long> sold = new HashSet<>();
        qty.forEach((menuId, q) -> {
            if (q > 0) {
                sold.add(menuId);
            }
        });
        return sold;
    }

    /** 연동별 POS 코드 → 지금 기본 메뉴 (연동마다 한 번씩) */
    private Map<Long, Map<String, Long>> resolve(Long storeId, List<SalesMenuSales.Line> lines) {
        Map<Long, Set<String>> codes = new HashMap<>();
        lines.forEach(line -> codes.computeIfAbsent(line.integrationId(), k -> new HashSet<>()).add(line.posMenuCode()));
        Map<Long, Map<String, Long>> menuByCode = new HashMap<>();
        codes.forEach((integrationId, c) -> menuByCode.put(integrationId, menuService.resolveBaseMenus(storeId, integrationId, c)));
        return menuByCode;
    }

    /** 메뉴별 판매량. 지금 연결되지 않은 코드 · 제외 코드의 판매는 어느 메뉴에도 넣지 않는다 */
    private static Map<Long, Long> qtyByMenu(List<SalesMenuSales.Line> lines, Map<Long, Map<String, Long>> menuByCode) {
        Map<Long, Long> qty = new HashMap<>();
        for (SalesMenuSales.Line line : lines) {
            Long menuId = menuByCode.get(line.integrationId()).get(line.posMenuCode());
            if (menuId != null) {
                qty.merge(menuId, line.quantity(), Long::sum);
            }
        }
        return qty;
    }

    private static String dayCode(LocalDate day) {
        return day.getDayOfWeek().name().substring(0, 3).toLowerCase(Locale.ROOT);   // MONDAY → "mon"
    }
}
