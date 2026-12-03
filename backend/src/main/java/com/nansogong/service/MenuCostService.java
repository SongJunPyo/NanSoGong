package com.nansogong.service;

import com.nansogong.dto.InventoryItemResponse;
import com.nansogong.dto.MenuCostResponse;
import com.nansogong.dto.MenuCostResponse.Line;
import com.nansogong.dto.MenuCostResponse.Status;
import com.nansogong.model.ItemCost;
import com.nansogong.model.ItemCostSource;
import com.nansogong.model.Menu;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MenuRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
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
        if (unitCost.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "단가는 0 이상이어야 합니다");
        }
        BigDecimal normalized = unitCost.stripTrailingZeros();
        if (normalized.scale() > UNIT_COST_SCALE || normalized.precision() - normalized.scale() > UNIT_COST_INTEGER_DIGITS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "단가는 소수 넷째 자리 · 정수 15자리까지입니다");
        }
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
        Map<Long, Map<Long, BigDecimal>> usageByMenu = recipeService.baseUsageOf(menus.stream().map(Menu::getId).toList(), asOf);
        Set<Long> itemIds = new HashSet<>();
        usageByMenu.values().forEach(usage -> itemIds.addAll(usage.keySet()));
        Map<Long, InventoryItemResponse> items = inventoryItemService.getItemsByIds(storeId, itemIds);   // 품목은 한 번에 조회
        Map<Long, BigDecimal> unitCosts = unitCostsAt(storeId, itemIds, asOf);                           // 단가도 한 번에
        Map<Long, MenuCostResponse> result = new LinkedHashMap<>();
        for (Menu menu : menus) {
            result.put(menu.getId(), costOf(menu, usageByMenu.getOrDefault(menu.getId(), Map.of()), items, unitCosts, asOf));
        }
        return result;
    }

    private static MenuCostResponse costOf(Menu menu, Map<Long, BigDecimal> menuUsage, Map<Long, InventoryItemResponse> items,
                                           Map<Long, BigDecimal> unitCosts, Instant asOf) {
        Long menuId = menu.getId();
        Map<Long, BigDecimal> usage = new TreeMap<>(menuUsage);   // 품목 번호 순
        if (usage.isEmpty()) {
            return new MenuCostResponse(menuId, menu.getName(), menu.getPrice(), null, null, null,
                    Status.NO_RECIPE, List.of(), List.of(), asOf);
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
            return new MenuCostResponse(menuId, menu.getName(), menu.getPrice(), null, null, null,
                    Status.MISSING_COST, lines, missing, asOf);
        }
        BigDecimal cost = total.setScale(2, RoundingMode.HALF_UP);   // 금액은 DECIMAL(19,2)
        // 판매가가 0 이하(POS 에서 들어온 0원 메뉴 등)면 원가율을 계산할 수 없다 → null (0 으로 나누기 방지)
        BigDecimal costRate = menu.getPrice().signum() > 0
                ? cost.multiply(BigDecimal.valueOf(100)).divide(menu.getPrice(), 1, RoundingMode.HALF_UP)
                : null;
        BigDecimal grossProfit = menu.getPrice().subtract(cost);
        return new MenuCostResponse(menuId, menu.getName(), menu.getPrice(), cost, costRate, grossProfit,
                Status.COMPLETE, lines, List.of(), asOf);
    }
}
