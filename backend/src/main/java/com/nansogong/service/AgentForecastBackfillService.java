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
import java.time.Instant;
import java.time.LocalDate;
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

    private final AgentForecastRunService runService;
    private final DemandForecastRepository demandForecastRepository;
    private final StoreService storeService;   // 매장 목록 · 정기 휴무는 매장 쪽 service 로만
    private final MenuService menuService;     // 예측할 기본 메뉴는 메뉴 쪽 service 로만
    private final AppProperties props;

    /** 모든 매장을 한 회차 채운다 (AgentForecastBackfillJob). 한 매장이 실패해도 다음 매장은 계속한다. 돌려주는 값은 저장한 실행 수 */
    public int backfillAll(Clock clock) {
        if (!props.aiService().configured()) {
            return 0;
        }
        LocalDate today = LocalDate.now(clock.withZone(KST));
        int saved = 0;
        for (Map.Entry<Long, List<String>> store : storeService.closedDaysByStore().entrySet()) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            try {
                saved += backfill(store.getKey(), menus(store.getKey()), store.getValue(), today, MAX_DAYS_PER_RUN);
            } catch (RuntimeException e) {
                log.warn("수요 예측 백필 실패 (다음 회차에 다시 한다): storeId={}", store.getKey(), e);
            }
        }
        return saved;
    }

    /**
     * 한 매장의 빠진 기준일을 오래된 날부터 최대 maxDays 번 예측해 저장한다. 돌려주는 값은 행을 1개 이상 저장한 실행 수.
     * Python 호출이 실패하면(재시도 후) 그 회차를 멈춘다. 요청을 만들 수 없는 날(판매 기록 부족 등)은 세지 않고 넘어간다.
     */
    public int backfill(Long storeId, LocalDate today, int maxDays) {
        if (!props.aiService().configured()) {
            return 0;
        }
        return backfill(storeId, menus(storeId), storeService.closedDaysByStore().getOrDefault(storeId, List.of()), today, maxDays);
    }

    private int backfill(Long storeId, List<ForecastMenu> menus, Collection<String> closedDays, LocalDate today, int maxDays) {
        if (menus.isEmpty()) {
            return 0;
        }
        int saved = 0;
        int called = 0;
        for (LocalDate d = today.minusDays(BACKFILL_DAYS); !d.isAfter(today) && called < maxDays; d = d.plusDays(1)) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            Instant asOf = d.atTime(AgentForecastInputService.BACKFILL_HOUR, 0).atZone(KST).toInstant();
            if (demandForecastRepository.existsByStoreIdAndDataAsOf(storeId, asOf)) {
                continue;
            }
            RunResult result = runService.runAsOf(storeId, menus, closedDays, d);
            if (result.outcome() == RunOutcome.NO_REQUEST) {
                continue;
            }
            called++;
            if (result.outcome() == RunOutcome.CALL_FAILED) {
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
        return saved;
    }

    private List<ForecastMenu> menus(Long storeId) {
        return menuService.forecastMenus(storeId).stream().map(m -> new ForecastMenu(m.menuId(), m.category())).toList();
    }
}
