package com.nansogong.service;

import com.nansogong.service.AgentForecastClient.ForecastRequest;
import com.nansogong.service.AgentForecastClient.MenuSales;
import com.nansogong.service.AgentForecastInputService.ForecastMenu;
import com.nansogong.service.AgentForecastService.SaveResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 한 매장 수요 예측 실행 (#93 · #100): 입력 집계 → Python /forecast → 검증 · 저장.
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

    private final AgentForecastInputService inputService;
    private final AgentForecastClient client;
    private final AgentForecastService forecastService;

    /** savedRows 는 SAVED 일 때 저장한 행 수 (모든 메뉴가 INSUFFICIENT_DATA 면 0), errorCode 는 CALL_FAILED 일 때만 */
    public record RunResult(RunOutcome outcome, int savedRows, String errorCode) {}

    public enum RunOutcome {
        NO_REQUEST,      // 기본 메뉴 없음 · 판매를 받은 적 없음 · 동기화가 멈춰 예측할 날 없음 (부르지 않음)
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
        Optional<ForecastRequest> built = inputService.build(storeId, menus, closedDays, now);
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
