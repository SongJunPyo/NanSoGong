package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.repository.DemandForecastRepository;
import com.nansogong.service.AgentForecastInputService.ForecastMenu;
import com.nansogong.service.AgentForecastRunService.RunOutcome;
import com.nansogong.service.AgentForecastRunService.RunResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 과거 기준일 수요 예측 백필 (#356). 재고 부족 기준(#327)이 "기간이 시작되기 전에 만든 예측"의 오차를 쓰려면
 * 과거 날마다 그날 새벽에 만들었을 예측이 있어야 한다.
 * 기준일 d = 오늘 − {@link #BACKFILL_DAYS} ~ 오늘 중 (매장, d 04:00) 실행이 없는 날을 오래된 날부터 채운다
 * (요청 모양은 AgentForecastInputService.buildAsOf). 여러 번 돌려도 결과가 같다.
 * 예측 버전은 Python 예측기가 정한다 (지금 lgbm-v2). 재고 · 매출이 읽는 버전(app.forecast.model-version)은 백필이 끝난 뒤 바꾼다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentForecastBackfillService {

    /** 오늘부터 이만큼 앞의 기준일까지 채운다 (재고 부족 기준의 오차 표본 기간과 같다) */
    public static final int BACKFILL_DAYS = 90;
    /**
     * 매장마다 한 회차에 Python 을 부르는 최대 기준일 수 (한 번 부르는 데 1 ~ 2초).
     * 기간 전체(91일)라 첫 회차에 다 채운다: 데모 매장 3곳이면 몇 분, 잠금 상한(50분) 안이다
     */
    public static final int MAX_DAYS_PER_RUN = BACKFILL_DAYS + 1;
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 데모 데이터(infra/demo-data/90_forecast.sql)가 넣는 예측 버전. Python 실행이 아니라 빠진 날을 셀 때 세지 않는다 */
    static final String DEMO_VERSION = "demo-seasonal-v1";

    private final AgentForecastRunService runService;
    private final DemandForecastRepository demandForecastRepository;
    private final StoreService storeService;   // 매장 목록 · 정기 휴무는 매장 쪽 service 로만
    private final MenuService menuService;     // 예측할 기본 메뉴는 메뉴 쪽 service 로만
    private final AppProperties props;

    /**
     * 모든 매장을 한 회차 채운다 (AgentForecastBackfillJob). 한 매장이 실패해도 다음 매장은 계속한다. 돌려주는 값은 저장한 실행 수.
     * Python 에 닿지 않으면(AI_SERVICE_UNAVAILABLE) 회차 전체를 멈춘다: 매장마다 시간 초과 × 재시도를 기다리면 잠금 시간을 넘긴다.
     * 마지막 기준일 = 오늘, 다만 04시 전이면 어제 (dataAsOf 가 아직 오지 않은 시각이 되지 않게)
     */
    public int backfillAll(Clock clock) {
        if (!props.aiService().configured()) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now(clock.withZone(KST));
        LocalDate lastDay = now.getHour() < AgentForecastInputService.BACKFILL_HOUR ? now.toLocalDate().minusDays(1) : now.toLocalDate();
        int saved = 0;
        for (Map.Entry<Long, List<String>> store : storeService.closedDaysByStore().entrySet()) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            try {
                Progress progress = backfill(store.getKey(), menus(store.getKey()), store.getValue(), lastDay, MAX_DAYS_PER_RUN);
                saved += progress.saved();
                if (progress.unavailable()) {
                    log.warn("수요 예측 백필: Python 에 닿지 않아 나머지 매장은 다음 회차에 한다");
                    break;
                }
            } catch (RuntimeException e) {
                log.warn("수요 예측 백필 실패 (다음 회차에 다시 한다): storeId={}", store.getKey(), e);
            }
        }
        return saved;
    }

    /** 한 매장 결과. unavailable = Python 에 닿지 않아 멈춤 */
    private record Progress(int saved, boolean unavailable) {}

    /**
     * 한 매장의 빠진 기준일을 오래된 날부터 최대 maxDays 번 예측해 저장한다. 돌려주는 값은 행을 1개 이상 저장한 실행 수.
     * Python 호출이 실패하면(재시도 후) 그 회차를 멈춘다. 요청을 만들 수 없는 날(판매 기록 부족 등)은 세지 않고 넘어간다.
     */
    public int backfill(Long storeId, LocalDate today, int maxDays) {
        if (!props.aiService().configured()) {
            return 0;
        }
        return backfill(storeId, menus(storeId), storeService.closedDaysByStore().getOrDefault(storeId, List.of()), today, maxDays).saved();
    }

    private Progress backfill(Long storeId, List<ForecastMenu> menus, Collection<String> closedDays, LocalDate today, int maxDays) {
        if (menus.isEmpty()) {
            return new Progress(0, false);
        }
        boolean unavailable = false;
        int saved = 0;
        int called = 0;
        for (LocalDate d = today.minusDays(BACKFILL_DAYS); !d.isAfter(today) && called < maxDays; d = d.plusDays(1)) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            // 그 한국 날짜에 실행이 있으면 (백필 04:00 · 매일 작업의 실제 실행 시각) 채운 날이다
            if (demandForecastRepository.existsByStoreIdAndModelVersionNotAndDataAsOfGreaterThanEqualAndDataAsOfLessThan(storeId, DEMO_VERSION,
                    d.atStartOfDay(KST).toInstant(), d.plusDays(1).atStartOfDay(KST).toInstant())) {
                continue;
            }
            RunResult result = runService.runAsOf(storeId, menus, closedDays, d);
            if (result.outcome() == RunOutcome.NO_REQUEST) {
                continue;
            }
            called++;
            if (result.outcome() == RunOutcome.CALL_FAILED) {
                unavailable = AgentAiClient.UNAVAILABLE.equals(result.errorCode());
                log.warn("수요 예측 백필 멈춤 (다음 회차에 이어서): storeId={} 기준일 {} code={}", storeId, d, result.errorCode());
                break;
            }
            if (result.outcome() == RunOutcome.SAVED && result.savedRows() > 0) {
                saved++;
            }
        }
        if (called > 0) {
            log.info("수요 예측 백필 storeId={} 호출 {}일 저장 {}일", storeId, called, saved);
        }
        return new Progress(saved, unavailable);
    }

    private List<ForecastMenu> menus(Long storeId) {
        return menuService.forecastMenus(storeId).stream().map(m -> new ForecastMenu(m.menuId(), m.category())).toList();
    }
}
