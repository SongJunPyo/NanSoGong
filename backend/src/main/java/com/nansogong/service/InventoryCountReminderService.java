package com.nansogong.service;

import com.nansogong.dto.InventoryStockSummaryResponse;
import com.nansogong.model.InventoryStockStatus;
import com.nansogong.repository.InventoryItemRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 주간 재고 정비 알림 (UF-11 1단계 "일주일 단위로 재고 실사 · 주간 정비 알림"). LLM 이 아니라 서버 규칙이다.
 * 매주 월요일 09:00 (Asia/Seoul) 에 매장마다 알림 하나(suggestion STOCK_ALERT, 업무 키 STOCK_COUNT:{월요일})를 만든다.
 * 알림에는 이번 주에 먼저 셀 품목을 최대 {@value #MAX_ITEMS}개 담는다 (사용 중 · 초기 재고가 있는 품목만):
 *   1. CHECK_NEEDED — 추정 재고가 음수 (기록이 어긋났다)
 *   2. SHORTAGE     — 부족 (발주 전에 실제 수량을 확인)
 *   3. NOT_COUNTED  — 마지막 실사(초기 재고 포함)가 {@value #STALE_DAYS}일보다 오래됨 (오래된 것부터)
 * 담을 품목이 없어도 알림은 만든다 (정비 시간 안내는 매주 고정). 초기 재고가 있는 품목이 하나도 없는 매장은 건너뛴다.
 * 이 클래스는 트랜잭션을 열지 않는다. 매장마다 따로 커밋된다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryCountReminderService {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 알림을 주는 요일 · 시각 (알림 설정은 범위 밖이라 고정) */
    static final DayOfWeek REMIND_DAY = DayOfWeek.MONDAY;
    static final LocalTime REMIND_TIME = LocalTime.of(9, 0);
    /** 알림에 담는 최대 품목 수 */
    static final int MAX_ITEMS = 5;
    /** 마지막 실사가 이보다 오래되면 셀 품목 */
    static final int STALE_DAYS = 7;

    public static final String TITLE = "이번 주 재고 정비할 시간이에요";

    private final InventoryItemRepository inventoryItemRepository;
    private final InventoryStockService inventoryStockService;
    private final AgentSuggestionService agentSuggestionService;

    /**
     * 한 회차 결과. created = 새로 만든 알림 수, skipped = 그 주 알림이 이미 있거나 초기 재고가 있는 사용 중 품목이 없는 매장 수,
     * failed = 실패한 매장 수. 셀 품목이 없어도 알림은 만들어서 created 로 센다
     */
    public record Result(int created, int skipped, int failed) {
    }

    /** 셀 품목 한 줄 (알림 payload.items) */
    record Candidate(InventoryStockSummaryResponse stock, String reason) {
    }

    /**
     * now 가 속한 정비 주의 월요일. 월요일 09:00 전이면 아직 지난주다.
     * 예) 12월 2일(수) → 11월 30일(월), 11월 30일(월) 08:59 → 11월 23일(월)
     */
    static LocalDate weekStart(Instant now) {
        ZonedDateTime at = now.atZone(KST);
        LocalDate monday = at.toLocalDate().with(TemporalAdjusters.previousOrSame(REMIND_DAY));
        return at.isBefore(monday.atTime(REMIND_TIME).atZone(KST)) ? monday.minusWeeks(1) : monday;
    }

    /** 품목이 있는 모든 매장을 돈다 (InventoryCountReminderJob). 매장 하나가 실패해도 나머지는 계속한다 */
    public Result refreshAll() {
        Instant now = Instant.now();
        int created = 0;
        int skipped = 0;
        int failed = 0;
        for (Long storeId : inventoryItemRepository.findStoreIdsWithItems()) {
            try {
                if (refresh(storeId, now)) {
                    created++;
                } else {
                    skipped++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.warn("주간 재고 정비 알림 실패: storeId={}", storeId, e);
            }
        }
        return new Result(created, skipped, failed);
    }

    /**
     * 매장 하나의 이번 주 정비 알림을 만든다. 이미 있으면 그대로 둔다 (서버를 여러 번 켜도 한 주에 하나).
     *
     * @return 새로 만들었으면 true
     */
    public boolean refresh(Long storeId, Instant now) {
        List<InventoryStockSummaryResponse> stocks = inventoryStockService.activeStockSummaries(storeId).stream()
                .filter(stock -> stock.status() != InventoryStockStatus.NOT_INITIALIZED)
                .toList();
        if (stocks.isEmpty()) {
            return false;
        }
        LocalDate weekStart = weekStart(now);
        List<Candidate> candidates = candidates(stocks, now);
        List<Candidate> picked = candidates.subList(0, Math.min(MAX_ITEMS, candidates.size()));
        return agentSuggestionService.saveCountReminder(storeId, weekStart, TITLE, summary(picked.size(), candidates.size()),
                payload(weekStart, picked, candidates.size()), evidence(now));
    }

    /** 셀 품목 후보 (먼저 셀 것부터). 사유 순서 → 마지막 실사가 오래된 순 → 이름 순 */
    static List<Candidate> candidates(List<InventoryStockSummaryResponse> stocks, Instant now) {
        Instant staleBefore = now.minus(Duration.ofDays(STALE_DAYS));
        List<Candidate> candidates = new ArrayList<>();
        for (InventoryStockSummaryResponse stock : stocks) {
            if (stock.status() == InventoryStockStatus.CHECK_NEEDED) {
                candidates.add(new Candidate(stock, "CHECK_NEEDED"));
            } else if (stock.status() == InventoryStockStatus.SHORTAGE) {
                candidates.add(new Candidate(stock, "SHORTAGE"));
            } else if (stock.baseAt().isBefore(staleBefore)) {
                candidates.add(new Candidate(stock, "NOT_COUNTED"));
            }
        }
        List<String> order = List.of("CHECK_NEEDED", "SHORTAGE", "NOT_COUNTED");
        candidates.sort(Comparator.comparingInt((Candidate c) -> order.indexOf(c.reason()))
                .thenComparing(c -> c.stock().baseAt())
                .thenComparing(c -> c.stock().name())
                .thenComparing(c -> c.stock().itemId()));
        return candidates;
    }

    /** 예) "추정 재고와 실제 수량이 다를 수 있는 품목 3개만 확인하면 돼요" */
    static String summary(int picked, int total) {
        if (picked == 0) {
            return "꼭 확인할 품목은 없어요. 실제와 달라 보이는 품목만 실사해 주세요";
        }
        if (total > picked) {
            return "확인할 품목 %d개 중 먼저 볼 %d개를 골랐어요".formatted(total, picked);
        }
        return "추정 재고와 실제 수량이 다를 수 있는 품목 %d개만 확인하면 돼요".formatted(picked);
    }

    /** 화면이 그릴 내용. 키는 camelCase */
    static Map<String, Object> payload(LocalDate weekStart, List<Candidate> picked, int total) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Candidate c : picked) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("itemId", c.stock().itemId());
            line.put("itemName", c.stock().name());
            line.put("reason", c.reason());
            line.put("baseAt", c.stock().baseAt().toString());
            items.add(line);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "WEEKLY_COUNT");
        payload.put("weekStart", weekStart.toString());
        payload.put("items", items);
        payload.put("candidateCount", total);
        return payload;
    }

    static Map<String, Object> evidence(Instant judgedAt) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("source", "SERVER_RULE");
        evidence.put("rule", "매주 월요일 09:00 정비 알림. 셀 품목: 추정 재고 음수 → 부족 → 마지막 실사 %d일 넘음, 최대 %d개"
                .formatted(STALE_DAYS, MAX_ITEMS));
        evidence.put("judgedAt", judgedAt.toString());
        return evidence;
    }
}
