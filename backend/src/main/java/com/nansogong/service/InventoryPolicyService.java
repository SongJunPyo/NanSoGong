package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.PurchaseLeadTime;
import com.nansogong.dto.MenuForecastTarget;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryReorderMode;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryTransactionRepository;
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
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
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
 *   기본 메뉴별 품목 사용량 (주문 유형별 레시피와 최근 판매 비율, #428)
 *   → 그 메뉴들의 날별 예측 (에이전트 계약 AgentForecastService.dailyForecasts, #126. 버전은 app.forecast.model-version)
 *   → 품목의 주 거래처 배송 기간 (발주 계약 PurchaseSupplierService.leadTimesOf: 거래처에 넣은 값 → 최근 입고 기록 중앙값.
 *      둘 다 없거나 주 거래처가 없으면 기본 {@value #DEFAULT_LEAD_TIME_DAYS}일, 근거 leadTimeSource = DEFAULT 로 "가정"임을 남긴다)
 *   → 발주 검토 기준(부족 기준, #327): 보호 기간(배송 + 품목 여유 일수) 예상 소모 + 과거 예측 오차 95% 분위수
 *      (InventoryReorderPointCalculator. 과거 표본 = 재고 장부 실제 소모 · AgentForecastService.forecastsByStartDay).
 *      표본이 모자란 새 품목은 판매 7일 이상이면 하루 최대 소모, 아니면 사장님 하루 예상 사용량(item.expected_daily_use)으로 정한다
 *   → 목표 확보 수량 · 날별 예상 소모 (InventoryPolicyCalculator, 부족 기준과 따로)
 *   → item.applyPolicy (직접 지정 품목은 최종 기준을 바꾸지 않고 근거만 바꾼다)
 * 사용 중 품목만 바꾼다 (사용 중지 품목은 재고 현황 · 알림에서 빠지므로 마지막 값을 그대로 둔다).
 * 데이터가 없으면 두 기준을 비우고 근거 reason 에 사유를 남긴다 (0 으로 두지 않는다: domain.md 재고 계산 17).
 * 같은 입력이면 같은 기준이 나온다 (근거의 calculatedAt 만 다르다).
 * 언제 계산하나 (domain.md 재고 계산 17):
 *   - 매일 04:30 · 서버 시작 때 매장 전체 (InventoryPolicyJob)
 *   - 품목 등록 · 사용 중지 품목 다시 사용 · 주문 방법(주 거래처) 저장 · 거래처 배송 기간 수정 · 메뉴 레시피 저장 · 부족 기준 설정 직후 그 매장 전체 ({@link #refreshAfterCommit})
 *   - 10분마다 아직 기준이 없고 다시 계산하면 바뀔 수 있는 품목만 그 품목만 잠가서 (InventoryStockAlertJob → {@link #refreshUncalculated}):
 *     저장 뒤 계산이 실패한 품목 · 레시피가 새로 생긴 품목 · 하루 예상 사용량이 생긴 품목을 잡는다
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryPolicyService {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 부족 기준 오차 표본 기간 (오늘부터 이만큼 앞의 시작일까지, #327) */
    static final int SAMPLE_DAYS = 90;
    /** 예상 소모가 반영한 사용량 범위: 기본 메뉴의 주문 유형별 레시피. 옵션 사용량은 제외한다. */
    static final String USAGE_SCOPE = "ORDER_TYPE_MIX";
    /** 주문 유형 비율을 보는 최근 영업일 수 (요일이 4번씩 들어간다) */
    static final int MIX_DAYS = 28;
    /** 배송 기간을 모를 때(거래처 값 · 입고 기록 · 주 거래처 없음) 쓰는 기본값 (#327 후속, 팀 합의) */
    static final int DEFAULT_LEAD_TIME_DAYS = 1;
    static final String LEAD_TIME_DEFAULT = "DEFAULT";
    /** 목표 확보 수량 계산(InventoryPolicyCalculator)의 근거 중 남기는 키. 옛 발주 검토 기준 키(reorderPoint 등)는 남기지 않는다 */
    static final Set<String> TARGET_KEYS = Set.of("targetQty", "expectedUseTargetDays", "safetyStockTargetDays", "reviewDays",
            "dailyUse", "forecastFrom", "menusWithoutForecast", "safetyMethod", "requiredDays", "availableDays");

    private final InventoryItemRepository inventoryItemRepository;
    private final RecipeService recipeService;
    private final SalesSummaryService salesSummaryService;
    private final AgentForecastService agentForecastService;
    private final AgentForecastInputService agentForecastInputService;   // 예측 없는 메뉴의 최근 판매 (에이전트 계약 recentSales)
    private final MenuService menuService;                               // 메뉴 하루 예상 판매량 (메뉴 계약 expectedDailySalesOf)
    private final PurchaseSupplierService purchaseSupplierService;
    private final IntegrationService integrationService;              // 판매 수집 완료일 (연동 계약 salesCompleteThrough)
    private final InventoryTransactionRepository inventoryTransactionRepository;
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
        return refresh(storeId, at, null, null);
    }

    /**
     * 아직 기준이 없는 품목만 다시 계산한다 (산정 전이거나 근거에 사유가 있는 품목). 기준이 있는 품목은 매일 회차까지 그대로 둔다.
     * 다시 계산해도 같은 사유면 근거를 바꾸지 않는다 (10분마다 돌아도 산정 시각만 바뀌는 쓰기가 생기지 않게).
     * 자동 산정이 꺼져 있으면 하지 않는다 (0 · 0).
     */
    public RefreshResult refreshUncalculated(Long storeId) {
        if (!autoRefresh) {
            return new RefreshResult(0, 0);
        }
        Instant at = Instant.now();
        // 1) 잠그지 않고 다시 계산할 품목만 고른다 (따로 끝내는 읽기 트랜잭션: 여기서 읽은 품목이 2)의 영속성 컨텍스트에 남지 않게)
        TransactionTemplate read = new TransactionTemplate(transactionManager);
        read.setReadOnly(true);
        read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        Candidates candidates = read.execute(status -> {
            List<InventoryItem> active = inventoryItemRepository.findByStoreIdAndActiveAndNameContainingIgnoreCaseOrderByNameAscIdAsc(storeId, true, "");
            MixedUsage mixed = mixedUsage(storeId, at);   // 2)에서 다시 구하지 않고 넘긴다 (28일 판매 집계를 한 번만)
            List<Long> ids = active.stream().filter(item -> mayChange(item, mixed.byItem().keySet())).map(InventoryItem::getId).toList();
            return new Candidates(ids, (int) active.stream().filter(InventoryPolicyService::hasPolicy).count(), active.size(), mixed);
        });
        if (candidates.ids().isEmpty()) {
            return new RefreshResult(candidates.withPolicy(), candidates.active() - candidates.withPolicy());
        }
        // 2) 그 품목만 잠그고 DB 의 지금 값으로 계산한다 (잠금 사이에 사장님이 바꾼 설정 · 기준을 옛 값으로 덮지 않는다)
        TransactionTemplate write = new TransactionTemplate(transactionManager);
        write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        RefreshResult done = write.execute(status -> refresh(storeId, at, candidates.ids(), candidates.mixed()));
        int others = candidates.withPolicy();
        return new RefreshResult(done.calculated() + others, candidates.active() - done.calculated() - others);
    }

    /** 10분 회차가 고른 품목. withPolicy = 이미 기준이 있는 사용 중 품목 수, active = 사용 중 품목 수, mixed = 고를 때 구한 사용량 */
    private record Candidates(List<Long> ids, int withPolicy, int active, MixedUsage mixed) {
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
                tx.executeWithoutResult(status -> refresh(storeId, Instant.now(), null, null));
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

    /**
     * onlyIds = null 이면 매장의 사용 중 품목 전체, 아니면 그 품목만 (10분 회차) 잠그고 계산한다.
     * 10분 회차는 잠근 뒤 다시 확인해서 그 사이 기준이 생기거나 바뀔 일이 없어진 품목은 건드리지 않는다.
     * precomputed = 같은 at 으로 이미 구한 사용량 (10분 회차), null 이면 여기서 구한다
     */
    private RefreshResult refresh(Long storeId, Instant at, List<Long> onlyIds, MixedUsage precomputed) {
        boolean onlyUncalculated = onlyIds != null;
        LocalDate from = LocalDate.ofInstant(at, KST);
        // 품목 → (메뉴 → 메뉴 1개당 평균 사용량)
        MixedUsage mixed = precomputed != null ? precomputed : mixedUsage(storeId, at);
        Map<Long, Map<Long, BigDecimal>> usageByItem = mixed.byItem();
        List<InventoryItem> items = onlyUncalculated
                ? inventoryItemRepository.findByStoreIdAndIdInForUpdate(storeId, onlyIds).stream()
                        .filter(item -> item.isActive() && mayChange(item, usageByItem.keySet())).toList()
                : inventoryItemRepository.findActiveByStoreIdForUpdate(storeId);
        if (items.isEmpty()) {
            return new RefreshResult(0, 0);
        }

        Set<Long> supplierIds = items.stream().map(InventoryItem::getDefaultSupplierId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, PurchaseLeadTime> leadTimes = purchaseSupplierService.leadTimesOf(storeId, supplierIds);

        // 가장 긴 배송 기간 + 정기 검토 · 여유 일수 상한까지, 그리고 소진 예상일을 볼 날 수만큼 예측을 한 번에 읽는다
        int maxLead = leadTimes.values().stream().map(PurchaseLeadTime::days).max(Comparator.naturalOrder()).orElse(0);
        maxLead = Math.max(maxLead, DEFAULT_LEAD_TIME_DAYS);
        int horizon = Math.max(maxLead + Math.max(InventoryPolicyCalculator.REVIEW_DAYS, InventoryReorderPointCalculator.MAX_BUFFER_DAYS),
                InventoryPolicyCalculator.DEPLETION_DAYS);
        Set<Long> menuIds = usageByItem.values().stream().flatMap(m -> m.keySet().stream()).collect(Collectors.toSet());
        List<AgentForecastService.DailyForecast> rows = agentForecastService.dailyForecasts(storeId, menuIds, from, from.plusDays(horizon - 1L));
        Map<Long, Map<LocalDate, DailyForecast>> forecastsByMenu = new HashMap<>();
        for (AgentForecastService.DailyForecast row : rows) {
            forecastsByMenu.computeIfAbsent(row.menuId(), k -> new HashMap<>())
                    .put(row.targetDate(), new DailyForecast(row.predictedQty(), row.upperQty()));
        }
        Map<String, Object> forecastSource = forecastSource(rows);
        History history = history(storeId, from, menuIds);
        Map<Long, Fill> fills = fills(storeId, menuIds, forecastsByMenu, from, history.lastComplete());
        Map<Long, Map<LocalDate, DailyForecast>> targetForecasts = filledForecasts(forecastsByMenu, fills, from, horizon);
        Map<Long, LocalDate> newMenus = new HashMap<>();   // 예측 없는 신메뉴 → 첫 판매일 (아직 안 팔렸으면 null)
        fills.forEach((menuId, fill) -> {
            if (fill.isNew()) {
                newMenus.put(menuId, fill.firstSaleDay());
            }
        });

        int calculated = 0;
        for (InventoryItem item : items) {
            Map<Long, BigDecimal> usage = usageByItem.getOrDefault(item.getId(), Map.of());
            PurchaseLeadTime known = item.getDefaultSupplierId() == null ? null : leadTimes.get(item.getDefaultSupplierId());
            int leadTime = known == null ? DEFAULT_LEAD_TIME_DAYS : known.days();
            BigDecimal autoReorderPoint = null;
            BigDecimal targetQty = null;
            Map<String, Object> basis = new LinkedHashMap<>();
            if (usage.isEmpty()) {
                basis.putAll(Result.notCalculated(Reason.NO_USAGE, at).basis());
            } else {
                int protectionDays = leadTime + item.getReorderBufferDays();
                ExpectedUse expected = protectionDays > InventoryReorderPointCalculator.MAX_FORECAST_DAYS
                        ? ExpectedUse.NONE : expectedUse(usage, forecastsByMenu, from, protectionDays, fills);
                List<Long> missingMenus = expected.missingMenus();
                InventoryReorderPointCalculator.Result reorder = InventoryReorderPointCalculator.calculate(
                        protectionDays, expected.total(), history.samples(item.getId(), usage, protectionDays, newMenus),
                        history.early(item.getId(), item.getExpectedDailyUse()), expected.newMenuUse());
                autoReorderPoint = reorder.autoReorderPoint();
                basis.putAll(reorder.basis());
                basis.put("leadTimeDays", leadTime);
                basis.put("leadTimeSource", known == null ? LEAD_TIME_DEFAULT : known.source().name());
                if (known != null && known.source() == PurchaseLeadTime.Source.RECEIPTS) {
                    basis.put("leadTimeOrderCount", known.orderCount());
                }
                basis.put("bufferDays", item.getReorderBufferDays());
                basis.put("usageScope", USAGE_SCOPE);
                basis.put("orderTypeMixFrom", from.minusDays(MIX_DAYS).toString());
                basis.put("orderTypeMixTo", from.minusDays(1).toString());
                basis.put("orderTypeMixSource", mixed.source().name());
                if (mixed.weight() != null) {
                    basis.put("orderTypeMixWeight", BigDecimal.valueOf(mixed.weight()).setScale(2, RoundingMode.HALF_UP));
                }
                if (InventoryReorderPointCalculator.Method.FORECAST_ERROR.name().equals(reorder.basis().get("method"))) {
                    basis.put("errorInSample", true);   // 과거 기준일 예측은 학습 기간과 겹친다 (#356)
                }
                if (protectionDays > InventoryReorderPointCalculator.MAX_FORECAST_DAYS) {
                    basis.put("horizonExceeded", true);
                }
                if (!missingMenus.isEmpty()) {
                    basis.put("missingMenus", missingMenus);
                }
                if (!expected.filledMenus().isEmpty()) {
                    basis.put("filledMenus", expected.filledMenus());
                }
                // 목표 확보 수량 · 날별 예상 소모는 부족 기준과 따로 계산한다: 목표를 못 구해도 부족 기준은 정한다.
                // 예측이 빈 날은 부족 기준과 같은 채울 값으로 메운다 (신메뉴가 하루 예상 판매량만으로 부족이 되면 목표도 있어야 한다)
                Result target = InventoryPolicyCalculator.calculate(usage, targetForecasts, from, leadTime, item.getOrderCycleDays(), at);
                // 근거에는 목표 기간(L + R일) 안에서 실제로 채운 날이 있는 메뉴만 남긴다 (14일째만 빈 메뉴는 목표를 실제 예측으로 구했다)
                int targetDays = leadTime + item.getOrderCycleDays();
                List<Long> targetFilled = usage.entrySet().stream()
                        .filter(e -> e.getValue() != null && e.getValue().signum() > 0 && fills.containsKey(e.getKey())
                                && hasGap(forecastsByMenu.getOrDefault(e.getKey(), Map.of()), from, targetDays))
                        .map(Map.Entry::getKey).sorted().toList();
                if (!targetFilled.isEmpty()) {
                    basis.put("targetFilledMenus", targetFilled);
                }
                // 목표는 최종 검토 기준(직접 지정이면 그 수량)보다 주문 주기만큼 크게 둔다: 부족인데 필요량 0 · 채운 직후 다시 부족을 막는다
                BigDecimal finalPoint = item.getReorderMode() == InventoryReorderMode.MANUAL ? item.getManualReorderPoint() : autoReorderPoint;
                targetQty = InventoryPolicyCalculator.raiseTarget(target.targetQty(), finalPoint,
                        target.basis().get("expectedUseTargetDays") instanceof BigDecimal use ? use : null, leadTime, item.getOrderCycleDays());
                if (targetQty != null && target.targetQty() != null && targetQty.compareTo(target.targetQty()) != 0) {
                    basis.put("targetRaisedFrom", target.targetQty());   // 하한으로 올리기 전 목표
                }
                target.basis().forEach((key, value) -> {
                    if (key.equals("reason")) {
                        basis.put("targetReason", value);
                    } else if (TARGET_KEYS.contains(key)) {
                        basis.put(key, value);
                    }
                });
                basis.putAll(forecastSource);   // 어떤 예측(버전 · 기준 시각)으로 계산했는지
                basis.put("calculatedAt", at.toString());
            }
            if (onlyUncalculated && autoReorderPoint == null && item.getPolicyBasis() != null
                    && Objects.equals(item.getPolicyBasis().get("reason"), basis.get("reason"))) {
                continue;   // 사유가 그대로면 근거를 바꾸지 않는다
            }
            item.applyPolicy(autoReorderPoint, targetQty, basis);
            if (autoReorderPoint != null) {
                calculated++;
            }
        }
        log.info("재고 운영 기준 산정 storeId={} 품목 {}개 중 {}개 산정 (기준일 {})", storeId, items.size(), calculated, from);
        return new RefreshResult(calculated, items.size() - calculated);
    }

    /**
     * 예측 없는 메뉴 몫을 채우는 재료 (#327 후속). 메뉴 하나 = 하루 판매 추정 · 출처 · 첫 판매일 · 신메뉴인가.
     * SALES = 최근 14일(마지막 완료일까지) 하루 최대 판매량, OWNER = 메뉴의 하루 예상 판매량 (사장님 입력)
     */
    record Fill(int dailyQty, String source, LocalDate firstSaleDay, boolean isNew) {
        Map<String, Object> basis(Long menuId) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("menuId", menuId);
            map.put("dailyQty", dailyQty);
            map.put("source", source);
            if (firstSaleDay != null) {
                map.put("firstSaleDay", firstSaleDay.toString());
            }
            return map;
        }
    }

    /** 보호 기간 예상 소모. total = null 이면 채우지 못한 메뉴(missingMenus)가 있어 구하지 못했다. newMenuUse = 채운 신메뉴 몫 */
    record ExpectedUse(BigDecimal total, List<Long> missingMenus, List<Map<String, Object>> filledMenus, BigDecimal newMenuUse) {
        static final ExpectedUse NONE = new ExpectedUse(null, List.of(), List.of(), BigDecimal.ZERO);
    }

    /** 앞 14일 중 지금 예측이 하루라도 빈 메뉴의 채울 값. 그런 메뉴가 없으면 다른 도메인을 부르지 않는다 */
    private Map<Long, Fill> fills(Long storeId, Set<Long> menuIds, Map<Long, Map<LocalDate, DailyForecast>> forecastsByMenu,
                                  LocalDate from, LocalDate lastComplete) {
        Set<Long> candidates = new HashSet<>();
        for (Long menuId : menuIds) {
            Map<LocalDate, DailyForecast> forecasts = forecastsByMenu.getOrDefault(menuId, Map.of());
            for (int i = 0; i < InventoryReorderPointCalculator.MAX_FORECAST_DAYS; i++) {
                DailyForecast f = forecasts.get(from.plusDays(i));
                if (f == null || f.predictedQty() == null || f.predictedQty().signum() < 0) {
                    candidates.add(menuId);
                    break;
                }
            }
        }
        if (candidates.isEmpty()) {
            return Map.of();
        }
        Map<Long, AgentForecastInputService.MenuRecentSales> recent = agentForecastInputService.recentSales(storeId, candidates,
                lastComplete.minusDays(InventoryReorderPointCalculator.MAX_FORECAST_DAYS - 1L), lastComplete);
        Map<Long, Integer> owner = menuService.expectedDailySalesOf(storeId, candidates);
        Map<Long, Fill> fills = new HashMap<>();
        for (Long menuId : candidates) {
            AgentForecastInputService.MenuRecentSales r = recent.get(menuId);
            if (r != null && r.maxDailyQty() > 0) {
                fills.put(menuId, new Fill(r.maxDailyQty(), "SALES", r.firstSaleDay(), !r.soldBefore()));
            } else if (owner.containsKey(menuId)) {
                fills.put(menuId, new Fill(owner.get(menuId), "OWNER", null, r == null));
            }
        }
        return fills;
    }

    /**
     * 목표 확보 수량용 예측: 채울 값이 있는 메뉴는 오늘부터 days 일 중 쓸 수 있는 예측이 없는 날을
     * 채울 값 × {@link InventoryReorderPointCalculator#OWNER_SAFETY_FACTOR} (상한 = 같은 값, 여유 재고 몫은 배수에 들어 있다)로 메운다.
     * 부족 기준({@link #expectedUse})과 같은 하루 몫이다. 있는 예측은 그대로 쓴다
     */
    static Map<Long, Map<LocalDate, DailyForecast>> filledForecasts(Map<Long, Map<LocalDate, DailyForecast>> forecastsByMenu,
                                                                    Map<Long, Fill> fills, LocalDate from, int days) {
        if (fills.isEmpty()) {
            return forecastsByMenu;
        }
        Map<Long, Map<LocalDate, DailyForecast>> result = new HashMap<>(forecastsByMenu);
        fills.forEach((menuId, fill) -> {
            BigDecimal qty = BigDecimal.valueOf(fill.dailyQty()).multiply(InventoryReorderPointCalculator.OWNER_SAFETY_FACTOR);
            DailyForecast filled = new DailyForecast(qty, qty);
            Map<LocalDate, DailyForecast> byDay = new HashMap<>(forecastsByMenu.getOrDefault(menuId, Map.of()));
            for (int i = 0; i < days; i++) {
                if (!usable(byDay.get(from.plusDays(i)))) {
                    byDay.put(from.plusDays(i), filled);
                }
            }
            result.put(menuId, byDay);
        });
        return result;
    }

    /** 오늘부터 days 일 중 쓸 수 있는 예측이 없는 날이 있는가 (= {@link #filledForecasts} 가 그 기간에 채운 날이 있다) */
    private static boolean hasGap(Map<LocalDate, DailyForecast> forecasts, LocalDate from, int days) {
        for (int i = 0; i < days; i++) {
            if (!usable(forecasts.get(from.plusDays(i)))) {
                return true;
            }
        }
        return false;
    }

    /** 목표 계산이 쓸 수 있는 하루 예측: 예측 · 상한이 모두 있고 0 이상 (InventoryPolicyCalculator 와 같은 조건) */
    private static boolean usable(DailyForecast f) {
        return f != null && f.predictedQty() != null && f.predictedQty().signum() >= 0
                && f.upperQty() != null && f.upperQty().signum() >= 0;
    }

    /**
     * 오늘부터 days 일 예상 소모 = Σ 메뉴 (그 기간 예측이 다 있으면 Σ 날 예측 × 1개 사용량,
     * 하루라도 비면 채울 값 × 1개 사용량 × days × {@link InventoryReorderPointCalculator#OWNER_SAFETY_FACTOR}).
     * 채울 값도 없는 메뉴가 하나라도 있으면 total = null 이고 그 메뉴들을 missingMenus 에 넣는다 (메뉴를 빼고 계산하지 않는다, #327)
     */
    private static ExpectedUse expectedUse(Map<Long, BigDecimal> usage, Map<Long, Map<LocalDate, DailyForecast>> forecastsByMenu,
                                           LocalDate from, int days, Map<Long, Fill> fills) {
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal newMenuUse = BigDecimal.ZERO;
        List<Long> missing = new ArrayList<>();
        List<Map<String, Object>> filled = new ArrayList<>();
        for (Map.Entry<Long, BigDecimal> menu : usage.entrySet()) {
            if (menu.getValue() == null || menu.getValue().signum() <= 0) {
                continue;
            }
            Map<LocalDate, DailyForecast> forecasts = forecastsByMenu.getOrDefault(menu.getKey(), Map.of());
            BigDecimal part = BigDecimal.ZERO;
            boolean complete = true;
            for (int i = 0; i < days; i++) {
                DailyForecast f = forecasts.get(from.plusDays(i));
                if (f == null || f.predictedQty() == null || f.predictedQty().signum() < 0) {
                    complete = false;
                    break;
                }
                part = part.add(f.predictedQty().multiply(menu.getValue()));
            }
            if (complete) {
                total = total.add(part);
                continue;
            }
            Fill fill = fills.get(menu.getKey());
            if (fill == null) {
                missing.add(menu.getKey());
                continue;
            }
            BigDecimal add = menu.getValue().multiply(BigDecimal.valueOf(fill.dailyQty())).multiply(BigDecimal.valueOf(days))
                    .multiply(InventoryReorderPointCalculator.OWNER_SAFETY_FACTOR);
            total = total.add(add);
            if (fill.isNew()) {
                newMenuUse = newMenuUse.add(add);
            }
            filled.add(fill.basis(menu.getKey()));
        }
        missing.sort(null);
        return new ExpectedUse(missing.isEmpty() ? total : null, missing, filled, newMenuUse);
    }

    /**
     * 오차 표본 재료 (#327): 품목별 날별 실제 소모(재고 장부) · 품목별 첫 판매일 · 시작일별 "그날 전에 만든" 예측.
     * 표본 기간 = 오늘 − {@link #SAMPLE_DAYS} ~ 마지막 완료일 (어제와 판매 수집 완료일 중 이른 날)
     */
    private History history(Long storeId, LocalDate today, Set<Long> menuIds) {
        LocalDate firstStart = today.minusDays(SAMPLE_DAYS);
        LocalDate yesterday = today.minusDays(1);
        LocalDate lastComplete = integrationService.salesCompleteThrough(storeId)
                .filter(day -> day.isBefore(yesterday)).orElse(yesterday);
        Map<Long, Map<LocalDate, BigDecimal>> dailyUse = new HashMap<>();
        for (Object[] row : inventoryTransactionRepository.sumDailyUseByStore(storeId,
                firstStart.atStartOfDay(KST).toInstant(), lastComplete.plusDays(1).atStartOfDay(KST).toInstant())) {
            dailyUse.computeIfAbsent(((Number) row[0]).longValue(), k -> new HashMap<>())
                    .put(row[1] instanceof java.sql.Date date ? date.toLocalDate() : (LocalDate) row[1], (BigDecimal) row[2]);
        }
        Map<Long, LocalDate> firstSale = new HashMap<>();
        // 첫 판매일이 창 시작 전이면 표본은 창 시작부터다
        inventoryTransactionRepository.findFirstSaleByStoreId(storeId)
                .forEach(f -> firstSale.put(f.getItemId(), LocalDate.ofInstant(f.getFirstAt(), KST)));
        Map<LocalDate, Map<Long, Map<LocalDate, BigDecimal>>> runs = new HashMap<>();
        agentForecastService.forecastsByStartDay(storeId, menuIds, firstStart, lastComplete).forEach((start, forecasts) -> {
            Map<Long, Map<LocalDate, BigDecimal>> byMenu = new HashMap<>();
            forecasts.forEach(f -> {
                if (f.predictedQty() != null && f.predictedQty().signum() >= 0) {
                    byMenu.computeIfAbsent(f.menuId(), k -> new HashMap<>()).put(f.targetDate(), f.predictedQty());
                }
            });
            runs.put(start, byMenu);
        });
        return new History(firstStart, lastComplete, dailyUse, firstSale, runs);
    }

    /** 오차 표본 재료. runs = 시작일 → 메뉴 → 날짜 → 예측 */
    private record History(LocalDate firstStart, LocalDate lastComplete, Map<Long, Map<LocalDate, BigDecimal>> dailyUse,
                           Map<Long, LocalDate> firstSale, Map<LocalDate, Map<Long, Map<LocalDate, BigDecimal>>> runs) {

        /**
         * 품목의 같은 길이(days) 과거 기간 표본. 시작일 = max(표본 시작, 그 품목 첫 판매일) ~ 마지막 완료일 − days + 1.
         * 실제 = 그 기간 소모 합 (소모가 없는 날은 0). 예측 = 시작일 실행의 Σ 예측 × 사용량 (쓰는 메뉴 · 날 하나라도 비면 null)
         */
        List<InventoryReorderPointCalculator.Sample> samples(Long itemId, Map<Long, BigDecimal> usage, int days, Map<Long, LocalDate> newMenus) {
            LocalDate first = firstSale.get(itemId);
            if (first == null) {
                return List.of();
            }
            LocalDate start = first.isAfter(firstStart) ? first : firstStart;
            LocalDate lastStart = lastComplete.minusDays(days - 1L);
            Map<LocalDate, BigDecimal> use = dailyUse.getOrDefault(itemId, Map.of());
            List<InventoryReorderPointCalculator.Sample> samples = new ArrayList<>();
            for (LocalDate d = start; !d.isAfter(lastStart); d = d.plusDays(1)) {
                BigDecimal actual = BigDecimal.ZERO;
                for (int i = 0; i < days; i++) {
                    actual = actual.add(use.getOrDefault(d.plusDays(i), BigDecimal.ZERO));
                }
                samples.add(new InventoryReorderPointCalculator.Sample(d, actual, forecast(runs.get(d), usage, d, days, newMenus)));
            }
            return samples;
        }

        /**
         * 처음 시작하는 품목의 재료: 판매 기록 일수 = max(표본 시작, 첫 판매일) ~ 마지막 완료일 (판매 없는 날 포함),
         * 그 기간 하루 최대 소모. 판매가 없으면 (0, null)
         */
        InventoryReorderPointCalculator.Early early(Long itemId, BigDecimal expectedDailyUse) {
            LocalDate first = firstSale.get(itemId);
            if (first == null) {
                return new InventoryReorderPointCalculator.Early(0, null, expectedDailyUse);
            }
            LocalDate start = first.isAfter(firstStart) ? first : firstStart;
            long days = ChronoUnit.DAYS.between(start, lastComplete) + 1;
            if (days <= 0) {
                return new InventoryReorderPointCalculator.Early(0, null, expectedDailyUse);
            }
            BigDecimal max = BigDecimal.ZERO;
            for (Map.Entry<LocalDate, BigDecimal> day : dailyUse.getOrDefault(itemId, Map.of()).entrySet()) {
                if (!day.getKey().isBefore(start) && !day.getKey().isAfter(lastComplete) && day.getValue().compareTo(max) > 0) {
                    max = day.getValue();
                }
            }
            return new InventoryReorderPointCalculator.Early((int) days, max, expectedDailyUse);
        }

        /**
         * 시작일 실행의 Σ 예측 × 사용량. 예측이 하루라도 빈 메뉴가 있으면 null (예측 표본이 아니다).
         * 다만 예측 없는 신메뉴는 첫 판매일 전에 끝나는 기간이면 0 으로 센다 (출시 전이라 실제도 0 이다). 출시 뒤 기간은 null
         */
        private static BigDecimal forecast(Map<Long, Map<LocalDate, BigDecimal>> run, Map<Long, BigDecimal> usage, LocalDate start, int days,
                                           Map<Long, LocalDate> newMenus) {
            if (run == null) {
                return null;
            }
            BigDecimal total = BigDecimal.ZERO;
            for (Map.Entry<Long, BigDecimal> menu : usage.entrySet()) {
                if (menu.getValue() == null || menu.getValue().signum() <= 0) {
                    continue;
                }
                Map<LocalDate, BigDecimal> byDate = run.getOrDefault(menu.getKey(), Map.of());
                BigDecimal part = BigDecimal.ZERO;
                boolean complete = true;
                for (int i = 0; i < days; i++) {
                    BigDecimal qty = byDate.get(start.plusDays(i));
                    if (qty == null) {
                        complete = false;
                        break;
                    }
                    part = part.add(qty.multiply(menu.getValue()));
                }
                if (complete) {
                    total = total.add(part);
                    continue;
                }
                LocalDate firstSale = newMenus.get(menu.getKey());
                boolean beforeLaunch = newMenus.containsKey(menu.getKey())
                        && (firstSale == null || start.plusDays(days - 1L).isBefore(firstSale));
                if (!beforeLaunch) {
                    return null;
                }
            }
            return total;
        }
    }

    /** 기준이 있는 품목: 근거가 있고 사유가 없다 (데모 데이터처럼 예전 모양 근거도 기준이 있는 것으로 본다) */
    private static boolean hasPolicy(InventoryItem item) {
        return item.getPolicyBasis() != null && !item.getPolicyBasis().isEmpty() && item.getPolicyBasis().get("reason") == null;
    }

    /**
     * 10분 회차에서 다시 계산하면 결과가 바뀔 수 있는 품목인가. usedItems = 기본 레시피가 쓰는 품목.
     * 산정 전 → 예. 기준 있음 → 아니오 (매일 회차까지 그대로).
     * NO_USAGE → 지금은 레시피가 쓰면 예. NOT_ENOUGH_HISTORY → 하루 예상 사용량이 있으면 예 (그 값으로 정해진다).
     * 판매 일수 · 표본은 하루에 한 번 늘어서 매일 회차가 맞춘다. 그 밖의 사유(옛 사유)는 예
     */
    private static boolean mayChange(InventoryItem item, Set<Long> usedItems) {
        Map<String, Object> basis = item.getPolicyBasis();
        if (basis == null || basis.isEmpty()) {
            return true;
        }
        Object reason = basis.get("reason");
        if (reason == null) {
            return false;
        }
        if (Reason.NO_USAGE.name().equals(reason)) {
            return usedItems.contains(item.getId());
        }
        if (InventoryReorderPointCalculator.REASON_NOT_ENOUGH_HISTORY.equals(reason)) {
            return item.getExpectedDailyUse() != null;
        }
        return true;
    }

    /**
     * 품목 → (메뉴 → 메뉴 1개당 평균 사용량)과 그 매장의 섞는 비중 k (#428).
     * weight 는 source 가 MENU 일 때만 있다.
     */
    record MixedUsage(Map<Long, Map<Long, BigDecimal>> byItem, Double weight, MixSource source) {}

    /** 근거 orderTypeMixSource: 메뉴 몫을 어떻게 정했나 */
    enum MixSource {
        /** 메뉴 비율과 매장 전체 비율을 k 로 섞음 */
        MENU,
        /** 메뉴 차이를 믿을 근거가 없어 모든 메뉴에 매장 전체 비율 */
        STORE,
        /** 기간 판매가 없어 매장 사용량(ALL + 매장 줄)만 */
        NO_SALES
    }

    /** 섞는 비중 k 의 하한: 판매 몇 개뿐인 메뉴가 자기 비율을 그대로 쓰지 않게, 메뉴 비율을 절반 믿으려면 이만큼은 팔려야 한다 */
    static final double MIN_MIX_WEIGHT = 5;

    /** 최근 28일 순판매 비율로 ALL · 매장 · 포장/배달 레시피를 섞는다. 이력이 없으면 매장 사용량을 쓴다. */
    private MixedUsage mixedUsage(Long storeId, Instant at) {
        List<Long> menuIds = menuService.forecastMenus(storeId).stream().map(MenuForecastTarget::menuId).toList();
        RecipeService.BaseUsageByOrderType typed = recipeService.baseUsageByOrderType(menuIds, at);
        Map<Long, Map<Long, BigDecimal>> all = recipeService.baseUsageOf(menuIds, at);
        LocalDate today = LocalDate.ofInstant(at, KST);
        SalesSummaryService.MenuOrderTypeMix mix = salesSummaryService.orderTypeMix(storeId,
                today.minusDays(MIX_DAYS), today.minusDays(1));
        return combineUsage(menuIds, typed, all, mix);
    }

    /**
     * 메뉴별 주문 유형 몫 = (메뉴 판매 몫 + k × 매장 전체 비율) ÷ (메뉴 판매 + k). 판매가 많을수록 메뉴 비율에 가까워진다.
     * 매장 판매가 없으면 매장(ALL + 매장 줄) 100% 로 본다. 미상 몫은 판매 차감처럼 ALL 줄만 쓴다.
     */
    static MixedUsage combineUsage(List<Long> menuIds, RecipeService.BaseUsageByOrderType typed,
            Map<Long, Map<Long, BigDecimal>> all, SalesSummaryService.MenuOrderTypeMix mix) {
        SalesSummaryService.OrderTypeCounts store = mix.store();
        Double weight = store.total() == 0 ? null : mixWeight(mix.menus().values());
        MixSource source = store.total() == 0 ? MixSource.NO_SALES : weight == null ? MixSource.STORE : MixSource.MENU;
        Map<Long, Map<Long, BigDecimal>> byItem = new HashMap<>();
        for (Long menuId : menuIds) {
            double[] shares = shares(mix.menus().getOrDefault(menuId, SalesSummaryService.OrderTypeCounts.EMPTY), store, weight);
            Map<Long, BigDecimal> dineIn = typed.dineIn().getOrDefault(menuId, Map.of());
            Map<Long, BigDecimal> takeout = typed.takeout().getOrDefault(menuId, Map.of());
            Map<Long, BigDecimal> unknown = all.getOrDefault(menuId, Map.of());
            Set<Long> itemIds = new HashSet<>();
            itemIds.addAll(dineIn.keySet());
            itemIds.addAll(takeout.keySet());
            itemIds.addAll(unknown.keySet());
            for (Long itemId : itemIds) {
                BigDecimal average = dineIn.getOrDefault(itemId, BigDecimal.ZERO).multiply(BigDecimal.valueOf(shares[0]))
                        .add(takeout.getOrDefault(itemId, BigDecimal.ZERO).multiply(BigDecimal.valueOf(shares[1])))
                        .add(unknown.getOrDefault(itemId, BigDecimal.ZERO).multiply(BigDecimal.valueOf(shares[2])))
                        .setScale(8, RoundingMode.HALF_UP);
                if (average.signum() > 0) {
                    byItem.computeIfAbsent(itemId, k -> new TreeMap<>()).put(menuId, average);
                }
            }
        }
        return new MixedUsage(byItem, weight, source);
    }

    /** 메뉴 한 개의 (매장, 포장 · 배달, 미상) 몫. weight 가 null 이면 매장 전체 비율, 매장 판매도 없으면 매장 100% */
    private static double[] shares(SalesSummaryService.OrderTypeCounts menu, SalesSummaryService.OrderTypeCounts store,
                                   Double weight) {
        if (store.total() == 0) {
            return new double[] {1, 0, 0};
        }
        double k = weight == null ? 0 : weight;
        SalesSummaryService.OrderTypeCounts own = weight == null ? SalesSummaryService.OrderTypeCounts.EMPTY : menu;
        double n = own.total() + k;
        if (n == 0) {   // 메뉴 비율을 안 쓸 때 (weight 가 있으면 k ≥ MIN_MIX_WEIGHT 라 0 이 아니다)
            own = store;
            n = store.total();
            k = 0;
        }
        double total = store.total();
        return new double[] {
                (own.dineIn() + k * store.dineIn() / total) / n,
                (own.takeout() + k * store.takeout() / total) / n,
                (own.unknown() + k * store.unknown() / total) / n};
    }

    /**
     * 매장의 섞는 비중 k: 메뉴들의 포장 · 배달 비율이 판매 수가 적어 우연히 생기는 차이보다 얼마나 더 흩어져 있는지로 정한다
     * (베타-이항 모형의 적률 추정). 메뉴 사이 실제 차이 τ² 가 크면 k 가 작아 메뉴 비율을 빨리 믿는다.
     * 추정값이 {@value #MIN_MIX_WEIGHT} 보다 작으면 하한을 쓴다 (판매 1건인 메뉴가 메뉴 몫 100% 가 되지 않게).
     * 판매된 메뉴가 2개 미만 · 모두 같은 유형 · 차이가 우연 수준(τ² ≤ 0)이면 null (매장 전체 비율만 쓴다).
     */
    static Double mixWeight(Collection<SalesSummaryService.OrderTypeCounts> menus) {
        Double estimated = estimateMixWeight(menus);
        return estimated == null ? null : Math.max(MIN_MIX_WEIGHT, estimated);
    }

    /** k 의 적률 추정값 (하한 적용 전, 음수일 수 있다). 추정할 수 없으면 null */
    static Double estimateMixWeight(Collection<SalesSummaryService.OrderTypeCounts> menus) {
        List<SalesSummaryService.OrderTypeCounts> sold = menus.stream().filter(c -> c.total() > 0).toList();
        if (sold.size() < 2) {
            return null;
        }
        double n = 0, takeout = 0, squares = 0;
        for (SalesSummaryService.OrderTypeCounts c : sold) {
            n += c.total();
            takeout += c.takeout();
            squares += (double) c.total() * c.total();
        }
        double p = takeout / n;
        double binomial = p * (1 - p);
        double denominator = n - squares / n;
        if (binomial == 0 || denominator <= 0) {
            return null;
        }
        double spread = 0;
        for (SalesSummaryService.OrderTypeCounts c : sold) {
            double diff = (double) c.takeout() / c.total() - p;
            spread += c.total() * diff * diff;
        }
        double between = (spread - binomial * (sold.size() - 1)) / denominator;
        if (between <= 0) {
            return null;
        }
        return binomial / between - 1;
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
