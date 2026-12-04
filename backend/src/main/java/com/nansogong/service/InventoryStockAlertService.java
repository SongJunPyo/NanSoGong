package com.nansogong.service;

import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.InventoryPolicySummary;
import com.nansogong.dto.InventoryStockSummaryResponse;
import com.nansogong.model.InventoryStockStatus;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.SuggestionStatus;
import com.nansogong.model.SuggestionUrgency;
import com.nansogong.repository.InventoryItemRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 재고 부족 알림 (구현-3-8, #142 Step 2): 재고 현황 상태로 알림(suggestion STOCK_ALERT)을 만들고 닫는다. LLM 이 아니라 서버 규칙이다.
 * - SHORTAGE(추정 재고 0 또는 발주 검토 기준 이하) → 알림 저장. 긴급도({@link #urgency}):
 *   재고 0 이거나, 소진 예상일이 "지금 주문하면 도착하는 날"(오늘 + 주 거래처 배송 기간) 이전이면 URGENT, 그 밖은 WARNING (#118)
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
    private final InventoryPolicyService inventoryPolicyService;
    private final StoreService storeService;

    /** 한 회차 결과. shortage = 부족 품목 수 (새 버전이 생겼는지와 관계없이), expired = 닫은 알림 수, failed = 실패한 품목 · 매장 수 */
    public record Result(int shortage, int expired, int failed) {
        Result plus(Result other) {
            return new Result(shortage + other.shortage, expired + other.expired, failed + other.failed);
        }
    }

    /**
     * 품목이 있는 모든 매장을 돈다 (InventoryStockAlertJob, 10분마다 · 서버 시작 때). 매장 하나가 실패해도 나머지는 계속한다.
     * 매장마다 먼저 아직 기준이 없는 품목의 운영 기준을 다시 계산한다 (#118 보완: 레시피 · 예측이 새로 생긴 품목이 다음 날까지 기다리지 않게)
     */
    public Result refreshAll() {
        Result total = new Result(0, 0, 0);
        for (Long storeId : inventoryItemRepository.findStoreIdsWithItems()) {
            try {
                inventoryPolicyService.refreshUncalculated(storeId);
            } catch (RuntimeException e) {
                log.warn("기준 없는 품목 재산정 실패 (알림은 그대로 판단): storeId={}", storeId, e);
            }
            try {
                total = total.plus(refresh(storeId));
            } catch (RuntimeException e) {
                log.warn("재고 부족 알림 갱신 실패: storeId={}", storeId, e);
                total = total.plus(new Result(0, 0, 1));
            }
        }
        return total;
    }

    /**
     * 재고 알림 확인 · 반려 (#404, 사장님 요청). 확인 · 반려한 알림은 부족이 풀리기 전까지 다시 만들지 않는다 (긴급도가 오르면 새 알림).
     * 다른 매장 403
     */
    public AgentSuggestionResponse decide(Long memberId, Long storeId, Long suggestionId, SuggestionStatus decision) {
        storeService.checkOwner(memberId, storeId);
        return agentSuggestionService.decideStockAlert(storeId, suggestionId, decision);
    }

    /** 매장 하나의 재고 부족 알림을 지금 재고에 맞춘다 */
    public Result refresh(Long storeId) {
        Instant judgedAt = Instant.now();
        LocalDate today = LocalDate.ofInstant(judgedAt, ZoneId.of("Asia/Seoul"));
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
                    SuggestionUrgency urgency = urgency(stock, today);
                    agentSuggestionService.saveStockAlert(storeId, stock.itemId(), urgency, title(stock), summary(stock),
                            payload(stock), evidence(stock, judgedAt));
                } catch (RuntimeException e) {
                    failed++;
                    log.warn("재고 부족 알림 저장 실패: storeId={}, itemId={}", storeId, stock.itemId(), e);
                }
            }
        }

        int expired = 0;
        for (Long itemId : agentSuggestionService.openStockAlertItemIds(storeId)) {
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

    /**
     * 부족 알림 긴급도. 재고 0 → URGENT. 소진 예상일 ≤ 오늘 + 배송 기간(지금 주문해도 도착 전 · 도착날에 떨어진다) → URGENT.
     * 소진 예상일 · 배송 기간을 모르면 재고 0 일 때만 URGENT (예측 없이 긴급을 만들지 않는다)
     */
    static SuggestionUrgency urgency(InventoryStockSummaryResponse stock, LocalDate today) {
        if (stock.estimatedQty().signum() == 0) {
            return SuggestionUrgency.URGENT;
        }
        Integer leadTimeDays = stock.policy() == null ? null : stock.policy().leadTimeDays();
        LocalDate depletion = stock.expectedDepletionDate();
        if (depletion != null && leadTimeDays != null && !depletion.isAfter(today.plusDays(leadTimeDays))) {
            return SuggestionUrgency.URGENT;
        }
        return SuggestionUrgency.WARNING;
    }

    /** 예) "우유 재고 부족", 재고 0 이면 "우유 재고 없음" (긴급도가 아니라 재고로 정한다: 소진 임박 긴급은 '부족') */
    static String title(InventoryStockSummaryResponse stock) {
        return stock.name() + (stock.estimatedQty().signum() == 0 ? " 재고 없음" : " 재고 부족");
    }

    /** 예) "추정 재고 18,000ml · 발주 검토 기준 19,200ml · 12월 3일 소진 예상" (기준 · 소진 예상일이 없으면 뺀다) */
    static String summary(InventoryStockSummaryResponse stock) {
        String text = "추정 재고 " + qty(stock.estimatedQty(), stock.unit());
        if (stock.reorderPoint() != null) {
            text += " · 발주 검토 기준 " + qty(stock.reorderPoint(), stock.unit());
        }
        if (stock.expectedDepletionDate() != null && stock.estimatedQty().signum() > 0) {
            text += " · %d월 %d일 소진 예상".formatted(stock.expectedDepletionDate().getMonthValue(), stock.expectedDepletionDate().getDayOfMonth());
        }
        return text;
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
        payload.put("expectedDepletionDate", stock.expectedDepletionDate() == null ? null : stock.expectedDepletionDate().toString());
        payload.put("leadTimeDays", stock.policy() == null ? null : stock.policy().leadTimeDays());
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
        evidence.put("policyBasis", policyBasis(stock.policy()));
        return evidence;
    }

    /** 운영 기준 근거 요약 (#118). 산정 전이면 null. 예측 기준 시각 · 모델 버전도 함께 */
    private static Map<String, Object> policyBasis(InventoryPolicySummary policy) {
        if (policy == null) {
            return null;
        }
        Map<String, Object> basis = new LinkedHashMap<>();
        basis.put("reason", policy.reason());
        basis.put("calculatedAt", policy.calculatedAt() == null ? null : policy.calculatedAt().toString());
        basis.put("forecastFrom", policy.forecastFrom() == null ? null : policy.forecastFrom().toString());
        basis.put("leadTimeDays", policy.leadTimeDays());
        basis.put("expectedUseReorderDays", policy.expectedUseReorderDays());
        basis.put("safetyStockReorderDays", policy.safetyStockReorderDays());
        basis.put("menusWithoutForecast", policy.menusWithoutForecast());
        basis.put("forecastModelVersion", policy.forecastModelVersion());
        basis.put("forecastDataAsOf", policy.forecastDataAsOf() == null ? null : policy.forecastDataAsOf().toString());
        return basis;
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
