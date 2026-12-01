package com.nansogong.service;

import com.nansogong.dto.InventoryItemResponse;
import com.nansogong.dto.MenuCostResponse;
import com.nansogong.dto.MenuImproveCandidatesResponse;
import com.nansogong.dto.MenuImproveContextResponse;
import com.nansogong.dto.MenuImproveTargetResponse;
import com.nansogong.dto.MenuImproveTargetResponse.Excluded;
import com.nansogong.dto.MenuImproveTargetResponse.Reason;
import com.nansogong.dto.MenuSettingResponse;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuCategory;
import com.nansogong.model.MenuCostGroup;
import com.nansogong.model.MenuGroup;
import com.nansogong.model.MenuPriceHistory;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuType;
import com.nansogong.repository.MenuCategoryRepository;
import com.nansogong.repository.MenuPriceHistoryRepository;
import com.nansogong.repository.MenuRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * AI 메뉴 개선 추천 (#185, 결정 #122) — 대상 판단 · Python 맥락.
 * 대상은 원가 · 이익이 나빠진 메뉴다 (판매량 부진은 쿠폰 추천이 다룬다):
 * <ul>
 *   <li>지금 원가율 &gt; 목표 원가율 (그룹별: 우유 없는 음료 · 우유 든 음료 · 디저트, {@link MenuCostGroup})</li>
 *   <li>1개당 이익이 28일 전보다 {@value #PROFIT_DROP_PERCENT}% 이상 줄었다 (그때 레시피 · 단가 · 판매가로 되짚는다)</li>
 * </ul>
 * 제안 저장 전 확인 · 업무 키는 {@link MenuImproveCheckService} (에이전트 제안 저장이 부르므로 원가 계산에 기대지 않게 따로 둔다).
 */
@Service
@RequiredArgsConstructor
public class MenuImproveTargetService {

    /** 비교 시점: 기준 시각의 이 일수 전 */
    static final int COMPARE_DAYS = 28;
    /** 1개당 이익이 이 % 이상 줄면 후보 */
    static final int PROFIT_DROP_PERCENT = 10;
    /** 이 품목 분류 재료가 기본 레시피에 있는 음료는 '우유 든 음료' (재고 품목 편집 화면의 고정 분류) */
    static final String DAIRY_ITEM_CATEGORY = "유제품";

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final StoreService storeService;
    private final MenuCostService menuCostService;
    private final MenuSettingService menuSettingService;
    private final InventoryItemService inventoryItemService;   // 품목(준표)은 service 로만
    private final MenuRepository menuRepository;
    private final MenuCategoryRepository categoryRepository;
    private final MenuPriceHistoryRepository priceHistoryRepository;

    // ---- 후보 (화면) ----

    @Transactional(readOnly = true)
    public MenuImproveCandidatesResponse candidates(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        return candidatesOf(storeId);
    }

    /** 후보 계산 (매장 권한 확인 없이, 서버 안에서만: 정기 자동 추천 #193). 정렬은 화면과 같다 */
    @Transactional(readOnly = true)
    public MenuImproveCandidatesResponse candidatesOf(Long storeId) {
        Instant now = Instant.now();
        List<Menu> menus = menuRepository.findByStoreIdAndMenuTypeOrderByIdAsc(storeId, MenuType.MENU).stream()
                .filter(MenuImproveTargetService::onSale)
                .toList();
        List<MenuImproveTargetResponse> candidates = new ArrayList<>();
        List<MenuImproveCandidatesResponse.Excluded> excluded = new ArrayList<>();
        for (Evaluation e : evaluate(storeId, menus, now)) {
            if (e.excluded() != null) {
                excluded.add(new MenuImproveCandidatesResponse.Excluded(e.menu().getId(), e.menu().getName(), e.excluded()));
            } else if (!e.target().reasons().isEmpty()) {
                candidates.add(e.target());
            }
        }
        // 목표 원가율을 많이 넘은 메뉴부터 (같으면 이익이 많이 줄어든 메뉴부터)
        candidates.sort(Comparator.comparing((MenuImproveTargetResponse t) -> t.costRate().subtract(t.targetCostRate())).reversed()
                .thenComparing(t -> t.profitChangeRate() == null ? BigDecimal.ZERO : t.profitChangeRate())
                .thenComparing(MenuImproveTargetResponse::menuId));
        return new MenuImproveCandidatesResponse(today(now), today(now).minusDays(COMPARE_DAYS), BigDecimal.valueOf(PROFIT_DROP_PERCENT),
                candidates, excluded);
    }

    /**
     * 작업 시작 전 확인: 이 매장의 판매 중인 기본 메뉴이고 지금 개선 후보여야 한다.
     * 없는 메뉴 404, 옵션 · 삭제 · 판매 중지 · 원가를 계산할 수 없음 · 후보 아님은 400.
     */
    @Transactional(readOnly = true)
    public void requireTarget(Long memberId, Long storeId, Long menuId) {
        storeService.checkOwner(memberId, storeId);
        Menu menu = baseMenu(storeId, menuId);
        if (!onSale(menu)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "삭제했거나 판매 중지한 메뉴는 개선 추천을 받을 수 없어요");
        }
        Evaluation e = evaluateOne(storeId, menu);
        if (e.excluded() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "원가를 계산할 수 없는 메뉴예요. 레시피와 재료 단가를 먼저 확인해 주세요");
        }
        if (e.target().reasons().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "원가율과 이익이 목표 안에 있어 개선 추천 대상이 아니에요");
        }
    }

    /**
     * 메뉴 1개 판단 (추천 상세가 지금 값으로 다시 계산할 때). 원가를 계산할 수 없으면 target = null, excluded 에 이유.
     * 매장 권한은 부르는 쪽이 확인한다
     */
    @Transactional(readOnly = true)
    public Evaluation evaluateOne(Long storeId, Menu menu) {
        return evaluate(storeId, List.of(menu), Instant.now()).get(0);
    }

    // ---- Python 맥락 (내부 API) ----

    /**
     * 개선 추천 맥락 (contracts/menu-improve/context.response.json). 매장 · 메뉴는 작업 행에서 정한다 (내부 API 라 사용자 권한 확인이 없다.
     * 정기 자동 추천 #193 은 요청자가 없다). 원가를 계산할 수 없게 됐으면 409 (추천할 근거가 없다 → Python 이 작업을 실패로 끝낸다).
     */
    @Transactional(readOnly = true)
    public MenuImproveContextResponse context(Long storeId, Long menuId) {
        Menu menu = baseMenu(storeId, menuId);
        Instant now = Instant.now();
        Evaluation e = evaluate(storeId, List.of(menu), now).get(0);
        if (e.excluded() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "원가를 계산할 수 없는 메뉴예요: " + e.excluded());
        }
        // 지금 레시피 재료 전체의 비교 시점 단가 (#188 리뷰: 28일 전 레시피에 없던 재료도 그때 단가가 있으면 준다)
        Map<Long, BigDecimal> previousUnitCosts = menuCostService.unitCostsAt(storeId,
                e.now().lines().stream().map(MenuCostResponse.Line::itemId).toList(), now.minus(Duration.ofDays(COMPARE_DAYS)));
        List<MenuImproveContextResponse.Line> lines = e.now().lines().stream()
                .map(l -> new MenuImproveContextResponse.Line(l.itemId(), l.itemName(), l.unit(), l.quantity(), l.unitCost(),
                        previousUnitCosts.get(l.itemId())))
                .toList();
        List<String> names = menuRepository.findByStoreIdAndMenuTypeOrderByIdAsc(storeId, MenuType.MENU).stream()
                .map(Menu::getName).distinct().toList();
        return new MenuImproveContextResponse(today(now), today(now).minusDays(COMPARE_DAYS), e.target(), lines, names);
    }

    // ---- 계산 ----

    /**
     * 판단 결과. 원가를 계산할 수 없으면 target · previous 가 null 이고 excluded 에 이유가 있다.
     * now · previous 는 지금 / 비교 시점 원가 계산 (재료 줄 포함)
     */
    public record Evaluation(Menu menu, MenuImproveTargetResponse target, Excluded excluded, MenuCostResponse now, MenuCostResponse previous) {}

    private List<Evaluation> evaluate(Long storeId, List<Menu> menus, Instant now) {
        if (menus.isEmpty()) {
            return List.of();
        }
        Instant comparedAt = now.minus(Duration.ofDays(COMPARE_DAYS));
        MenuSettingResponse setting = menuSettingService.settingOf(storeId);
        Map<String, MenuGroup> groupByCategory = categoryRepository.findByStoreIdOrderByIdAsc(storeId).stream()
                .collect(Collectors.toMap(c -> c.getName().toLowerCase(Locale.ROOT), MenuCategory::getGroup, (a, b) -> a));
        Set<Long> menuIds = menus.stream().map(Menu::getId).collect(Collectors.toSet());
        Map<Long, List<MenuPriceHistory>> historyByMenu = priceHistoryRepository.findByMenuIdInOrderByChangedAtDescIdDesc(menuIds).stream()
                .collect(Collectors.groupingBy(MenuPriceHistory::getMenuId));   // 최근 것부터 순서 유지

        // 원가는 지금 · 비교 시점 각각 메뉴 전체를 한 번에 계산한다 (#206: 메뉴 · 재료마다 따로 조회하지 않게)
        Map<Long, MenuCostResponse> nowCosts = menuCostService.costsAt(storeId, menus, now);
        Map<Long, MenuCostResponse> previousCosts = menuCostService.costsAt(storeId, menus, comparedAt);
        Set<Long> itemIds = new HashSet<>();
        nowCosts.values().forEach(c -> c.lines().forEach(l -> itemIds.add(l.itemId())));
        Map<Long, InventoryItemResponse> items = inventoryItemService.getItemsByIds(storeId, itemIds);

        List<Evaluation> result = new ArrayList<>();
        for (Menu menu : menus) {
            MenuCostResponse current = nowCosts.get(menu.getId());
            Excluded excluded = switch (current.status()) {
                case NO_RECIPE -> Excluded.NO_RECIPE;
                case MISSING_COST -> Excluded.MISSING_COST;
                case COMPLETE -> menu.getPrice().signum() > 0 ? null : Excluded.NO_PRICE;
            };
            if (excluded != null) {
                result.add(new Evaluation(menu, null, excluded, current, null));
                continue;
            }
            MenuCostGroup group = groupOf(menu, groupByCategory, current.lines(), items);
            BigDecimal targetRate = setting.rateOf(group);

            // 비교 시점: 그때 레시피 × 그때 단가, 판매가는 가격 변경 기록으로 되짚는다. 그 뒤에 만든 메뉴는 비교하지 않는다
            MenuCostResponse previous = previousCosts.get(menu.getId());
            boolean comparable = previous.status() == MenuCostResponse.Status.COMPLETE && !menu.getCreatedAt().isAfter(comparedAt);
            BigDecimal previousPrice = comparable ? priceAt(menu, historyByMenu.getOrDefault(menu.getId(), List.of()), comparedAt) : null;
            BigDecimal previousCost = comparable ? previous.cost() : null;
            BigDecimal previousProfit = comparable ? previousPrice.subtract(previousCost) : null;
            BigDecimal changeRate = previousProfit != null && previousProfit.signum() > 0
                    ? current.grossProfit().subtract(previousProfit).multiply(HUNDRED).divide(previousProfit, 1, RoundingMode.HALF_UP)
                    : null;

            // 판단은 반올림 전 값으로 한다 (#188 리뷰: 30.025% 가 30.0% 로, 9.95% 감소가 -10.0% 로 보이지 않게). 반올림은 표시용
            List<Reason> reasons = new ArrayList<>();
            if (overTarget(current.cost(), menu.getPrice(), targetRate)) {
                reasons.add(Reason.COST_RATE_OVER_TARGET);
            }
            if (previousProfit != null && profitDropped(previousProfit, current.grossProfit())) {
                reasons.add(Reason.PROFIT_DROPPED);
            }
            MenuImproveTargetResponse target = new MenuImproveTargetResponse(menu.getId(), menu.getName(), menu.getCategory(), group,
                    menu.getPrice(), current.cost(), current.costRate(), targetRate, setting.isDefaultFor(group), current.grossProfit(),
                    previousPrice, previousCost, previousProfit, changeRate, List.copyOf(reasons));
            result.add(new Evaluation(menu, target, null, current, previous));
        }
        return result;
    }

    /** 원가율(원가 ÷ 판매가 × 100)이 목표보다 높은지. 나누지 않고 원가 × 100 &gt; 목표 × 판매가 로 비교한다 (반올림 없음) */
    static boolean overTarget(BigDecimal cost, BigDecimal price, BigDecimal targetRate) {
        return cost.multiply(HUNDRED).compareTo(targetRate.multiply(price)) > 0;
    }

    /** 1개당 이익이 비교 시점보다 PROFIT_DROP_PERCENT % 이상 줄었는지 (비교 시점 이익이 0 이하면 판단하지 않는다, 반올림 없음) */
    static boolean profitDropped(BigDecimal previousProfit, BigDecimal profit) {
        if (previousProfit.signum() <= 0) {
            return false;
        }
        return profit.subtract(previousProfit).multiply(HUNDRED).compareTo(previousProfit.multiply(BigDecimal.valueOf(-PROFIT_DROP_PERCENT))) <= 0;
    }

    /** 카테고리 상위 분류 + 기본 레시피 재료로 정한 목표 원가율 그룹. 카테고리를 등록하지 않았으면 null */
    static MenuCostGroup groupOf(Menu menu, Map<String, MenuGroup> groupByCategory, Collection<MenuCostResponse.Line> lines,
                                 Map<Long, InventoryItemResponse> items) {
        MenuGroup group = menu.getCategory() == null ? null : groupByCategory.get(menu.getCategory().toLowerCase(Locale.ROOT));
        if (group == null) {
            return null;
        }
        if (group == MenuGroup.FOOD) {
            return MenuCostGroup.DESSERT;
        }
        boolean dairy = lines.stream()
                .map(l -> items.get(l.itemId()))
                .filter(Objects::nonNull)
                .anyMatch(i -> DAIRY_ITEM_CATEGORY.equals(i.category()));
        return dairy ? MenuCostGroup.MILK_DRINK : MenuCostGroup.DRINK;
    }

    /** at 시각의 판매가: at 뒤에 바뀐 기록 중 가장 이른 것의 바꾸기 전 가격, 없으면 지금 가격. histories 는 최근 것부터 */
    static BigDecimal priceAt(Menu menu, List<MenuPriceHistory> histories, Instant at) {
        BigDecimal price = menu.getPrice();
        for (MenuPriceHistory h : histories) {
            if (!h.getChangedAt().isAfter(at)) {
                break;
            }
            price = h.getBeforePrice();
        }
        return price;
    }

    private Menu baseMenu(Long storeId, Long menuId) {
        Menu menu = menuRepository.findByIdAndStoreId(menuId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "메뉴를 찾을 수 없어요"));
        if (menu.getMenuType() != MenuType.MENU) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "옵션 메뉴는 개선 추천을 받을 수 없어요");
        }
        return menu;
    }

    private static boolean onSale(Menu menu) {
        return !menu.isDeleted() && menu.getSaleStatus() != MenuSaleStatus.INACTIVE;
    }

    private static LocalDate today(Instant now) {
        return LocalDate.ofInstant(now, KST);
    }
}
