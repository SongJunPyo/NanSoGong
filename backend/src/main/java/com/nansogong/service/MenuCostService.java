package com.nansogong.service;

import com.nansogong.dto.InventoryItemResponse;
import com.nansogong.dto.MenuCostResponse;
import com.nansogong.dto.MenuCostResponse.Line;
import com.nansogong.dto.MenuCostResponse.Status;
import com.nansogong.dto.ReceiptCostLine;
import com.nansogong.model.ItemCost;
import com.nansogong.model.ItemCostSource;
import com.nansogong.model.Menu;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MenuRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 메뉴 원가 · 원가율 · 1개당 매출총이익 (UF-15 ④), 그리고 품목 단가 이력(item_cost) 계약 메서드 (#72, #54 합의 7).
 * 원가 = Σ(레시피 사용량 × 그 시점 단가). 레시피는 usageOf 와 같은 기준(at 시점, applies_to = ALL)으로 쓴다.
 * 단가가 없으면 0 으로 채우지 않는다 (docs/rules: 부족한 원가를 임의의 값으로 채우지 않음).
 */
@Service
@RequiredArgsConstructor
public class MenuCostService {

    private final StoreService storeService;
    private final RecipeService recipeService;
    private final InventoryItemService inventoryItemService;   // 품목(준표)은 service 로만 부른다
    private final MenuRepository menuRepository;
    private final ItemCostRepository itemCostRepository;

    /** 단가 칸 item_cost.unit_cost DECIMAL(19,4): 소수 4자리 · 정수 15자리까지 */
    private static final int UNIT_COST_SCALE = 4;
    private static final int UNIT_COST_INTEGER_DIGITS = 15;

    /**
     * 품목별로 at 시각에 적용되는 관리 단위 단가 (#72. 준표 재고 판매 차감 · 폐기 · 손실이 부른다).
     * 단가 기록이 없거나 다른 매장 품목은 맵에서 뺀다. 미래부터 적용되는 단가는 쓰지 않는다.
     * 서버 안에서 부르는 메서드라 checkOwner 를 하지 않는다 (부르는 쪽이 이미 확인한다).
     *
     * @return itemId → 관리 단위 1당 단가
     */
    @Transactional(readOnly = true)
    public Map<Long, BigDecimal> unitCostsAt(Long storeId, Collection<Long> itemIds, Instant at) {
        if (itemIds == null || itemIds.isEmpty()) {
            return Map.of();
        }
        return itemCostRepository.findLatestByStoreIdAndItemIds(storeId, new HashSet<>(itemIds), at).stream()
                .collect(Collectors.toMap(ItemCost::getItemId, ItemCost::getUnitCost));
    }

    /**
     * 직접 입력한 단가 한 줄 추가 (#72, 출처 MANUAL. 준표 품목 등록 · 수정 API가 같은 트랜잭션에서 부른다).
     * 값이 바뀌었을 때만 부르는 것과 item.unit_cost 사본 갱신은 부르는 쪽이 한다. checkOwner 를 하지 않는다.
     * 적용 시각은 DB 정밀도(마이크로초)로 맞춰 저장한다.
     *
     * @throws ResponseStatusException 400: 값이 비었거나 · 단가가 음수 · DECIMAL(19,4) 를 넘거나 · 이 매장 품목이 아닐 때
     *                                 409: 같은 품목에 같은 적용 시각 단가가 이미 있을 때
     */
    @Transactional
    public void recordManualCost(Long storeId, Long itemId, BigDecimal unitCost, Instant effectiveFrom) {
        if (itemId == null || unitCost == null || effectiveFrom == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "품목 · 단가 · 적용 시각은 비울 수 없습니다");
        }
        validateUnitCost(unitCost);
        inventoryItemService.validateSameStore(storeId, List.of(itemId));   // 없거나 다른 매장 품목이면 400
        Instant from = effectiveFrom.truncatedTo(ChronoUnit.MICROS);
        if (itemCostRepository.existsByItemIdAndEffectiveFrom(itemId, from)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "같은 적용 시각의 단가가 이미 있습니다");
        }
        try {
            // 바로 반영해서 UNIQUE (item_id, effective_from) 위반을 여기서 받는다 (커밋 때 터지면 부르는 쪽에서 500 이 된다).
            // 동시에 들어온 두 요청이 위 확인을 함께 통과해도 늦은 쪽은 409
            itemCostRepository.saveAndFlush(ItemCost.create(storeId, itemId, unitCost, from, ItemCostSource.MANUAL, null));
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "같은 적용 시각의 단가가 이미 있습니다");
        }
    }

    /**
     * 입고 단가(RECEIPT_PRICE)를 item_cost 에 남긴다 (#314. 발주 입고 확정이 같은 트랜잭션에서 확정 한 번에 한 번 부른다).
     * 적용 시작은 입고 확정 시각 at 이다 (도착 시각이 아니다: 지난 시점 원가 · 이미 쓴 판매 차감 단가가 바뀌지 않게).
     * - 같은 품목 줄이 여러 개면 qty 가중 평균 한 줄로 남기고 ref_id 는 가장 작은 입고 품목 번호다.
     * - 이미 기록한 입고 품목(ref_id)이 든 품목 묶음은 통째로 건너뛴다 (재시도. 묶음의 다른 줄이 새로 기록되지 않게).
     *   재시도는 같은 묶음을 그대로 넘긴다고 본다: ref_id 가 아닌 줄만 따로 다시 넘기면 가려낼 수 없다.
     * - 같은 품목에 같은 시각 단가(직접 입력 등)가 이미 있으면 1마이크로초씩 뒤로 밀어 입고 단가가 쓰이게 한다 (적용 시작이 늦은 것이 이긴다).
     * 품목 행을 먼저 잠그고(InventoryItemService.lockSameStore), 남긴 뒤 품목 현재 단가 사본(item.unit_cost)을
     * 이력의 최신값으로 같은 트랜잭션에서 맞춘다 (InventoryItemService.changeUnitCosts). 더 나중 직접 입력 단가가 있으면 그 값이다.
     * 사본이 옛 값이면 품목 수정에서 그 값을 다시 넣었을 때 이력이 남지 않기 때문이다. checkOwner 를 하지 않는다.
     *
     * @throws ResponseStatusException 400: 값이 비었거나 · 단가 음수 · DECIMAL(19,4) 초과 · qty ≤ 0 · 이 매장 품목이 아닐 때
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordReceiptCosts(Long storeId, List<ReceiptCostLine> lines, Instant at) {
        if (lines == null || lines.isEmpty()) {
            return;
        }
        if (at == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "적용 시각은 비울 수 없습니다");
        }
        for (ReceiptCostLine line : lines) {
            if (line.itemId() == null || line.receiptItemId() == null || line.unitCost() == null || line.qty() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "품목 · 입고 품목 · 단가 · 수량은 비울 수 없습니다");
            }
            if (line.qty().signum() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "수량은 0 보다 커야 합니다");
            }
            validateUnitCost(line.unitCost());
        }
        // 품목 행을 먼저 잠근다: 사본을 맞출 때까지 다른 단가 저장이 끼어들지 못하고, 같은 입고의 동시 재기록도 줄을 선다
        inventoryItemService.lockSameStore(storeId, lines.stream().map(ReceiptCostLine::itemId).distinct().toList());

        // 같은 품목 줄은 한 묶음으로 남기고 ref_id 는 그중 하나뿐이라, 묶음 중 하나라도 기록돼 있으면 묶음 전체를 건너뛴다
        Set<Long> recorded = new HashSet<>(itemCostRepository.findRefIds(ItemCostSource.RECEIPT_PRICE,
                lines.stream().map(ReceiptCostLine::receiptItemId).toList()));
        Map<Long, List<ReceiptCostLine>> byItem = lines.stream()
                .collect(Collectors.groupingBy(ReceiptCostLine::itemId, TreeMap::new, Collectors.toList()));
        byItem.values().removeIf(group -> group.stream().anyMatch(line -> recorded.contains(line.receiptItemId())));
        Instant from = at.truncatedTo(ChronoUnit.MICROS);
        List<ItemCost> rows = new ArrayList<>();
        byItem.forEach((itemId, group) -> {
            BigDecimal amount = BigDecimal.ZERO;
            BigDecimal qty = BigDecimal.ZERO;
            for (ReceiptCostLine line : group) {
                amount = amount.add(line.unitCost().multiply(line.qty()));
                qty = qty.add(line.qty());
            }
            BigDecimal unitCost = amount.divide(qty, UNIT_COST_SCALE, RoundingMode.HALF_UP);
            Long refId = group.stream().map(ReceiptCostLine::receiptItemId).min(Long::compare).orElseThrow();
            Instant effectiveFrom = from;
            while (itemCostRepository.existsByItemIdAndEffectiveFrom(itemId, effectiveFrom)) {
                effectiveFrom = effectiveFrom.plus(1, ChronoUnit.MICROS);
            }
            rows.add(ItemCost.create(storeId, itemId, unitCost, effectiveFrom, ItemCostSource.RECEIPT_PRICE, refId));
        });
        if (rows.isEmpty()) {
            return;
        }
        itemCostRepository.saveAllAndFlush(rows);
        // 사본은 방금 남긴 값이 아니라 이력의 최신값으로 맞춘다 (확정이 늦게 끝나는 사이 더 나중 직접 입력 단가가 저장됐을 수 있다)
        inventoryItemService.changeUnitCosts(storeId,
                itemCostRepository.findNewestByStoreIdAndItemIds(storeId, byItem.keySet()).stream()
                        .collect(Collectors.toMap(ItemCost::getItemId, ItemCost::getUnitCost)));
    }

    /** 단가 칸 DECIMAL(19,4) 에 들어가는 0 이상 값인지. 아니면 400 */
    private static void validateUnitCost(BigDecimal unitCost) {
        if (unitCost.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "단가는 0 이상이어야 합니다");
        }
        BigDecimal normalized = unitCost.stripTrailingZeros();
        if (normalized.scale() > UNIT_COST_SCALE || normalized.precision() - normalized.scale() > UNIT_COST_INTEGER_DIGITS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "단가는 소수 넷째 자리 · 정수 15자리까지입니다");
        }
    }

    @Transactional(readOnly = true)
    public MenuCostResponse getCost(Long memberId, Long storeId, Long menuId, Instant at) {
        storeService.checkOwner(memberId, storeId);
        return costAt(storeId, menuId, at);
    }

    /**
     * 메뉴 번호 여러 개의 원가를 한 번에 (#337, 쿠폰 제안 #225). 매장 권한은 한 번만 확인하고, 메뉴마다 getCost 를 부른 결과와 같다.
     * 없는 메뉴 · 다른 매장 메뉴는 404 대신 결과에서 빠진다.
     *
     * @return menuId(받은 순서, 중복은 한 번) → 원가
     */
    @Transactional(readOnly = true)
    public Map<Long, MenuCostResponse> getCosts(Long memberId, Long storeId, Collection<Long> menuIds, Instant at) {
        storeService.checkOwner(memberId, storeId);
        if (menuIds.isEmpty()) return Map.of();
        Map<Long, Menu> found = menuRepository.findByStoreIdAndIdIn(storeId, menuIds).stream()
                .collect(Collectors.toMap(Menu::getId, m -> m));
        List<Menu> menus = menuIds.stream().distinct().map(found::get).filter(m -> m != null).toList();
        return costsAt(storeId, menus, at);
    }

    /**
     * getCost 와 같은 계산을 매장 권한 확인 없이 한다 (서버 안에서만: 메뉴 개선 추천의 정기 작업 · AI 맥락, #193).
     * 매장 권한은 부르는 쪽이 확인했거나, 사용자 요청이 아닌 서버 작업일 때만 쓴다.
     */
    @Transactional(readOnly = true)
    public MenuCostResponse costAt(Long storeId, Long menuId, Instant at) {
        Menu menu = menuRepository.findByIdAndStoreId(menuId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "메뉴를 찾을 수 없습니다"));
        return costsAt(storeId, List.of(menu), at).get(menuId);
    }

    /**
     * 메뉴 여러 개의 원가를 한 번에 (#206, 메뉴 개선 후보 · 자동 생성). 메뉴마다 costAt 을 부른 결과와 같고,
     * 쿼리는 메뉴 수와 관계없이 레시피 · 품목 · 단가 한 번씩이다. 매장 권한 확인 없이 서버 안에서만 쓴다 (costAt 과 같다).
     * 메뉴는 이 매장 것이어야 한다 (부르는 쪽이 이 매장 메뉴 목록에서 넘긴다).
     *
     * @return menuId(받은 순서) → 원가
     */
    @Transactional(readOnly = true)
    public Map<Long, MenuCostResponse> costsAt(Long storeId, Collection<Menu> menus, Instant at) {
        Instant asOf = at == null ? Instant.now() : at;
        List<Long> menuIds = menus.stream().map(Menu::getId).toList();
        // 매장 기준(ALL + 매장 줄)과 포장 · 배달(ALL + 포장 · 배달 줄) 사용량 (#357)
        Map<RecipeAppliesTo, Map<Long, Map<Long, BigDecimal>>> byType = recipeService.baseUsageByOrderType(menuIds, asOf);   // 레시피 쿼리 한 번
        Map<Long, Map<Long, BigDecimal>> dineIn = byType.get(RecipeAppliesTo.DINE_IN);
        Map<Long, Map<Long, BigDecimal>> takeout = byType.get(RecipeAppliesTo.TAKEOUT_DELIVERY);
        Set<Long> itemIds = new HashSet<>();
        dineIn.values().forEach(usage -> itemIds.addAll(usage.keySet()));
        takeout.values().forEach(usage -> itemIds.addAll(usage.keySet()));
        Map<Long, InventoryItemResponse> items = inventoryItemService.getItemsByIds(storeId, itemIds);   // 품목은 한 번에 조회
        Map<Long, BigDecimal> unitCosts = unitCostsAt(storeId, itemIds, asOf);                           // 단가도 한 번에
        Map<Long, MenuCostResponse> result = new LinkedHashMap<>();
        for (Menu menu : menus) {
            result.put(menu.getId(), costOf(menu, dineIn.getOrDefault(menu.getId(), Map.of()),
                    takeout.getOrDefault(menu.getId(), Map.of()), items, unitCosts, asOf));
        }
        return result;
    }

    private static MenuCostResponse costOf(Menu menu, Map<Long, BigDecimal> dineInUsage, Map<Long, BigDecimal> takeoutUsage,
                                           Map<Long, InventoryItemResponse> items, Map<Long, BigDecimal> unitCosts, Instant asOf) {
        Calc dineIn = calc(menu, dineInUsage, items, unitCosts);
        Calc takeout = calc(menu, takeoutUsage, items, unitCosts);
        // 매장 · 포장 모두 레시피가 없을 때만 null. 옵션은 ALL 줄 없이 포장 전용 줄만 있을 수 있다 (매장 NO_RECIPE · 포장 COMPLETE)
        MenuCostResponse.Takeout takeoutCost = dineIn.status() == Status.NO_RECIPE && takeout.status() == Status.NO_RECIPE ? null
                : new MenuCostResponse.Takeout(takeout.cost(), takeout.costRate(), takeout.grossProfit(), takeout.status(),
                        takeout.lines(), takeout.missing());
        return new MenuCostResponse(menu.getId(), menu.getName(), menu.getPrice(), dineIn.cost(), dineIn.costRate(),
                dineIn.grossProfit(), dineIn.status(), dineIn.lines(), dineIn.missing(), asOf, takeoutCost);
    }

    /** 사용량 하나(매장 · 포장)의 원가 계산 결과 */
    private record Calc(BigDecimal cost, BigDecimal costRate, BigDecimal grossProfit, Status status, List<Line> lines, List<Long> missing) {}

    private static Calc calc(Menu menu, Map<Long, BigDecimal> menuUsage, Map<Long, InventoryItemResponse> items,
                             Map<Long, BigDecimal> unitCosts) {
        Map<Long, BigDecimal> usage = new TreeMap<>(menuUsage);   // 품목 번호 순
        if (usage.isEmpty()) {
            return new Calc(null, null, null, Status.NO_RECIPE, List.of(), List.of());
        }
        List<Line> lines = new ArrayList<>();
        List<Long> missing = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Map.Entry<Long, BigDecimal> e : usage.entrySet()) {
            Long itemId = e.getKey();
            BigDecimal qty = e.getValue();
            InventoryItemResponse item = items.get(itemId);
            String itemName = item == null ? null : item.name();
            var itemUnit = item == null ? null : item.unit();
            BigDecimal unitCost = unitCosts.get(itemId);   // asOf 이하 가장 최근 단가 (없으면 null)
            if (unitCost == null) {
                missing.add(itemId);
                lines.add(new Line(itemId, itemName, itemUnit, qty, null, null));
                continue;
            }
            BigDecimal lineCost = qty.multiply(unitCost);
            total = total.add(lineCost);
            lines.add(new Line(itemId, itemName, itemUnit, qty, unitCost, lineCost.setScale(2, RoundingMode.HALF_UP)));
        }

        if (!missing.isEmpty()) {
            return new Calc(null, null, null, Status.MISSING_COST, lines, missing);
        }
        BigDecimal cost = total.setScale(2, RoundingMode.HALF_UP);   // 금액은 DECIMAL(19,2)
        // 판매가가 0 이하(POS 에서 들어온 0원 메뉴 등)면 원가율을 계산할 수 없다 → null (0 으로 나누기 방지)
        BigDecimal costRate = menu.getPrice().signum() > 0
                ? cost.multiply(BigDecimal.valueOf(100)).divide(menu.getPrice(), 1, RoundingMode.HALF_UP)
                : null;
        BigDecimal grossProfit = menu.getPrice().subtract(cost);
        return new Calc(cost, costRate, grossProfit, Status.COMPLETE, lines, List.of());
    }
}
