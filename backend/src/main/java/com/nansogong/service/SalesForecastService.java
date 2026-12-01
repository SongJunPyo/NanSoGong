package com.nansogong.service;

import com.nansogong.dto.MenuResponse;
import com.nansogong.dto.SalesForecastResponse;
import com.nansogong.dto.SalesGroupBy;
import com.nansogong.dto.SalesSummaryResponse;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** #214: 기존 예측 저장·조회 계약으로 수량을 판매액으로 환산한다. 예측 생성이나 저장은 하지 않는다. */
@Service
public class SalesForecastService {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final List<String> ASSUMPTIONS = List.of(
            "예상 판매액은 현재 판매 중인 기본 메뉴의 저장된 예측 수량 × 조회 시점 현재 판매가입니다",
            "예상 판매액에는 할인·취소·옵션 판매액을 반영하지 않았습니다",
            "실제는 한국 어제까지, 오늘부터는 저장된 예측만 사용해 같은 날을 두 번 더하지 않습니다",
            "예측이 없는 메뉴·날짜는 0으로 채우거나 월말까지 연장하지 않습니다",
            "현재 판매가가 바뀌면 같은 수요예측의 환산 금액도 바뀝니다",
            "메뉴별 상한을 합쳐 매장 매출의 신뢰구간으로 해석하지 않으므로 합산 예측 범위는 제공하지 않습니다",
            "예측 생성 작업의 최신 성공·실패·자료 부족 원인은 현재 조회 계약에서 구분할 수 없습니다");

    private final StoreService stores;
    private final MenuService menus;
    private final AgentForecastService forecasts;
    private final SalesSummaryService sales;
    private final Clock clock;

    @Autowired
    public SalesForecastService(StoreService stores, MenuService menus, AgentForecastService forecasts, SalesSummaryService sales) {
        this(stores, menus, forecasts, sales, Clock.systemUTC());
    }

    SalesForecastService(StoreService stores, MenuService menus, AgentForecastService forecasts, SalesSummaryService sales, Clock clock) {
        this.stores = stores;
        this.menus = menus;
        this.forecasts = forecasts;
        this.sales = sales;
        this.clock = clock;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesForecastResponse get(Long memberId, Long storeId, LocalDate from, LocalDate to) {
        stores.checkOwner(memberId, storeId);
        if (from == null || to == null || from.getYear() < 1 || to.getYear() > 9999
                || from.isAfter(to) || ChronoUnit.DAYS.between(from, to) >= 366) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "조회 기간은 0001~9999년, 시작일과 종료일을 포함해 366일까지 입력해 주세요");
        }
        Instant asOf = clock.instant();
        LocalDate today = LocalDate.now(clock.withZone(KST));
        LocalDate actualEnd = to.isBefore(today) ? to : today.minusDays(1);
        List<SalesForecastResponse.Day> actual = new ArrayList<>();
        BigDecimal receivedActual = BigDecimal.ZERO;
        if (!from.isAfter(actualEnd)) {
            SalesSummaryResponse summary = sales.getSummary(memberId, storeId, from, actualEnd, SalesGroupBy.DAY, null, null);
            receivedActual = summary.totals().salesAmount();
            for (var bucket : summary.trend()) {
                actual.add(new SalesForecastResponse.Day(bucket.start(), bucket.salesAmount(), bucket.salesAmount(),
                        0, 0, List.of(), null, null, null));
            }
        }
        int actualDays = from.isAfter(actualEnd) ? 0 : Math.toIntExact(ChronoUnit.DAYS.between(from, actualEnd) + 1);
        int receivedActualDays = Math.toIntExact(actual.stream().filter(d -> d.amount() != null).count());
        BigDecimal actualAmount = actualDays == receivedActualDays ? receivedActual : null;

