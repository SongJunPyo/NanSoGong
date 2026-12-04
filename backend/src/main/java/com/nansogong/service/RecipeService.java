package com.nansogong.service;

import com.nansogong.dto.InventoryItemResponse;
import com.nansogong.dto.OptionQty;
import com.nansogong.dto.RecipeResponse;
import com.nansogong.dto.RecipeSaveRequest;
import com.nansogong.dto.RecipeVersionDetailResponse;
import com.nansogong.dto.RecipeVersionSummaryResponse;
import com.nansogong.model.Menu;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.RecipeItem;
import com.nansogong.model.RecipeSource;
import com.nansogong.model.RecipeVersion;
import com.nansogong.model.SalesOrderType;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.RecipeItemRepository;
import com.nansogong.repository.RecipeVersionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * 레시피. 바꿀 때는 기존 행을 지우지 않고 닫는다(valid_to): 지난 판매의 재고 계산이 그때 레시피로 남는다.
 * 메뉴의 첫 레시피는 FIRST_RECIPE_FROM 부터 적용한다: POS 판매가 레시피 등록보다 먼저 들어와도 그 판매에 첫 레시피를 쓴다.
 * TODO: 공용 BusinessException 이 생기면 ResponseStatusException 을 업무 예외로 바꾼다.
 */
@Service
@RequiredArgsConstructor
public class RecipeService {

    private final StoreService storeService;
    private final InventoryItemService inventoryItemService;   // 품목(준표) 은 service 로만 부른다
    private final MenuRepository menuRepository;
    private final RecipeItemRepository recipeItemRepository;
    private final RecipeVersionRepository recipeVersionRepository;
    private final AgentSuggestionService agentSuggestionService;   // 제안(에이전트)은 service 로만 확인한다
    // 기본 레시피를 저장하면 재고 운영 기준을 다시 계산한다 (재고 쪽 계약 refreshAfterCommit, #327 후속).
    // 기준 산정이 이 서비스(baseUsageByMenu)를 불러서 쓰므로 ObjectProvider 로 꺼낸다 (발주 거래처 저장과 같은 방식)
    private final ObjectProvider<InventoryPolicyService> inventoryPolicyService;

    /**
     * 첫 레시피의 적용 시작. 레시피가 한 번도 없던 메뉴(또는 옵션)에 처음 저장한 레시피는 그 전 판매에도 쓴다
     * (신메뉴가 POS 에서 먼저 팔리고 레시피를 나중에 넣는 경우: 차감 · 원가가 판매 시각 기준이라 저장 시각부터면 계속 레시피 없음).
     * 레시피를 바꿀 때는 지금처럼 저장 시각부터 적용한다.
     */
    static final Instant FIRST_RECIPE_FROM = Instant.EPOCH;

    /** 메뉴(또는 옵션)의 지금 레시피 */
    @Transactional(readOnly = true)
    public RecipeResponse getRecipe(Long memberId, Long storeId, Long menuId) {
        storeService.checkOwner(memberId, storeId);
        findMenu(storeId, menuId);
        return toResponse(storeId, menuId, recipeItemRepository.findByMenuIdAndValidToIsNull(menuId));
    }

