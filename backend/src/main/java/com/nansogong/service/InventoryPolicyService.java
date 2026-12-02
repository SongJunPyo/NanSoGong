package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.model.InventoryItem;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.service.InventoryPolicyCalculator.DailyForecast;
import com.nansogong.service.InventoryPolicyCalculator.Reason;
import com.nansogong.service.InventoryPolicyCalculator.Result;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 재고 운영 기준 산정 · 저장 (구현-3-3, #118 2단계). 매일 작업(InventoryPolicyJob)이 매장마다 부른다. LLM 이 아니라 코드 계산이다.
 * 매장 하나에서:
 *   기본 메뉴별 품목 사용량 (메뉴 계약 RecipeService.baseUsageByMenu, #129)
 *   → 그 메뉴들의 날별 예측 (에이전트 계약 AgentForecastService.dailyForecasts, #126. 버전은 app.forecast.model-version)
 *   → 품목의 주 거래처 배송 기간 (발주 계약 PurchaseSupplierService.leadTimeDaysOf)
 *   → InventoryPolicyCalculator → item.applyPolicy (발주 검토 기준 · 목표 확보 수량 · 근거)
 * 사용 중 품목만 바꾼다 (사용 중지 품목은 재고 현황 · 알림에서 빠지므로 마지막 값을 그대로 둔다).
 * 데이터가 없으면 두 기준을 비우고 근거 reason 에 사유를 남긴다 (0 으로 두지 않는다: domain.md 재고 계산 17).
 * 같은 입력이면 같은 기준이 나온다 (근거의 calculatedAt 만 다르다).
 * 언제 계산하나 (domain.md 재고 계산 17):
 *   - 매일 04:30 · 서버 시작 때 매장 전체 (InventoryPolicyJob)
 *   - 품목 등록 · 주문 방법(주 거래처) 저장 · 거래처 배송 기간 수정 직후 그 매장 전체 ({@link #refreshAfterCommit})
 *   - 10분마다 아직 기준이 없는 품목만 (InventoryStockAlertJob → {@link #refreshUncalculated}): 레시피 · 예측이 새로 생긴 품목을 잡는다
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryPolicyService {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final InventoryItemRepository inventoryItemRepository;
    private final RecipeService recipeService;
    private final AgentForecastService agentForecastService;
    private final PurchaseSupplierService purchaseSupplierService;
    private final PlatformTransactionManager transactionManager;
    private final AppProperties appProperties;

    /**
     * 자동 산정을 켜는지 (AppProperties.Inventory.policyJobEnabled: 매일 작업과 같은 설정). 꺼져 있으면 저장 뒤 · 10분마다 다시 계산도 하지 않는다.
     * 테스트 설정은 꺼서 다른 테스트 품목의 기준을 바꾸지 않는다 (자동 산정을 확인하는 테스트만 켠다)
     */
    private boolean autoRefresh;

    @PostConstruct
    void readSettings() {
        autoRefresh = appProperties.inventory().policyJobEnabled();
    }

    /** 한 매장 결과. calculated = 기준을 정한 품목 수, notCalculated = 사유를 남기고 비운 품목 수 */
    public record RefreshResult(int calculated, int notCalculated) {
    }

    /** 품목이 있는 매장 번호들 (작업이 하나씩 부른다) */
    @Transactional(readOnly = true)
    public List<Long> storeIds() {
        return inventoryItemRepository.findStoreIdsWithItems();
    }

    /** 매장 하나의 사용 중 품목 운영 기준을 지금 데이터로 다시 계산해 저장한다. 기준일 = 오늘 (Asia/Seoul) */
    @Transactional
    public RefreshResult refresh(Long storeId) {
        return refresh(storeId, Instant.now());
    }

    /** 계산 시각을 받는다 (테스트용 · 기준일 = at 의 한국 날짜) */
    @Transactional
    public RefreshResult refresh(Long storeId, Instant at) {
        return refresh(storeId, at, false);
    }

    /**
     * 아직 기준이 없는 품목만 다시 계산한다 (산정 전이거나 근거에 사유가 있는 품목). 기준이 있는 품목은 매일 회차까지 그대로 둔다.
     * 다시 계산해도 같은 사유면 근거를 바꾸지 않는다 (10분마다 돌아도 산정 시각만 바뀌는 쓰기가 생기지 않게).
     * 자동 산정이 꺼져 있으면 하지 않는다 (0 · 0).
     */
    @Transactional
    public RefreshResult refreshUncalculated(Long storeId) {
        if (!autoRefresh) {
            return new RefreshResult(0, 0);
        }
        return refresh(storeId, Instant.now(), true);
    }

    /**
     * 품목 · 거래처 저장이 커밋된 뒤 이 매장 기준을 다시 계산한다 (따로 커밋). 트랜잭션 밖이면 바로 한다.
     * 실패해도 저장은 그대로다 (로그만 남기고 다음 회차에 맞춘다). 자동 산정이 꺼져 있으면 하지 않는다.
     */
    public void refreshAfterCommit(Long storeId) {
        if (!autoRefresh) {
            return;
        }
        Runnable run = () -> {
            try {
                TransactionTemplate tx = new TransactionTemplate(transactionManager);
                tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                tx.executeWithoutResult(status -> refresh(storeId, Instant.now(), false));
            } catch (RuntimeException e) {
                log.warn("저장 뒤 재고 운영 기준 산정 실패 (다음 회차에 맞춘다): storeId={}", storeId, e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    run.run();
                }
            });
        } else {
            run.run();
        }
    }

    private RefreshResult refresh(Long storeId, Instant at, boolean onlyUncalculated) {
        LocalDate from = LocalDate.ofInstant(at, KST);
        List<InventoryItem> items = inventoryItemRepository.findByStoreIdAndActiveAndNameContainingIgnoreCaseOrderByNameAscIdAsc(storeId, true, "");
        if (items.isEmpty()) {
            return new RefreshResult(0, 0);
        }

        // 품목 → (메뉴 → 메뉴 1개당 사용량)
        Map<Long, Map<Long, BigDecimal>> usageByItem = new HashMap<>();
        recipeService.baseUsageByMenu(storeId, at).forEach((menuId, usage) -> usage.forEach((itemId, qty) ->
                usageByItem.computeIfAbsent(itemId, k -> new TreeMap<>()).put(menuId, qty)));

        Set<Long> supplierIds = items.stream().map(InventoryItem::getDefaultSupplierId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Integer> leadTimes = purchaseSupplierService.leadTimeDaysOf(storeId, supplierIds);

        // 가장 긴 배송 기간 + 정기 검토까지, 그리고 소진 예상일을 볼 날 수만큼 예측을 한 번에 읽는다
        int maxLead = leadTimes.values().stream().max(Comparator.naturalOrder()).orElse(0);
        int horizon = Math.max(maxLead + InventoryPolicyCalculator.REVIEW_DAYS, InventoryPolicyCalculator.DEPLETION_DAYS);
        Set<Long> menuIds = usageByItem.values().stream().flatMap(m -> m.keySet().stream()).collect(Collectors.toSet());
        List<AgentForecastService.DailyForecast> rows = agentForecastService.dailyForecasts(storeId, menuIds, from, from.plusDays(horizon - 1L));
        Map<Long, Map<LocalDate, DailyForecast>> forecastsByMenu = new HashMap<>();
        for (AgentForecastService.DailyForecast row : rows) {
            forecastsByMenu.computeIfAbsent(row.menuId(), k -> new HashMap<>())
                    .put(row.targetDate(), new DailyForecast(row.predictedQty(), row.upperQty()));
        }
        Map<String, Object> forecastSource = forecastSource(rows);

        int calculated = 0;
        for (InventoryItem item : items) {
            if (onlyUncalculated && hasPolicy(item)) {
                calculated++;
                continue;
            }
            Map<Long, BigDecimal> usage = usageByItem.getOrDefault(item.getId(), Map.of());
            Result result;
            if (!usage.isEmpty() && item.getDefaultSupplierId() == null) {
                result = Result.notCalculated(Reason.NO_SUPPLIER, at);
            } else {
                Integer leadTime = item.getDefaultSupplierId() == null ? null : leadTimes.get(item.getDefaultSupplierId());
                result = InventoryPolicyCalculator.calculate(usage, forecastsByMenu, from, leadTime, at);
            }
            Map<String, Object> basis = new LinkedHashMap<>(result.basis());
            if (basis.containsKey("forecastFrom")) {
                basis.putAll(forecastSource);   // 예측을 본 품목에만: 어떤 예측(버전 · 기준 시각)으로 계산했는지
            }
            if (onlyUncalculated && !result.calculated() && item.getPolicyBasis() != null
                    && Objects.equals(item.getPolicyBasis().get("reason"), basis.get("reason"))) {
                continue;   // 사유가 그대로면 근거를 바꾸지 않는다
            }
            item.applyPolicy(result.reorderPoint(), result.targetQty(), basis);
            if (result.calculated()) {
                calculated++;
            }
        }
        log.info("재고 운영 기준 산정 storeId={} 품목 {}개 중 {}개 산정 (기준일 {})", storeId, items.size(), calculated, from);
        return new RefreshResult(calculated, items.size() - calculated);
    }

    /** 기준이 있는 품목: 근거가 있고 사유가 없다 (데모 데이터처럼 예전 모양 근거도 기준이 있는 것으로 본다) */
    private static boolean hasPolicy(InventoryItem item) {
        return item.getPolicyBasis() != null && !item.getPolicyBasis().isEmpty() && item.getPolicyBasis().get("reason") == null;
    }

    /** 읽은 예측의 모델 버전 · 데이터 기준 시각 (가장 늦은 값). 예측이 없으면 빈 맵 */
    private static Map<String, Object> forecastSource(List<AgentForecastService.DailyForecast> rows) {
        Map<String, Object> source = new LinkedHashMap<>();
        rows.stream().map(AgentForecastService.DailyForecast::modelVersion).filter(Objects::nonNull).findFirst()
                .ifPresent(version -> source.put("forecastModelVersion", version));
        rows.stream().map(AgentForecastService.DailyForecast::dataAsOf).filter(Objects::nonNull).max(Comparator.naturalOrder())
                .ifPresent(asOf -> source.put("forecastDataAsOf", asOf.toString()));
        return source;
    }
}
