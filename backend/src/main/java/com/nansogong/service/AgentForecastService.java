package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.model.DemandForecast;
import com.nansogong.repository.DemandForecastRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * 수요 예측 (demand_forecast) 조회 · 저장. 다른 도메인은 표 대신 이 서비스로 예측을 읽는다 (#126, 재고 운영 기준 #118 용).
 * 저장은 Python /forecast 응답을 검증한 뒤 한다 (#93, 계약 contracts/forecast/).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentForecastService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 모델이 한 번에 예측하는 날 수 (contracts/forecast: targetTo ≤ historyTo + 14) */
    private static final int FORECAST_DAYS = 14;

    private static final String OK = "OK";
    private static final String INSUFFICIENT_DATA = "INSUFFICIENT_DATA";
    private static final BigDecimal MAX_QTY = new BigDecimal("99999999.99");   // DECIMAL(10,2)

    private final DemandForecastRepository demandForecastRepository;
    private final AppProperties props;

    /** 예측 한 줄. upperQty 는 표에서 비어 있으면 null */
    public record DailyForecast(Long menuId, LocalDate targetDate, BigDecimal predictedQty, BigDecimal upperQty,
                                String modelVersion, Instant dataAsOf) {}

    /** Python /forecast 응답 (forecast.response.json). 수량은 문자열 소수로 온다 */
    public record ForecastResponse(String modelVersion, Instant dataAsOf, List<MenuForecast> menus) {}

    /** status: OK 면 예측 기간의 모든 날, INSUFFICIENT_DATA 면 빈 목록 */
    public record MenuForecast(Long menuId, String status, List<DayForecast> forecasts) {}

    public record DayForecast(LocalDate targetDate, BigDecimal predictedQty, BigDecimal lowerQty, BigDecimal upperQty,
                              Map<String, Object> drivers) {}

    /**
     * 저장 결과. SAVED 인데 savedRows 가 0 이면 모든 메뉴가 INSUFFICIENT_DATA.
     * 저장한 행이 없으면 같은 실행을 다시 보내도 ALREADY_SAVED 가 아니라 다시 SAVED · 0 이다 (남는 행이 없어서)
     */
    public record SaveResult(SaveOutcome outcome, int savedRows) {}

    public enum SaveOutcome {
        SAVED,
        ALREADY_SAVED,   // 같은 실행(매장 · 버전 · dataAsOf)을 이미 저장함
        REJECTED         // 요청 · 응답이 계약에 어긋나 아무것도 저장하지 않음 (마지막 예측 유지)
    }

    /**
     * 매장 메뉴들의 from ~ to (양 끝 포함) 일 예측. 버전은 설정 app.forecast.model-version.
     * 예측이 없는 날 · 메뉴 · 다른 매장 메뉴는 빠진다 (0으로 채우지 않는다). 매장 권한은 부르는 쪽이 확인한다.
     */
    @Transactional(readOnly = true)
    public List<DailyForecast> dailyForecasts(Long storeId, Collection<Long> menuIds, LocalDate from, LocalDate to) {
        if (menuIds.isEmpty()) {
            return List.of();
        }
        return demandForecastRepository.findLatest(storeId, props.forecast().modelVersion(), menuIds, from, to).stream()
                .map(f -> new DailyForecast(f.getMenuId(), f.getTargetDate(), f.getPredictedQty(), f.getUpperQty(),
                        f.getModelVersion(), f.getDataAsOf()))
                .toList();
    }

    /**
     * 시작일마다 "그날 전에 만든" 예측 (#356, 재고 부족 기준의 예측 오차 표본 #327).
     * firstDay ~ lastDay 의 시작일 d 마다, dataAsOf 의 한국 날짜가 d 이하인 실행 중 가장 늦은 실행의 d ~ d + 13 예측을 준다
     * (매일 작업 · 백필은 d 04:00 에 d − 1 까지의 판매로 예측한다). 그런 실행이 없는 d 는 키가 없다.
     * 버전은 설정 app.forecast.model-version. 실행에 없는 메뉴 · 날은 빠진다 (0으로 채우지 않는다). 매장 권한은 부르는 쪽이 확인한다.
     */
    @Transactional(readOnly = true)
    public Map<LocalDate, List<DailyForecast>> forecastsByStartDay(Long storeId, Collection<Long> menuIds, LocalDate firstDay, LocalDate lastDay) {
        if (menuIds.isEmpty() || lastDay.isBefore(firstDay)) {
            return Map.of();
        }
        // 첫 시작일 전에 만든 실행도 첫 시작일에 쓰일 수 있다: 예측 길이(14일)만큼 앞의 실행부터 읽는다
        Instant asOfFrom = firstDay.minusDays(FORECAST_DAYS - 1L).atStartOfDay(KST).toInstant();   // d − 13 실행까지 d 를 예측한다
        Instant asOfTo = lastDay.plusDays(1).atStartOfDay(KST).toInstant();
        TreeMap<Instant, List<DailyForecast>> runs = new TreeMap<>();
        for (DemandForecastRepository.RunRow f : demandForecastRepository.findRuns(storeId, props.forecast().modelVersion(), menuIds, asOfFrom, asOfTo)) {
            runs.computeIfAbsent(f.getDataAsOf(), k -> new ArrayList<>()).add(new DailyForecast(f.getMenuId(), f.getTargetDate(),
                    f.getPredictedQty(), f.getUpperQty(), f.getModelVersion(), f.getDataAsOf()));
        }
        Map<LocalDate, List<DailyForecast>> byStart = new TreeMap<>();
        for (LocalDate d = firstDay; !d.isAfter(lastDay); d = d.plusDays(1)) {
            Map.Entry<Instant, List<DailyForecast>> run = runs.lowerEntry(d.plusDays(1).atStartOfDay(KST).toInstant());
            if (run == null) {
                continue;
            }
            LocalDate start = d;
            LocalDate end = d.plusDays(FORECAST_DAYS - 1L);
            List<DailyForecast> window = run.getValue().stream()
                    .filter(f -> !f.targetDate().isBefore(start) && !f.targetDate().isAfter(end))
                    .toList();
            if (!window.isEmpty()) {
                byStart.put(d, window);
            }
        }
        return byStart;
    }

    /**
     * 예측 요청(menuIds 순서 · targetFrom ~ targetTo · dataAsOf)에 대한 응답을 검증하고 OK 메뉴만 새 행으로 저장한다.
     * 하나라도 계약에 어긋나면 아무것도 저장하지 않는다 (마지막 예측 유지). 같은 실행을 이미 저장했으면 건너뛴다.
     * menuIds 는 이 매장의 기본 메뉴여야 한다 (부르는 쪽이 매장 메뉴로 요청을 만든다).
     * 같은 실행이 동시에 두 번 오면 늦은 쪽은 UNIQUE 제약으로 실패한다. dataAsOf 는 실행마다 새 값이라
     * 같은 실행이 겹치지 않으면(스케줄러 ShedLock) 생기지 않는다.
     */
    @Transactional
    public SaveResult saveForecasts(Long storeId, List<Long> menuIds, LocalDate targetFrom, LocalDate targetTo,
                                    Instant dataAsOf, ForecastResponse response) {
        String invalid = targetFrom == null || targetTo == null || targetFrom.isAfter(targetTo) || dataAsOf == null
                || menuIds == null || menuIds.stream().anyMatch(Objects::isNull)
                || menuIds.stream().distinct().count() != menuIds.size()   // 겹친 메뉴는 UNIQUE 제약에 걸린다
                ? "REQUEST" : null;
        // Python datetime · PostgreSQL TIMESTAMPTZ 는 마이크로초까지라 그 단위로 비교 · 저장한다
        Instant asOf = dataAsOf == null ? null : dataAsOf.truncatedTo(ChronoUnit.MICROS);
        if (invalid == null) {
            invalid = invalidReason(menuIds, targetFrom.datesUntil(targetTo.plusDays(1)).toList(), asOf, response);
        }
        if (invalid != null) {
            log.warn("수요 예측 응답 거부: storeId={} reason={}", storeId, invalid);
            return new SaveResult(SaveOutcome.REJECTED, 0);
        }
        if (!response.modelVersion().equals(props.forecast().modelVersion())) {
            // 버전을 바꿀 때는 새 버전 예측을 먼저 저장한 뒤 설정을 바꾸므로 저장은 한다
            log.warn("수요 예측 버전이 설정과 다름: storeId={} response={} setting={} (조회되지 않음)",
                    storeId, response.modelVersion(), props.forecast().modelVersion());
        }
        if (demandForecastRepository.existsByStoreIdAndModelVersionAndDataAsOf(storeId, response.modelVersion(), asOf)) {
            return new SaveResult(SaveOutcome.ALREADY_SAVED, 0);
        }
        List<DemandForecast> rows = new ArrayList<>();
        for (MenuForecast menu : response.menus()) {
            if (!OK.equals(menu.status())) {
                continue;   // INSUFFICIENT_DATA: 0 으로 저장하지 않고 마지막 예측 유지
            }
            for (DayForecast d : menu.forecasts()) {
                rows.add(DemandForecast.create(storeId, menu.menuId(), d.targetDate(), d.predictedQty(), d.lowerQty(),
                        d.upperQty(), response.modelVersion(), d.drivers(), asOf));
            }
        }
        demandForecastRepository.saveAll(rows);
        return new SaveResult(SaveOutcome.SAVED, rows.size());   // 전부 INSUFFICIENT_DATA 면 0행
    }

    /** 계약에 맞으면 null, 아니면 로그용 이유 (값 원문은 넣지 않는다) */
    private static String invalidReason(List<Long> menuIds, List<LocalDate> targetDates, Instant dataAsOf,
                                        ForecastResponse response) {
        if (response == null || response.menus() == null || response.menus().stream().anyMatch(Objects::isNull)) {
            return "EMPTY_RESPONSE";
        }
        String version = response.modelVersion();
        if (version == null || version.isBlank() || version.length() > 30) {
            return "MODEL_VERSION";
        }
        if (response.dataAsOf() == null || !dataAsOf.equals(response.dataAsOf().truncatedTo(ChronoUnit.MICROS))) {
            return "DATA_AS_OF_MISMATCH";
        }
        if (!menuIds.equals(response.menus().stream().map(MenuForecast::menuId).toList())) {
            return "MENU_MISMATCH";
        }
        for (MenuForecast menu : response.menus()) {
            if (INSUFFICIENT_DATA.equals(menu.status())) {
                if (menu.forecasts() == null || !menu.forecasts().isEmpty()) {
                    return "STATUS";   // 예측하지 않았다면서 예측이 있음
                }
                continue;
            }
            if (!OK.equals(menu.status()) || menu.forecasts() == null) {
                return "STATUS";
            }
            if (menu.forecasts().stream().anyMatch(d -> d == null || d.targetDate() == null)
                    || !targetDates.equals(menu.forecasts().stream().map(DayForecast::targetDate).sorted().toList())) {
                return "TARGET_DATES";
            }
            for (DayForecast d : menu.forecasts()) {
                if (!validQty(d.predictedQty()) || !optionalQty(d.lowerQty()) || !optionalQty(d.upperQty())
                        || (d.lowerQty() != null && d.lowerQty().compareTo(d.predictedQty()) > 0)
                        || (d.upperQty() != null && d.upperQty().compareTo(d.predictedQty()) < 0)) {
                    return "QTY";
                }
            }
        }
        return null;
    }

    /** 0 이상, DECIMAL(10,2) 에 반올림 없이 들어감. "39.500" 처럼 끝의 0 은 Python(decimal_places=2)처럼 허용 */
    private static boolean validQty(BigDecimal q) {
        // 범위를 먼저 봐서 "1E+2147483647" 같은 값에서 stripTrailingZeros 가 넘치지 않게 한다
        return q != null && q.signum() >= 0 && q.compareTo(MAX_QTY) <= 0 && q.stripTrailingZeros().scale() <= 2;
    }

    private static boolean optionalQty(BigDecimal q) {
        return q == null || validQty(q);
    }
}
