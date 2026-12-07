package com.nansogong.service;

import com.nansogong.dto.AgentRunningJobResponse;
import com.nansogong.dto.InventoryItemResponse;
import com.nansogong.dto.RecipeContextResponse;
import com.nansogong.dto.RecipeDraftValidateRequest;
import com.nansogong.dto.RecipeDraftValidateResponse;
import com.nansogong.dto.RecipeDraftValidateResponse.Reason;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.ItemCost;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuType;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.RecipeItem;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.RecipeItemRepository;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * AI 레시피 초안용 맥락 조회 · 초안 검증 (#35 ① ②, UF-15).
 * AI 는 DB 를 직접 보지 않으므로 Spring 이 매장 재료를 알려 주고, AI 가 만든 초안을 매장 품목 · 단위 · 단가 기준으로 확인한다.
 * 저장은 하지 않는다 (확인된 초안은 제안으로 저장되고, 사장님이 추가를 누를 때 레시피 저장 규칙으로 다시 검증된다).
 *
 * 내부 API(/internal/ai-jobs/{jobId}/…)에 연결할 때는 ai_job 행의 매장 · 요청 사용자를 넘긴다 (요청 본문의 storeId 를 쓰지 않음).
 */
@Service
@RequiredArgsConstructor
public class RecipeDraftService {

    /** 초안 단위 → 품목 관리 단위와 곱할 값. 여기 없는 단위는 UNKNOWN_UNIT */
    private static final Map<String, Conversion> UNITS = Map.of(
            "G", new Conversion(ItemUnit.G, BigDecimal.ONE),
            "KG", new Conversion(ItemUnit.G, BigDecimal.valueOf(1000)),
            "ML", new Conversion(ItemUnit.ML, BigDecimal.ONE),
            "L", new Conversion(ItemUnit.ML, BigDecimal.valueOf(1000)),
            "EA", new Conversion(ItemUnit.EA, BigDecimal.ONE));

    private record Conversion(ItemUnit unit, BigDecimal factor) {}

    private final StoreService storeService;
    private final InventoryItemService inventoryItemService;   // 품목(준표)은 service 로만 부른다
    private final MenuRepository menuRepository;
    private final RecipeItemRepository recipeItemRepository;
    private final ItemCostRepository itemCostRepository;
    private final AgentJobStartService agentJobStartService;   // AI 작업 시작은 에이전트 쪽 service 로만
    private final JsonMapper jsonMapper;
    private final Validator validator;

    /** 레시피 초안 업무 키: 같은 메뉴면 같은 값 (가장 길어도 37자, ai_job.workflow_key 64자 · Python 1 ~ 64자 안) */
    static String draftWorkflowKey(Long menuId) {
        return "recipe-draft:menu:" + menuId;
    }

    /** 신메뉴 추천 업무 키 (#133): 매장당 진행 중 작업 하나 (가장 길어도 36자) */
    public static String newMenuWorkflowKey(Long storeId) {
        return "new-menu:store:" + storeId;
    }

    /** 신메뉴 추천 제안에 새 재료(NEW_ITEM)는 이만큼까지 (요구사항 4-5 '필요한 경우 신규 재료 1~2개') */
    static final int MAX_NEW_ITEMS = 2;

    /**
     * 신메뉴 추천 제안을 저장하기 전 마지막 확인 (#133, 에이전트 제안 저장이 부른다). Python 이 먼저 같은 기준으로 고친다.
     * 어기면 400: 레시피 줄을 읽을 수 없음 · 검증 실패 줄이 있음 · 새 재료 3개 이상 · 매장 품목을 하나도 쓰지 않음
     * · 기존 기본 메뉴(판매 중지 · 삭제 포함)와 이름이 같음 (띄어쓰기 · 영문 대소문자 무시)
     * · 사장님이 고른 재료(작업 입력 itemIds, #480)가 레시피에 없음. 고른 재료는 AI 가 보낸 값이 아니라 시작할 때 서버가 저장한 작업 입력으로 본다
     *
     * @param jobInput 작업 입력 (ai_job.request_params)
     */
    @Transactional(readOnly = true)
    public void checkNewMenuSuggestion(Long memberId, Long storeId, Map<String, Object> jobInput, Map<String, Object> payload) {
        RecipeDraftValidateRequest draft;
        try {
            draft = jsonMapper.convertValue(payload, RecipeDraftValidateRequest.class);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "신메뉴 제안의 메뉴 이름 · 레시피를 읽을 수 없어요");
        }
        // convertValue 는 @NotBlank · @NotNull 을 보지 않는다 → 빈 칸이 validate 까지 가면 500 (Python 이 재시도를 반복한다). 여기서 400 으로 막는다
        if (draft == null || !validator.validate(draft).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "신메뉴 제안의 메뉴 이름 · 재료 이름 · 사용량 · 단위를 확인해 주세요");
        }
        RecipeDraftValidateResponse result = validate(memberId, storeId, draft);
        if (!result.valid()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "검증을 통과하지 못한 레시피예요");
        }
        long newItems = result.lines().stream().filter(line -> line.reason() == Reason.NEW_ITEM).count();
        if (newItems > MAX_NEW_ITEMS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "새 재료는 " + MAX_NEW_ITEMS + "개까지예요");
        }
        if (result.lines().stream().noneMatch(line -> line.itemId() != null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "매장 재료를 하나 이상 써야 해요");
        }
        // 이름만 적은 줄도 검증이 매장 품목으로 찾아 준다. 그래서 초안 줄이 아니라 검증 결과의 품목 번호로 본다
        Set<Long> used = result.lines().stream().map(RecipeDraftValidateResponse.Line::itemId).filter(Objects::nonNull).collect(Collectors.toSet());
        List<Long> missing = selectedItemIds(jobInput).stream().filter(id -> !used.contains(id)).toList();
        if (!missing.isEmpty()) {
            Map<Long, InventoryItemResponse> names = inventoryItemService.getItemsByIds(storeId, missing);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "고른 재료가 레시피에 없어요: "
                    + missing.stream().map(id -> names.containsKey(id) ? names.get(id).name() : String.valueOf(id)).collect(Collectors.joining(", ")));
        }
        String name = sameNameKey(draft.menuName());
        boolean duplicate = menuRepository.findByStoreIdAndMenuTypeOrderByIdAsc(storeId, MenuType.MENU).stream()
                .anyMatch(menu -> sameNameKey(menu.getName()).equals(name));
        if (duplicate) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기존 메뉴와 이름이 같아요: " + draft.menuName().strip());
        }
    }

    /** 신메뉴 작업 입력의 고른 재료 번호 (MenuSuggestService.start 가 저장한다). 없으면 빈 목록 (이전 방식 · 트렌드 방향) */
    static List<Long> selectedItemIds(Map<String, Object> jobInput) {
        Object value = jobInput == null ? null : jobInput.get("itemIds");
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().filter(Number.class::isInstance).map(n -> ((Number) n).longValue()).toList();
    }

    /** 이름 비교용: 띄어쓰기를 빼고 영문을 소문자로 */
    static String sameNameKey(String name) {
        return name.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    /**
     * 기존 메뉴의 AI 레시피 초안 요청 (#82, UF-04 3단계 · UF-15).
     * 옵션 메뉴면 작업 입력에 기본 메뉴 이름(baseMenuName)을 넣어 옵션 모드로 시작한다 (#220, 기본 레시피 대비 증감량 초안).
     * 같은 메뉴의 초안이 진행 중이면 새로 만들지 않고 그 작업을 돌려준다. 결과는 작업 진행 · 제안 조회로 본다.
     * Python 호출이 있어 트랜잭션을 걸지 않는다 (작업 행은 AgentJobStartService 가 따로 커밋한다).
     */
    public AgentJobStartService.Started requestDraft(Long memberId, Long storeId, Long menuId) {
        storeService.checkOwner(memberId, storeId);
        Menu menu = menuRepository.findByIdAndStoreId(menuId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "메뉴를 찾을 수 없습니다"));
        Menu base = menu.isOption() ? optionBase(storeId, menu) : menu;
        if (base == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "옵션의 기본 메뉴를 찾을 수 없어요");
        }
        if (menu.isDeleted() || base.isDeleted()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "삭제된 메뉴예요. 메뉴 기록에서 먼저 복구해 주세요");
        }
        if (!menu.isOption()) {
            return agentJobStartService.start(storeId, memberId, AgentJobType.RECIPE_DRAFT, draftWorkflowKey(menuId),
                    Map.of("menuId", menuId, "menuName", menu.getName()),
                    Map.of("menuName", menu.getName()));
        }
        // 옵션: 기본 메뉴 이름은 시작할 때의 값으로 넣는다 (기본 레시피는 Python 이 맥락을 읽을 때의 것)
        return agentJobStartService.start(storeId, memberId, AgentJobType.RECIPE_DRAFT, draftWorkflowKey(menuId),
                Map.of("menuId", menuId, "menuName", menu.getName(), "baseMenuId", base.getId(), "baseMenuName", base.getName()),
                Map.of("menuName", menu.getName(), "baseMenuName", base.getName()));
    }

    /**
     * 진행 중인 레시피 초안 작업 (#574). 시작과 같은 업무 키(기본 · 옵션 메뉴 모두 메뉴 번호)로 찾는다. 없으면 runningJob = null.
     * 메뉴는 확인하지 않는다: 작업을 매장 번호와 함께 찾으므로 없는 · 다른 매장 메뉴는 null 이다
     */
    public AgentRunningJobResponse runningDraft(Long memberId, Long storeId, Long menuId) {
        storeService.checkOwner(memberId, storeId);
        return new AgentRunningJobResponse(agentJobStartService.findRunning(storeId, AgentJobType.RECIPE_DRAFT, draftWorkflowKey(menuId)).orElse(null));
    }

    /** 사용 중 품목과 현재 단가 (확인되지 않았으면 null). 레시피 초안 · 신메뉴 추천 맥락이 같이 쓴다 */
    @Transactional(readOnly = true)
    public List<RecipeContextResponse.Item> contextItems(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        Map<Long, ItemCost> costs = currentCosts(storeId);
        return activeItems(memberId, storeId).stream()
                .map(i -> {
                    ItemCost cost = costs.get(i.id());
                    return new RecipeContextResponse.Item(i.id(), i.name(), i.unit(),
                            cost == null ? null : cost.getUnitCost(), cost == null ? null : cost.getSource());
                })
                .toList();
    }

    /** ① 기본 메뉴 초안 · 신메뉴 추천용 맥락 (baseMenu 없음) */
    @Transactional(readOnly = true)
    public RecipeContextResponse context(Long memberId, Long storeId) {
        return context(memberId, storeId, null);
    }

    /**
     * ① 매장의 사용 중 품목(현재 단가 포함)과 기본 메뉴별 지금 레시피.
     * draftMenuId 가 옵션 메뉴면 옵션이 붙는 기본 메뉴와 그 지금 레시피를 baseMenu 로 함께 준다 (#220, 판매 중지여도 준다).
     * 기본 메뉴 초안 · 신메뉴 추천(draftMenuId null)이거나 옵션의 기본 메뉴를 찾지 못하면 baseMenu 는 null
     */
    @Transactional(readOnly = true)
    public RecipeContextResponse context(Long memberId, Long storeId, Long draftMenuId) {
        List<RecipeContextResponse.Item> items = contextItems(memberId, storeId);

        Map<Long, List<RecipeItem>> recipeByMenu = recipeItemRepository.findByStoreIdAndValidToIsNull(storeId).stream()
                .collect(Collectors.groupingBy(RecipeItem::getMenuId));
        // 레시피에는 사용 중지된 품목이 남아 있을 수 있어서 이름 · 단위는 번호로 따로 가져온다
        Set<Long> recipeItemIds = recipeByMenu.values().stream().flatMap(List::stream)
                .map(RecipeItem::getItemId).collect(Collectors.toSet());
        Map<Long, InventoryItemResponse> recipeItems = inventoryItemService.getItemsByIds(storeId, recipeItemIds);

        List<RecipeContextResponse.Menu> menus = menuRepository.findOperatingBaseMenus(storeId).stream()
                .map(m -> toContextMenu(m, recipeByMenu.getOrDefault(m.getId(), List.of()), recipeItems))
                .toList();
        Menu draftMenu = draftMenu(storeId, draftMenuId);
        Menu base = draftMenu != null && draftMenu.isOption() ? optionBase(storeId, draftMenu) : null;
        RecipeContextResponse.BaseMenu baseMenu = null;
        if (base != null) {
            RecipeContextResponse.Menu view = toContextMenu(base, recipeByMenu.getOrDefault(base.getId(), List.of()), recipeItems);
            baseMenu = new RecipeContextResponse.BaseMenu(base.getId(), base.getName(), view.recipe());
        }
        return new RecipeContextResponse(items, menus, baseMenu);
    }

    /**
     * ② AI 초안 검증. 줄마다 매장 품목을 찾고, 관리 단위로 바꾸고, 현재 단가로 원가를 계산한다. 매장에 없는 재료는 새 재료(NEW_ITEM)로 통과시킨다.
     * 하나라도 ok 가 아니면 valid = false (AI 가 reason 을 보고 고친다). 단가가 없는 품목은 valid 를 막지 않고 missingCosts 로 알린다.
     */
    @Transactional(readOnly = true)
    public RecipeDraftValidateResponse validate(Long memberId, Long storeId, RecipeDraftValidateRequest request) {
        return validate(memberId, storeId, null, request);
    }

    /**
     * ② 초안 검증. draftMenuId 가 옵션 메뉴면 옵션 모드다 (#220, 레시피 저장의 옵션 규칙과 같다):
     * - 사용량은 0 이 아니면 된다 (빼는 양은 음수). 0 이면 INVALID_QTY
     * - 빼는 줄(음수)은 매장 품목이어야 한다. 매장에 없는 재료면 NEW_ITEM 이 아니라 ITEM_NOT_FOUND
     * - 지금 기본 레시피와 더해 음수가 되는 품목의 줄은 OVER_DEDUCTED (RecipeService 레시피 저장과 같은 계산).
     *   초안 줄은 모든 주문(ALL)에 적용된다고 보고 계산한다
     */
    @Transactional(readOnly = true)
    public RecipeDraftValidateResponse validate(Long memberId, Long storeId, Long draftMenuId, RecipeDraftValidateRequest request) {
        storeService.checkOwner(memberId, storeId);
        List<RecipeDraftValidateRequest.Line> lines = request.lines();
        Menu draftMenu = draftMenu(storeId, draftMenuId);
        boolean option = draftMenu != null && draftMenu.isOption();

        Set<Long> requestedIds = lines.stream().map(RecipeDraftValidateRequest.Line::itemId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, InventoryItemResponse> byId = inventoryItemService.getItemsByIds(storeId, requestedIds);   // 다른 매장 · 없는 품목은 빠진다
        // 이름으로 찾을 때: 사용 중 품목에서 찾고, 없으면 사용 중지 품목 이름인지 본다 (같은 재료를 새 재료로 다시 등록하지 않게)
        List<InventoryItemResponse> allItems = allItems(memberId, storeId);
        Map<String, List<InventoryItemResponse>> activeByName = allItems.stream().filter(InventoryItemResponse::active)
                .collect(Collectors.groupingBy(i -> nameKey(i.name())));
        Set<String> inactiveNames = allItems.stream().filter(i -> !i.active())
                .map(i -> nameKey(i.name())).collect(Collectors.toSet());
        Map<Long, ItemCost> costs = currentCosts(storeId);

        List<RecipeDraftValidateResponse.Line> results = new ArrayList<>();
        List<Long> missingCosts = new ArrayList<>();
        Set<Long> seenItemIds = new HashSet<>();
        Set<String> seenNewNames = new HashSet<>();
        BigDecimal total = BigDecimal.ZERO;
        boolean allOk = true;
        boolean hasNewItem = false;

        for (RecipeDraftValidateRequest.Line line : lines) {
            InventoryItemResponse item = null;
            boolean newItem = false;
            Reason reason = null;

            if (line.itemId() != null) {
                item = byId.get(line.itemId());
                if (item == null) {
                    reason = Reason.ITEM_NOT_FOUND;        // 번호를 줬는데 없음 · 다른 매장 품목
                } else if (!item.active()) {
                    reason = Reason.ITEM_INACTIVE;
                }
            } else {
                String key = nameKey(line.itemName());
                List<InventoryItemResponse> found = activeByName.getOrDefault(key, List.of());
                if (found.size() > 1) {
                    reason = Reason.ITEM_AMBIGUOUS;
                } else if (found.size() == 1) {
                    item = found.get(0);
                } else if (inactiveNames.contains(key)) {
                    reason = Reason.ITEM_INACTIVE;          // 사용 중지 품목과 같은 이름 → 새 재료로 보지 않는다
                } else if (option && line.quantity().signum() < 0) {
                    reason = Reason.ITEM_NOT_FOUND;         // 옵션: 매장에 없는 재료는 뺄 수 없다 (새 재료는 더하는 줄에만)
                } else {
                    newItem = true;                         // 매장에 없는 새 재료 (문제 아님)
                }
            }
            if (reason == null && !newItem && !seenItemIds.add(item.id())) {
                reason = Reason.DUPLICATE_ITEM;
            }
            if (reason == null && newItem && !seenNewNames.add(nameKey(line.itemName()))) {
                reason = Reason.DUPLICATE_ITEM;             // 같은 새 재료가 두 번
            }
            Conversion conversion = UNITS.get(line.unit().strip().toUpperCase(Locale.ROOT));
            if (reason == null && conversion == null) {
                reason = Reason.UNKNOWN_UNIT;
            }
            if (reason == null && !newItem && conversion.unit() != item.unit()) {
                reason = Reason.UNIT_MISMATCH;
            }
            BigDecimal normalized = null;
            if (reason == null) {
                normalized = line.quantity().multiply(conversion.factor()).setScale(3, RoundingMode.HALF_UP);   // 레시피 수량은 소수 3자리
                if (option ? normalized.signum() == 0 : normalized.signum() <= 0) {
                    reason = Reason.INVALID_QTY;
                }
            }

            if (reason != null) {
                allOk = false;
                results.add(new RecipeDraftValidateResponse.Line(false, reason,
                        item == null ? null : item.id(), null, item == null ? null : item.unit(), null));
                continue;
            }

            if (newItem) {
                hasNewItem = true;   // 단가를 알 수 없어 원가 합계를 내지 않는다
                results.add(new RecipeDraftValidateResponse.Line(true, Reason.NEW_ITEM, null, normalized, conversion.unit(), null));
                continue;
            }

            ItemCost cost = costs.get(item.id());
            BigDecimal unitCost = cost == null ? null : cost.getUnitCost();
            if (unitCost == null) {
                missingCosts.add(item.id());   // 확인되지 않은 단가는 만들어 넣지 않는다
            } else {
                total = total.add(normalized.multiply(unitCost));
            }
            results.add(new RecipeDraftValidateResponse.Line(true, null, item.id(), normalized, item.unit(), unitCost));
        }

        if (option && markOverDeducted(results, optionBase(storeId, draftMenu))) {
            allOk = false;
        }
        BigDecimal totalCost = allOk && !hasNewItem && missingCosts.isEmpty() ? total.setScale(2, RoundingMode.HALF_UP) : null;
        return new RecipeDraftValidateResponse(allOk, results, List.of(), totalCost, missingCosts);
    }

    /**
     * 옵션 초안에서 통과한 줄(매장 품목)을 지금 기본 레시피와 더해 음수가 되는 품목이면 OVER_DEDUCTED 로 바꾼다. 바꾼 줄이 있으면 true.
     * 기본 메뉴를 찾지 못했으면(base null) 기본 레시피를 빈 것으로 본다 (빼는 줄은 모두 음수가 된다)
     */
    private boolean markOverDeducted(List<RecipeDraftValidateResponse.Line> results, Menu base) {
        List<RecipeService.Portion> baseRecipe = base == null ? List.of()
                : recipeItemRepository.findByMenuIdAndValidToIsNull(base.getId()).stream()
                        .map(r -> new RecipeService.Portion(r.getItemId(), r.getQuantity(), r.getAppliesTo())).toList();
        List<RecipeService.Portion> draft = results.stream()
                .filter(l -> l.ok() && l.itemId() != null)
                .map(l -> new RecipeService.Portion(l.itemId(), l.normalizedQty(), RecipeAppliesTo.ALL))
                .toList();
        Set<Long> over = RecipeService.overDeducted(baseRecipe, draft);
        if (over.isEmpty()) {
            return false;
        }
        results.replaceAll(l -> l.ok() && l.itemId() != null && over.contains(l.itemId())
                ? new RecipeDraftValidateResponse.Line(false, Reason.OVER_DEDUCTED, l.itemId(), l.normalizedQty(), l.unit(), l.unitCost())
                : l);
        return true;
    }

    /** 초안 대상 메뉴 (이 매장 것만). 번호가 없거나 다른 매장 메뉴면 null (기본 메뉴 모드로 검증한다) */
    private Menu draftMenu(Long storeId, Long draftMenuId) {
        return draftMenuId == null ? null : menuRepository.findByIdAndStoreId(draftMenuId, storeId).orElse(null);
    }

    /** 옵션이 붙는 기본 메뉴 (판매 중지 · 삭제여도). 찾지 못하면 null */
    private Menu optionBase(Long storeId, Menu option) {
        return menuRepository.findByIdAndStoreId(option.getParentMenuId(), storeId).orElse(null);
    }

    private RecipeContextResponse.Menu toContextMenu(Menu menu, List<RecipeItem> recipe, Map<Long, InventoryItemResponse> items) {
        List<RecipeContextResponse.Line> lines = recipe.stream()
                .map(r -> {
                    InventoryItemResponse item = items.get(r.getItemId());
                    return new RecipeContextResponse.Line(r.getItemId(), item == null ? null : item.name(),
                            item == null ? null : item.unit(), r.getQuantity(), r.getAppliesTo());
                })
                .toList();
        return new RecipeContextResponse.Menu(menu.getId(), menu.getName(), menu.getCategory(), menu.getPrice(), lines);
    }

    /** 매장의 품목 전체 (사용 중지 포함, 이름 순) */
    private List<InventoryItemResponse> allItems(Long memberId, Long storeId) {
        return inventoryItemService.getItems(memberId, storeId, null, null, Pageable.unpaged(Sort.by("name"))).getContent();
    }

    /** 매장의 사용 중 품목 전체 (이름 순) */
    private List<InventoryItemResponse> activeItems(Long memberId, Long storeId) {
        return inventoryItemService.getItems(memberId, storeId, null, true, Pageable.unpaged(Sort.by("name"))).getContent();
    }

    /** 품목별 현재 단가 (단가 기록이 없는 품목은 없음) */
    private Map<Long, ItemCost> currentCosts(Long storeId) {
        return itemCostRepository.findLatestByStoreId(storeId, Instant.now()).stream()
                .collect(Collectors.toMap(ItemCost::getItemId, Function.identity(), (a, b) -> a));
    }

    /** 이름 비교용: 앞뒤 공백 무시, 영문 대소문자 무시 */
    private static String nameKey(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }
}