        LocalDate forecastStart = from.isAfter(today) ? from : today;
        List<MenuResponse> targets = forecastStart.isAfter(to) ? List.of() : menus.getMenus(memberId, storeId).stream()
                .filter(m -> m.menuType() == MenuType.MENU && m.deletedAt() == null && m.saleStatus() == MenuSaleStatus.ON_SALE)
                .toList();
        Map<Long, MenuResponse> prices = targets.stream().collect(Collectors.toMap(MenuResponse::id, Function.identity()));
        List<AgentForecastService.DailyForecast> values = forecastStart.isAfter(to) || targets.isEmpty() ? List.of()
                : forecasts.dailyForecasts(storeId, targets.stream().map(MenuResponse::id).toList(), forecastStart, to);
        Map<LocalDate, Map<Long, AgentForecastService.DailyForecast>> byDate = values.stream()
                .filter(v -> prices.containsKey(v.menuId()))
                .collect(Collectors.groupingBy(AgentForecastService.DailyForecast::targetDate,
                        Collectors.toMap(AgentForecastService.DailyForecast::menuId, Function.identity())));
        var limitations = new LinkedHashSet<String>();
        limitations.add("GROSS_CURRENT_PRICE_ESTIMATE");
        limitations.add("AGGREGATE_UNCERTAINTY_NOT_AVAILABLE");
        limitations.add("LATEST_RUN_STATUS_NOT_AVAILABLE");
        if (receivedActualDays < actualDays) limitations.add("ACTUAL_SALES_NOT_FULLY_RECEIVED");
        if (!forecastStart.isAfter(to) && targets.isEmpty()) limitations.add("NO_ON_SALE_MENUS");

        List<SalesForecastResponse.Day> predicted = new ArrayList<>();
        BigDecimal receivedForecast = BigDecimal.ZERO;
        int receivedRows = 0, completeDays = 0;
        LocalDate availableFrom = null, availableTo = null;
        for (LocalDate date = forecastStart; !date.isAfter(to); date = date.plusDays(1)) {
            Map<Long, AgentForecastService.DailyForecast> rows = byDate.getOrDefault(date, Map.of());
            BigDecimal subtotal = BigDecimal.ZERO;
            List<Long> missing = new ArrayList<>();
            List<Instant> dataTimes = new ArrayList<>();
            for (MenuResponse menu : targets) {
                var row = rows.get(menu.id());
                if (row == null || menu.price() == null || menu.price().signum() < 0) { missing.add(menu.id()); continue; }
                subtotal = subtotal.add(menu.price().multiply(row.predictedQty()));
                dataTimes.add(row.dataAsOf());
            }
            int received = targets.size() - missing.size();
            boolean complete = !targets.isEmpty() && missing.isEmpty();
            if (complete) completeDays++;
            if (received > 0) {
                receivedForecast = receivedForecast.add(subtotal);
                receivedRows += received;
                if (availableFrom == null) availableFrom = date;
                availableTo = date;
            }
            Instant oldest = dataTimes.stream().min(Comparator.naturalOrder()).orElse(null);
            Instant latest = dataTimes.stream().max(Comparator.naturalOrder()).orElse(null);
            Long age = oldest == null ? null : Math.max(0, ChronoUnit.DAYS.between(oldest.atZone(KST).toLocalDate(), today));
            if (age != null && age > 0) limitations.add("EARLIER_DATA_INCLUDED");
            if (oldest != null && !oldest.equals(latest)) limitations.add("MIXED_DATA_AS_OF");
            predicted.add(new SalesForecastResponse.Day(date, complete ? won(subtotal) : null, received == 0 ? null : won(subtotal),
                    targets.size(), received, List.copyOf(missing), oldest, latest, age));
        }
        if (completeDays < predicted.size()) limitations.add("FORECAST_NOT_FULLY_AVAILABLE");
        BigDecimal forecastAmount = completeDays == predicted.size() ? won(receivedForecast) : null;
        BigDecimal total = actualAmount == null || forecastAmount == null ? null : actualAmount.add(forecastAmount);
        String status = total != null ? "COMPLETE" : receivedActualDays > 0 || receivedRows > 0 ? "PARTIAL" : "UNAVAILABLE";
        return new SalesForecastResponse(storeId, from, to, today, asOf, actualDays == 0 ? null : actualEnd,
                status, asOf, values.stream().map(AgentForecastService.DailyForecast::modelVersion).distinct().sorted().toList(),
                List.copyOf(actual), List.copyOf(predicted),
                new SalesForecastResponse.Totals(actualAmount, forecastAmount, total, receivedActual,
                        predicted.isEmpty() ? BigDecimal.ZERO : receivedRows == 0 ? null : won(receivedForecast)),
                new SalesForecastResponse.Coverage(actualDays, receivedActualDays, predicted.size(), completeDays,
                        targets.size(), availableFrom, availableTo), List.copyOf(limitations), ASSUMPTIONS);
    }

    private static BigDecimal won(BigDecimal amount) { return amount.setScale(0, RoundingMode.HALF_UP); }
}