    /** 에이전트 도메인용 저장 버전 목록. 호출자는 매장 접근 권한을 확인한다. */
    @Transactional(readOnly = true)
    public List<RecipeVersionSummaryResponse> versionsOf(Long storeId, Long menuId, Instant from, Instant to) {
        Menu menu = findMenu(storeId, menuId);
        if (from == null || to == null || from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "레시피 버전 조회 기간이 올바르지 않습니다");
        }
        return recipeVersionRepository
                .findByStoreIdAndMenuIdAndSavedAtGreaterThanEqualAndSavedAtLessThanEqualOrderBySavedAtAscIdAsc(
                        storeId, menuId, from, to)
                .stream().map(version -> RecipeVersionSummaryResponse.from(version, menu.getMenuType())).toList();
    }

    /** 에이전트 도메인용 저장 버전 상세. 빈 옵션 저장이면 items=[] 이다. */
    @Transactional(readOnly = true)
    public RecipeVersionDetailResponse versionOf(Long storeId, Long versionId) {
        RecipeVersion version = recipeVersionRepository.findByIdAndStoreId(versionId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "레시피 버전을 찾을 수 없습니다"));
        return RecipeVersionDetailResponse.from(version,
                recipeItemRepository.findByStoreIdAndRecipeVersionIdOrderByIdAsc(storeId, versionId));
    }

    /**
     * 레시피 저장 (통째로 교체): 지금 레시피 행을 모두 닫고, 받은 내용으로 새 행을 만든다.
     * 검사: 내 매장 · 이 매장 메뉴 · 이 매장 품목(아니면 404) · 사용 중 품목 · 같은 품목 두 번 금지 · 기본 메뉴는 양수 / 옵션은 0 이 아닌 값
     * 판매 차감이 빈 결과 · 음수를 받지 않게 (#71, #54 합의 4 · 5):
     * - 기본 메뉴는 재료가 한 줄 이상이어야 한다. 재고를 쓰지 않는 메뉴는 POS 메뉴 연결에서 '제외'로 둔다
     * - 기본 메뉴에는 ALL 줄이 한 줄 이상 있어야 한다 (usageOf 가 ALL 줄만 읽는 동안)
     * - 기본 레시피 + 옵션 1개를 주문 유형별로 더해 음수가 되는 품목이 있으면 400 (옵션을 저장할 때도, 기본 레시피를 바꿀 때도)
     * AI 초안을 보고 저장하면(suggestionId) 새 행에 그 제안을 연결한다 (#83). 줄마다 출처는 그대로 OWNER (#78 결정).
     * 없거나 다른 매장 제안 · MENU 제안이 아님 · 다른 메뉴의 초안이면 400. 옵션 메뉴도 그 옵션의 초안이면 연결한다 (#220)
     */
    @Transactional
    public RecipeResponse saveRecipe(Long memberId, Long storeId, Long menuId, RecipeSaveRequest request) {
        return save(memberId, storeId, menuId, request, RecipeDraftService.draftWorkflowKey(menuId));
    }

    /**
     * 신메뉴 추천으로 만든 메뉴의 첫 레시피 저장 (#133, 추천 메뉴 바로 추가가 같은 트랜잭션에서 부른다).
     * 규칙은 saveRecipe 와 같고, 연결할 제안이 그 메뉴의 레시피 초안이 아니라 신메뉴 추천(new-menu:store:{storeId})인 것만 다르다.
     */
    @Transactional
    public RecipeResponse saveNewMenuRecipe(Long memberId, Long storeId, Long menuId, RecipeSaveRequest request) {
        return save(memberId, storeId, menuId, request, RecipeDraftService.newMenuWorkflowKey(storeId));
    }

    /** linkWorkflowKey: suggestionId 가 있을 때 그 제안이 가져야 하는 업무 키 */
    private RecipeResponse save(Long memberId, Long storeId, Long menuId, RecipeSaveRequest request, String linkWorkflowKey) {
        storeService.checkOwner(memberId, storeId);
        // 메뉴 행을 잠근다: 같은 메뉴를 동시에 저장해도 '닫기 → 새로 넣기'가 한 번에 하나씩만 돌아서 열린 레시피가 2벌이 되지 않는다
        Menu menu = menuRepository.findByIdAndStoreIdForUpdate(menuId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "메뉴를 찾을 수 없습니다"));
        Menu base = menu;
        if (menu.isOption()) {
            // 기본 메뉴 행도 잠근다: 기본 레시피 저장과 동시에 돌아서 각각은 통과했는데 합치면 음수가 되는 일을 막는다
            base = menuRepository.findByIdAndStoreIdForUpdate(menu.getParentMenuId(), storeId).orElse(menu);
        }
        if (base.isDeleted()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "삭제된 메뉴예요. 메뉴 기록에서 먼저 복구해 주세요");
        }

        Long suggestionId = request.suggestionId();
        if (suggestionId != null) {
            agentSuggestionService.checkLinkable(storeId, suggestionId, SuggestionType.MENU, linkWorkflowKey);
        }

        List<RecipeSaveRequest.Line> lines = request.items();
        if (!menu.isOption() && lines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "메뉴 레시피에는 재료가 한 줄 이상 있어야 합니다. 재고를 쓰지 않는 메뉴는 POS 메뉴 연결에서 '제외'로 두세요");
        }
        // 주문 유형을 모르는 판매(UNKNOWN)는 ALL 줄만 쓴다 (#357). 전용 줄만 있으면 그 판매가 레시피 없음(NEEDS_FIX)이 되고
        // 매장 기준 원가도 비게 되므로, 기본 메뉴에는 ALL 줄이 한 줄 이상 있어야 한다
        if (!menu.isOption() && lines.stream().noneMatch(line -> line.appliesTo() == null || line.appliesTo() == RecipeAppliesTo.ALL)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "메뉴 레시피에는 전체(ALL) 주문에 쓰는 재료가 한 줄 이상 있어야 합니다");
        }
        Set<Long> itemIds = new HashSet<>();
        for (RecipeSaveRequest.Line line : lines) {
            if (!itemIds.add(line.itemId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "같은 품목을 두 번 넣을 수 없습니다");
            }
            boolean invalid = menu.isOption() ? line.quantity().signum() == 0 : line.quantity().signum() <= 0;
            if (invalid) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        menu.isOption() ? "옵션 사용량은 0 일 수 없습니다" : "메뉴 사용량은 0 보다 커야 합니다");
            }
        }
        inventoryItemService.validateSameStore(storeId, itemIds);   // 없거나 다른 매장 품목이면 400 (쿼리 1번)
        Map<Long, InventoryItemResponse> items = inventoryItemService.getItemsByIds(storeId, itemIds);
        for (InventoryItemResponse item : items.values()) {
            if (!item.active()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "사용 중지된 품목은 레시피에 넣을 수 없습니다: " + item.name());
            }
        }
        checkNotOverDeducted(storeId, menu, lines.stream()
                .map(line -> new Portion(line.itemId(), line.quantity(), line.appliesTo() == null ? RecipeAppliesTo.ALL : line.appliesTo()))
                .toList());

        Instant now = Instant.now();   // 잠금을 얻은 뒤의 시각 → 뒤에 저장한 쪽이 항상 더 늦은 시각
        RecipeVersion version = recipeVersionRepository.save(RecipeVersion.create(storeId, menuId, now, suggestionId));
        // 첫 레시피(닫힌 행도 없음)면 그 전 판매에도 적용한다. 메뉴 행을 잠근 뒤라 동시에 저장해도 첫 레시피는 하나다
        Instant validFrom = recipeItemRepository.existsByMenuId(menuId) ? now : FIRST_RECIPE_FROM;
        recipeItemRepository.findByMenuIdAndValidToIsNull(menuId).forEach(old -> old.close(now));   // 지금 레시피 닫기
        List<RecipeItem> created = lines.stream()
                .map(line -> RecipeItem.create(storeId, menuId, line.itemId(), line.quantity(),
                        line.appliesTo() == null ? RecipeAppliesTo.ALL : line.appliesTo(), RecipeSource.OWNER,
                        validFrom, suggestionId, version.getId()))
                .toList();
        recipeItemRepository.saveAll(created);
        if (!menu.isOption()) {
            inventoryPolicyService.getObject().refreshAfterCommit(storeId);   // 커밋 뒤 따로 계산. 실패해도 저장은 그대로다
        }
        return toResponse(menuId, created, items);
    }


    /**
     * 메뉴 1개(+ 옵션들)를 at 시각에 만들 때 품목별 사용량 (AGENTS.md 3-5 계약, 준표 deductForSale 에서 부른다).
     * 사용량 = 기본 레시피 + Σ(옵션 레시피 × 옵션 qty). 판매 수량을 곱하는 건 부르는 쪽(준표)이 한다.
     *
     * - at: 판매 시각. 레시피가 바뀌었어도 그 판매 당시 레시피로 계산한다 (valid_from ~ valid_to)
     * - applies_to = ALL 행만 계산한다. 주문 유형 전용 줄까지 쓰려면 orderType 을 받는 usageOf (#357)
     * - 결과가 비어 있으면 기본 레시피가 없다는 뜻 → 부르는 쪽에서 NEEDS_FIX
     * - 사용량이 정확히 0 이 된 품목은 뺀다 (예: 디카페인 변경으로 원두 -18 + 18)
     *
     * @return itemId → 관리 단위 사용량 (g · ml · 개)
     */
    @Transactional(readOnly = true)
    public Map<Long, BigDecimal> usageOf(Long menuId, List<OptionQty> options, Instant at) {
        return usageOf(menuId, options, (SalesOrderType) null, at);
    }

    /**
     * usageOf 와 같고, 판매 주문 유형의 전용 줄도 더한다 (#313 결정 A, #357). 기본 · 옵션 레시피 모두 같은 규칙이다.
     * - DINE_IN → ALL + 매장(DINE_IN) 줄, TAKEOUT · DELIVERY → ALL + 포장 · 배달(TAKEOUT_DELIVERY) 줄
     * - UNKNOWN · null → ALL 줄만 (주문 유형을 모르면 전용 줄을 빼지 않는다)
     * - 기본 레시피(위 줄들 중)가 없으면 빈 맵 → 부르는 쪽에서 NEEDS_FIX
     */
    @Transactional(readOnly = true)
    public Map<Long, BigDecimal> usageOf(Long menuId, List<OptionQty> options, SalesOrderType orderType, Instant at) {
        Set<Long> menuIds = new HashSet<>();
        menuIds.add(menuId);
        options.stream().map(OptionQty::menuId).filter(Objects::nonNull).forEach(menuIds::add);

        Map<Long, List<RecipeItem>> recipeByMenu = new HashMap<>();
        for (RecipeItem r : findValidAt(menuIds, recipeTypeOf(orderType), at)) {
            recipeByMenu.computeIfAbsent(r.getMenuId(), k -> new java.util.ArrayList<>()).add(r);
        }

        List<RecipeItem> baseRecipe = recipeByMenu.getOrDefault(menuId, List.of());
        if (baseRecipe.isEmpty()) {
            return Map.of();   // 기본 레시피 없음
        }

        Map<Long, BigDecimal> usage = new HashMap<>();
        add(usage, baseRecipe, BigDecimal.ONE);
        for (OptionQty option : options) {
            if (option.menuId() == null || option.qty() == 0) {
                continue;      // 제외된 옵션 → 사용량 0
            }
            add(usage, recipeByMenu.getOrDefault(option.menuId(), List.of()), BigDecimal.valueOf(option.qty()));
        }
        usage.values().removeIf(q -> q.signum() == 0);
        return usage;
    }

    /**
     * 매장의 기본 메뉴별 1개당 품목 사용량 (#129, 재고 운영 기준 #118 매일 작업이 부른다).
     * 메뉴마다 usageOf(menuId, List.of(), at) 를 부른 결과와 같다: at 시점 레시피(valid_from ~ valid_to), applies_to = ALL 행만, 0 이 된 품목은 뺀다.
     * - 기본 메뉴만 (옵션 메뉴 · 옵션 사용량 제외). 판매 중지(INACTIVE) · 삭제된 메뉴(deleted_at)는 빠지고 판매 중 · 품절(SOLD_OUT)은 들어간다
     * - 기본 레시피가 없는 메뉴는 빠진다 (usageOf 가 빈 맵인 경우와 같다)
     * - 쿼리는 메뉴 수와 관계없이 두 번 (메뉴 목록 · 레시피)
     * 서버 안에서 부르는 함수라 checkOwner 를 하지 않는다 (부르는 쪽 매일 작업에는 사장님 로그인이 없다). 읽기만 한다.
     *
     * @return menuId(번호 순) → (itemId → 관리 단위 사용량)
     */
    @Transactional(readOnly = true)
    public Map<Long, Map<Long, BigDecimal>> baseUsageByMenu(Long storeId, Instant at) {
        List<Long> menuIds = menuRepository.findOperatingBaseMenus(storeId).stream()
                .map(Menu::getId)
                .toList();
        return baseUsageOf(menuIds, at);
    }

    /**
     * 메뉴 여러 개의 1개당 기본 사용량(ALL 줄만)을 쿼리 한 번으로 (baseUsageByMenu 가 부른다, 재고 운영 기준).
     * 메뉴마다 usageOf(menuId, List.of(), at) 를 부른 결과와 같다. 원가는 주문 유형 전용 줄도 보므로 baseUsageByOrderType 을 쓴다. 기본 레시피가 없는 메뉴는 빠진다. 매장 권한은 부르는 쪽이 확인한다.
     *
     * @return menuId(받은 순서) → (itemId → 관리 단위 사용량)
     */
    @Transactional(readOnly = true)
    public Map<Long, Map<Long, BigDecimal>> baseUsageOf(Collection<Long> menuIds, Instant at) {
        if (menuIds.isEmpty()) {
            return Map.of();
        }
        return baseUsage(menuIds, findValidAt(menuIds, RecipeAppliesTo.ALL, at));
    }

    /**
     * 매장 · 포장 · 배달 기본 사용량 (baseUsageByOrderType 결과). 값은 모두 menuId(받은 순서) → (itemId → 관리 단위 사용량)
     *
     * @param dineIn  ALL + DINE_IN 줄
     * @param takeout ALL + TAKEOUT_DELIVERY 줄
     */
    public record BaseUsageByOrderType(Map<Long, Map<Long, BigDecimal>> dineIn, Map<Long, Map<Long, BigDecimal>> takeout) {}

    /**
     * 매장(ALL + DINE_IN 줄) · 포장 · 배달(ALL + TAKEOUT_DELIVERY 줄) 기본 사용량을 레시피 쿼리 한 번으로 (#357, 원가 일괄 계산).
     * 각각 메뉴마다 usageOf(menuId, List.of(), DINE_IN · TAKEOUT, at) 를 부른 결과와 같다. 기본 레시피가 없는 메뉴는 빠진다.
     */
    @Transactional(readOnly = true)
    public BaseUsageByOrderType baseUsageByOrderType(Collection<Long> menuIds, Instant at) {
        if (menuIds.isEmpty()) {
            return new BaseUsageByOrderType(Map.of(), Map.of());
        }
        List<RecipeItem> rows = recipeItemRepository.findValidAtIn(menuIds, List.of(RecipeAppliesTo.values()), at);
        return new BaseUsageByOrderType(
                baseUsage(menuIds, rows.stream().filter(r -> r.getAppliesTo() != RecipeAppliesTo.TAKEOUT_DELIVERY).toList()),
                baseUsage(menuIds, rows.stream().filter(r -> r.getAppliesTo() != RecipeAppliesTo.DINE_IN).toList()));
    }

    /** 레시피 행 → menuId(받은 순서) → 기본 사용량. 행이 없는 메뉴는 빠진다 */
    private Map<Long, Map<Long, BigDecimal>> baseUsage(Collection<Long> menuIds, List<RecipeItem> rows) {
        Map<Long, List<RecipeItem>> recipeByMenu = new HashMap<>();
        for (RecipeItem r : rows) {
            recipeByMenu.computeIfAbsent(r.getMenuId(), k -> new java.util.ArrayList<>()).add(r);
        }
        Map<Long, Map<Long, BigDecimal>> result = new LinkedHashMap<>();
        for (Long menuId : menuIds) {
            List<RecipeItem> recipe = recipeByMenu.getOrDefault(menuId, List.of());
            if (recipe.isEmpty()) {
                continue;   // 기본 레시피 없음
            }
            Map<Long, BigDecimal> usage = new HashMap<>();
            add(usage, recipe, BigDecimal.ONE);
            usage.values().removeIf(q -> q.signum() == 0);
            result.put(menuId, usage);
        }
        return result;
    }

    /**
     * 판매 주문 유형 → 레시피 주문 유형 (#313 결정 A). 매장 → DINE_IN, 포장 · 배달 → TAKEOUT_DELIVERY,
     * 모름(UNKNOWN · null) → null (ALL 줄만 쓴다). usageOf 와 같은 패키지 테스트만 쓴다
     */
    static RecipeAppliesTo recipeTypeOf(SalesOrderType orderType) {
        if (orderType == null) {
            return null;
        }
        return switch (orderType) {
            case DINE_IN -> RecipeAppliesTo.DINE_IN;
            case TAKEOUT, DELIVERY -> RecipeAppliesTo.TAKEOUT_DELIVERY;
            case UNKNOWN -> null;
        };
    }

    /** at 시각의 레시피 행: ALL 줄 + recipeType 전용 줄 (null · ALL 이면 ALL 줄만) */
    private List<RecipeItem> findValidAt(Collection<Long> menuIds, RecipeAppliesTo recipeType, Instant at) {
        if (recipeType == null || recipeType == RecipeAppliesTo.ALL) {
            return recipeItemRepository.findValidAt(menuIds, RecipeAppliesTo.ALL, at);
        }
        return recipeItemRepository.findValidAtIn(menuIds, List.of(RecipeAppliesTo.ALL, recipeType), at);
    }

    /** 레시피 행들의 수량 × times 를 품목별로 더한다 */
    private void add(Map<Long, BigDecimal> usage, List<RecipeItem> recipe, BigDecimal times) {
        for (RecipeItem r : recipe) {
            usage.merge(r.getItemId(), r.getQuantity().multiply(times), BigDecimal::add);
        }
    }

    /** 레시피 한 줄을 검사용으로: 품목 · 사용량 · 적용 주문 유형 (저장 요청 줄과 저장된 행을 같은 모양으로 비교) */
    /** 레시피 한 줄의 품목 · 양 · 적용 주문 (옵션 초안 검증 RecipeDraftService 도 쓴다) */
    record Portion(Long itemId, BigDecimal quantity, RecipeAppliesTo appliesTo) {
        static Portion of(RecipeItem r) {
            return new Portion(r.getItemId(), r.getQuantity(), r.getAppliesTo());
        }
    }

    /** 사용량을 따로 따지는 주문 유형. ALL 줄은 두 유형 모두에 들어간다 */
    private static final List<RecipeAppliesTo> ORDER_TYPES = List.of(RecipeAppliesTo.DINE_IN, RecipeAppliesTo.TAKEOUT_DELIVERY);

    /**
     * 기본 레시피 + 옵션 1개(1회)를 더해 음수가 되는 품목이 있으면 400 (#71, #54 합의 5).
     * 옵션을 저장하면 지금 기본 레시피와, 기본 레시피를 저장하면 지금 옵션들과 하나씩 맞춰 본다.
     * 옵션 여러 개 · 수량 2 이상을 함께 고른 판매의 음수는 저장 때 다 막을 수 없어서 판매 차감이 NEEDS_FIX 로 둔다.
     */
    private void checkNotOverDeducted(Long storeId, Menu menu, List<Portion> saving) {
        if (menu.isOption()) {
            List<Portion> base = recipeItemRepository.findByMenuIdAndValidToIsNull(menu.getParentMenuId()).stream().map(Portion::of).toList();
            Set<Long> over = overDeducted(base, saving);
            if (!over.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "옵션이 메뉴 레시피보다 많이 빼서 사용량이 음수가 됩니다: " + itemNames(storeId, over));
            }
            return;
        }
        List<Menu> options = menuRepository.findByParentMenuIdOrderByIdAsc(menu.getId());
        if (options.isEmpty()) {
            return;
        }
        Map<Long, List<Portion>> optionRecipes = new HashMap<>();
        recipeItemRepository.findByMenuIdInAndValidToIsNull(options.stream().map(Menu::getId).toList())
                .forEach(r -> optionRecipes.computeIfAbsent(r.getMenuId(), k -> new java.util.ArrayList<>()).add(Portion.of(r)));
        for (Menu option : options) {
            Set<Long> over = overDeducted(saving, optionRecipes.getOrDefault(option.getId(), List.of()));
            if (!over.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "옵션 '" + option.getName() + "' 을(를) 더하면 사용량이 음수가 됩니다: " + itemNames(storeId, over)
                                + ". 옵션 레시피를 먼저 고쳐 주세요");
            }
        }
    }

    /** 주문 유형마다 기본 + 옵션 사용량을 품목별로 더해 음수인 품목 (번호 순) */
    static Set<Long> overDeducted(List<Portion> base, List<Portion> option) {
        Set<Long> over = new TreeSet<>();
        for (RecipeAppliesTo type : ORDER_TYPES) {
            Map<Long, BigDecimal> total = new HashMap<>();
            Stream.concat(base.stream(), option.stream())
                    .filter(p -> p.appliesTo() == RecipeAppliesTo.ALL || p.appliesTo() == type)
                    .forEach(p -> total.merge(p.itemId(), p.quantity(), BigDecimal::add));
            total.forEach((itemId, qty) -> {
                if (qty.signum() < 0) {
                    over.add(itemId);
                }
            });
        }
        return over;
    }

    /** 오류 안내용 품목 이름 (못 찾으면 번호) */
    private String itemNames(Long storeId, Set<Long> itemIds) {
        Map<Long, InventoryItemResponse> items = inventoryItemService.getItemsByIds(storeId, itemIds);
        return itemIds.stream()
                .map(id -> items.containsKey(id) ? items.get(id).name() : String.valueOf(id))
                .collect(java.util.stream.Collectors.joining(", "));
    }

    /** 이 매장의 메뉴만. 다른 매장 메뉴 번호면 404 */
    private Menu findMenu(Long storeId, Long menuId) {
        return menuRepository.findByIdAndStoreId(menuId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "메뉴를 찾을 수 없습니다"));
    }

    /** 레시피 행에 품목 이름 · 단위를 붙인다. 품목은 한 번에 조회 (품목 수만큼 쿼리하지 않게) */
    private RecipeResponse toResponse(Long storeId, Long menuId, List<RecipeItem> rows) {
        Set<Long> itemIds = new HashSet<>();
        rows.forEach(r -> itemIds.add(r.getItemId()));
        return toResponse(menuId, rows, inventoryItemService.getItemsByIds(storeId, itemIds));
    }

    private RecipeResponse toResponse(Long menuId, List<RecipeItem> rows, Map<Long, InventoryItemResponse> items) {
        List<RecipeResponse.Line> lines = rows.stream()
                .map(r -> {
                    InventoryItemResponse item = items.get(r.getItemId());
                    return new RecipeResponse.Line(r.getId(), r.getItemId(),
                            item == null ? null : item.name(), item == null ? null : item.unit(),
                            r.getQuantity(), r.getAppliesTo(), r.getSource(), r.getSuggestionId(), r.getValidFrom());
                })
                .toList();
        return new RecipeResponse(menuId, lines);
    }
}
