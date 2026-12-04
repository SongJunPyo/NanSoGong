package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.service.AgentForecastClient.ForecastRequest;
import com.nansogong.service.AgentForecastClient.MenuSales;
import com.nansogong.service.AgentForecastInputService.ForecastMenu;
import com.nansogong.service.AgentForecastService.SaveResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 수요 예측 실행 (#93 · #100): 매장마다 입력 집계 → Python /forecast → 검증 · 저장.
 * Python 을 기다리는 동안 DB 트랜잭션을 잡지 않는다 (집계 · 저장이 각자 짧은 트랜잭션).
 * 실패하면 저장하지 않고 마지막 예측을 유지한다. 로그에 판매량을 넣지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentForecastRunService {

    /** 500 · 503 · 연결 실패일 때 첫 호출 포함 최대 호출 수 · 간격 (계약: 짧게 몇 번) */
    static final int MAX_ATTEMPTS = 3;
    static final Duration RETRY_DELAY = Duration.ofSeconds(1);
    /** 연결 실패 · 시간 초과(AI_SERVICE_UNAVAILABLE)로 끝난 매장이 이만큼 이어지면 그 회차를 멈춘다 */
    static final int MAX_UNAVAILABLE_IN_ROW = 3;
    /** 한 회차에 쓰는 시간. 04:00 에 시작해 04:30 재고 운영 기준 산정 전에 끝낸다 (잠금 50분보다도 짧다) */
    static final Duration RUN_LIMIT = Duration.ofMinutes(25);

    private final AgentForecastInputService inputService;
    private final AgentForecastClient client;
    private final AgentForecastService forecastService;
    private final StoreService storeService;   // 매장 목록 · 정기 휴무는 매장 쪽 service 로만
    private final MenuService menuService;     // 예측할 기본 메뉴는 메뉴 쪽 service 로만
    private final AppProperties props;

    /**
     * stores: 확인한 매장 수, saved: 예측 행을 1개 이상 새로 저장한 매장 수 (모든 메뉴가 INSUFFICIENT_DATA 면 세지 않는다),
     * failed: 호출 실패 · 응답 거절 · 처리 중 오류가 난 매장 수
     */
    public record RunAllResult(int stores, int saved, int failed) {}

    /**
     * 모든 매장을 차례로 실행한다 (AgentForecastJob 이 매일 부른다). 한 매장이 실패해도 다음 매장은 계속한다.
     * AI 서비스가 설정되지 않았으면 부르지 않는다 (매장마다 실패 로그만 쌓이지 않게).
     * 다음 때는 나머지 매장을 건너뛴다 (마지막 예측 유지, 다음 날 다시 한다):
     * 남은 시간({@link #RUN_LIMIT})으로 한 매장의 호출 · 재시도를 다 못 마칠 때, Python 이 연속으로 응답하지 않을 때, 서버가 멈추는 중일 때.
     *
     * @param clock 매장마다 집계 시각(dataAsOf)을 새로 읽는다 (앞 매장을 처리하는 동안 시간이 지나므로)
     */
    public RunAllResult runAll(Clock clock) {
        if (!props.aiService().configured()) {
            log.info("수요 예측: AI 서비스가 설정되지 않아 건너뜀");
            return new RunAllResult(0, 0, 0);
        }
        Instant deadline = Instant.now(clock).plus(RUN_LIMIT);
        Duration perStore = worstCasePerStore();
        int stores = 0;
        int saved = 0;
        int failed = 0;
        int unavailableInRow = 0;
        for (Map.Entry<Long, List<String>> store : storeService.closedDaysByStore().entrySet()) {
            if (Thread.currentThread().isInterrupted()) {
                log.info("수요 예측: 서버가 멈추는 중이라 나머지 매장은 다음 회차에 한다");
                break;
            }
            if (Instant.now(clock).plus(perStore).isAfter(deadline)) {
                log.warn("수요 예측: 남은 시간 안에 매장 하나를 다 마칠 수 없어 나머지 매장은 다음 회차에 한다");
                break;
            }
            if (unavailableInRow >= MAX_UNAVAILABLE_IN_ROW) {
                // 매장마다 시간 초과까지 기다리면 잠금 시간 · 04:30 재고 운영 기준을 넘길 수 있다
                log.warn("수요 예측: Python 이 {}번 연속 응답하지 않아 나머지 매장은 다음 회차에 한다", unavailableInRow);
                break;
            }
            stores++;
            Long storeId = store.getKey();
            try {
                List<ForecastMenu> menus = menuService.forecastMenus(storeId).stream()
                        .map(menu -> new ForecastMenu(menu.menuId(), menu.category())).toList();
                RunResult result = run(storeId, menus, store.getValue(), Instant.now(clock));
                if (AgentAiClient.UNAVAILABLE.equals(result.errorCode())) {
                    unavailableInRow++;
                } else if (result.outcome() != RunOutcome.NO_REQUEST) {
                    unavailableInRow = 0;   // Python 이 응답했을 때만. 부르지 않은 매장은 세지 않는다
                }
                switch (result.outcome()) {
                    case SAVED -> saved += result.savedRows() > 0 ? 1 : 0;
                    case CALL_FAILED, REJECTED -> failed++;
                    case NO_REQUEST, ALREADY_SAVED -> { }
                }
            } catch (RuntimeException e) {
                log.warn("수요 예측 실패 (마지막 예측 유지): storeId={}", storeId, e);
                failed++;
            }
        }
        return new RunAllResult(stores, saved, failed);
    }

    /** 한 매장에서 Python 을 가장 오래 기다리는 시간: 호출마다 연결 + 응답 제한 시간, 그 사이 재시도 간격 */
    private Duration worstCasePerStore() {
        Duration perCall = props.external().connectTimeout().plus(props.aiService().forecastReadTimeout());
        return perCall.multipliedBy(MAX_ATTEMPTS).plus(RETRY_DELAY.multipliedBy(MAX_ATTEMPTS - 1));
    }

    /** savedRows 는 SAVED 일 때 저장한 행 수 (모든 메뉴가 INSUFFICIENT_DATA 면 0), errorCode 는 CALL_FAILED 일 때만 */
    public record RunResult(RunOutcome outcome, int savedRows, String errorCode) {}

    public enum RunOutcome {
        NO_REQUEST,      // 기본 메뉴 없음 · 판매를 받은 적 없음 · 수집 완료일 모름 · 수집이 멈춰 예측할 날 없음 (부르지 않음)
        SAVED,
        ALREADY_SAVED,   // 같은 실행(dataAsOf)을 이미 저장함
        REJECTED,        // 응답이 계약에 어긋나 저장하지 않음
        CALL_FAILED      // 호출 실패 (재시도까지 실패했거나 다시 보내도 같은 오류)
    }

    /**
     * 메뉴 목록 · 정기 휴무 요일 · now 의 뜻은 AgentForecastInputService.build 와 같다.
     * 집계 · 저장 중 예외(메뉴 번호 중복 · DB 오류 등)는 그대로 던진다. 여러 매장을 도는 쪽이 매장마다 잡고 다음 매장으로 넘어간다
     */
    public RunResult run(Long storeId, List<ForecastMenu> menus, Collection<String> closedDays, Instant now) {
        return call(storeId, inputService.build(storeId, menus, closedDays, now));
    }

    /**
     * 기준일 startDay 로 예측해 저장한다 (#356 과거 예측 백필). 요청 모양은 AgentForecastInputService.buildAsOf,
     * 호출 · 재시도 · 저장은 {@link #run} 과 같다
     */
    public RunResult runAsOf(Long storeId, List<ForecastMenu> menus, Collection<String> closedDays, LocalDate startDay) {
        return call(storeId, inputService.buildAsOf(storeId, menus, closedDays, startDay));
    }

    private RunResult call(Long storeId, Optional<ForecastRequest> built) {
        if (built.isEmpty()) {
            return new RunResult(RunOutcome.NO_REQUEST, 0, null);
        }
        ForecastRequest request = built.get();
        AgentForecastClient.Result result = client.forecast(request);
        for (int attempt = 1; !result.ok() && result.retryable() && attempt < MAX_ATTEMPTS; attempt++) {
            try {
                Thread.sleep(RETRY_DELAY);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();   // 서버 종료 중: 더 시도하지 않는다
                break;
            }
            result = client.forecast(request);
        }
        if (!result.ok()) {
            log.warn("수요 예측 실패 (마지막 예측 유지): storeId={} code={}", storeId, result.errorCode());
            return new RunResult(RunOutcome.CALL_FAILED, 0, result.errorCode());
        }
        SaveResult saved = forecastService.saveForecasts(storeId, request.menus().stream().map(MenuSales::menuId).toList(),
                request.targetFrom(), request.targetTo(), request.dataAsOf(), result.response());
        RunOutcome outcome = switch (saved.outcome()) {
            case SAVED -> RunOutcome.SAVED;
            case ALREADY_SAVED -> RunOutcome.ALREADY_SAVED;
            case REJECTED -> RunOutcome.REJECTED;
        };
        return new RunResult(outcome, saved.savedRows(), null);
    }
}
