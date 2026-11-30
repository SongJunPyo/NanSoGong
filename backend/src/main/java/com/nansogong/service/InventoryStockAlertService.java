package com.nansogong.service;

import com.nansogong.dto.InventoryStockSummaryResponse;
import com.nansogong.model.InventoryStockStatus;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.SuggestionUrgency;
import com.nansogong.repository.InventoryItemRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 재고 부족 알림 (구현-3-8, #142 Step 2): 재고 현황 상태로 알림(suggestion STOCK_ALERT)을 만들고 닫는다. LLM 이 아니라 서버 규칙이다.
 * - SHORTAGE(추정 재고 0 또는 발주 검토 기준 이하) → 알림 저장. 재고 0 이면 URGENT, 그 밖은 WARNING
 *   (소진 예상일 · "배송 기간 안에 떨어지면 URGENT" 는 #118 2단계에서 예측이 연결되면 더한다)
 * - CHECK_NEEDED(추정 재고 음수) → 새로 만들지도 닫지도 않는다. 부족이 아니라 기록 확인 문제지만, 이미 있던 부족 알림을 지울 이유도 아니다
 * - 그 밖(ENOUGH · NO_THRESHOLD · 사용 중지 · 삭제) → 결정 전 알림을 만료
 * 이 클래스는 트랜잭션을 열지 않는다. 품목마다 알림 저장 · 만료가 따로 커밋되어, 한 품목이 실패해도 나머지는 반영된다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryStockAlertService {

    private final InventoryItemRepository inventoryItemRepository;
    private final InventoryStockService inventoryStockService;
    private final AgentSuggestionService agentSuggestionService;

    /** 한 회차 결과. shortage = 부족 품목 수 (새 버전이 생겼는지와 관계없이), expired = 닫은 알림 수, failed = 실패한 품목 · 매장 수 */
    public record Result(int shortage, int expired, int failed) {
        Result plus(Result other) {
            return new Result(shortage + other.shortage, expired + other.expired, failed + other.failed);
        }
    }

    /** 품목이 있는 모든 매장을 돈다 (InventoryStockAlertJob, 10분마다 · 서버 시작 때). 매장 하나가 실패해도 나머지는 계속한다 */
    public Result refreshAll() {
        Result total = new Result(0, 0, 0);
        for (Long storeId : inventoryItemRepository.findStoreIdsWithItems()) {
            try {
                total = total.plus(refresh(storeId));
            } catch (RuntimeException e) {
                log.warn("재고 부족 알림 갱신 실패: storeId={}", storeId, e);
                total = total.plus(new Result(0, 0, 1));
            }
        }
        return total;
    }

    /** 매장 하나의 재고 부족 알림을 지금 재고에 맞춘다 */
    public Result refresh(Long storeId) {
        Instant judgedAt = Instant.now();
        Set<Long> keep = new HashSet<>();
        int shortage = 0;
        int failed = 0;
        for (InventoryStockSummaryResponse stock : inventoryStockService.activeStockSummaries(storeId)) {
            if (stock.status() == InventoryStockStatus.CHECK_NEEDED) {
                keep.add(stock.itemId());
            } else if (stock.status() == InventoryStockStatus.SHORTAGE) {
                keep.add(stock.itemId());
                shortage++;
                try {
                    SuggestionUrgency urgency = stock.estimatedQty().signum() == 0 ? SuggestionUrgency.URGENT : SuggestionUrgency.WARNING;
                    agentSuggestionService.saveStockAlert(storeId, stock.itemId(), urgency, title(stock, urgency), summary(stock),
                            payload(stock), evidence(stock, judgedAt));
                } catch (RuntimeException e) {
                    failed++;
                    log.warn("재고 부족 알림 저장 실패: storeId={}, itemId={}", storeId, stock.itemId(), e);
                }
            }
        }

        int expired = 0;
        for (Long itemId : agentSuggestionService.undecidedStockAlertItemIds(storeId)) {
            if (keep.contains(itemId)) {
                continue;
            }
            try {
                expired += agentSuggestionService.expireStockAlert(storeId, itemId);
            } catch (RuntimeException e) {
                failed++;
                log.warn("재고 부족 알림 만료 실패: storeId={}, itemId={}", storeId, itemId, e);
            }
        }
        return new Result(shortage, expired, failed);
    }

    /** 예) "우유 재고 부족", 재고 0 이면 "우유 재고 없음" */
    static String title(InventoryStockSummaryResponse stock, SuggestionUrgency urgency) {
        return stock.name() + (urgency == SuggestionUrgency.URGENT ? " 재고 없음" : " 재고 부족");
    }

    /** 예) "추정 재고 18,000ml · 발주 검토 기준 19,200ml" (기준이 없으면 추정 재고만) */
    static String summary(InventoryStockSummaryResponse stock) {
        String text = "추정 재고 " + qty(stock.estimatedQty(), stock.unit());
        return stock.reorderPoint() == null ? text : text + " · 발주 검토 기준 " + qty(stock.reorderPoint(), stock.unit());
    }

    /** 화면이 그릴 내용. 키는 camelCase, 값이 없으면 null 로 둔다 */
    static Map<String, Object> payload(InventoryStockSummaryResponse stock) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("itemId", stock.itemId());
        payload.put("itemName", stock.name());
        payload.put("unit", stock.unit().name());
        payload.put("estimatedQty", stock.estimatedQty());
        payload.put("reorderPoint", stock.reorderPoint());
        payload.put("targetQty", stock.targetQty());
        return payload;
    }

    /** 판단 근거: 서버 규칙 · 재고 기준점 · 판단 시각 (시각은 ISO 문자열) */
    static Map<String, Object> evidence(InventoryStockSummaryResponse stock, Instant judgedAt) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("source", "SERVER_RULE");
        evidence.put("rule", "추정 재고가 0 이거나 발주 검토 기준 이하");
        evidence.put("stockStatus", stock.status().name());
        evidence.put("baseType", stock.baseType() == null ? null : stock.baseType().name());
        evidence.put("baseAt", stock.baseAt() == null ? null : stock.baseAt().toString());
        evidence.put("lastChangedAt", stock.lastChangedAt() == null ? null : stock.lastChangedAt().toString());
        evidence.put("judgedAt", judgedAt.toString());
        return evidence;
    }

    private static String qty(BigDecimal value, ItemUnit unit) {
        String number = new DecimalFormat("#,##0.###").format(value);
        return switch (unit) {
            case G -> number + "g";
            case ML -> number + "ml";
            case EA -> number + "개";
        };
    }
}
