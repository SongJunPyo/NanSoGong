package com.nansogong.service;

import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.InventoryItemResponse;
import com.nansogong.dto.MenuAnalysisResponse;
import com.nansogong.dto.MenuResponse;
import com.nansogong.dto.MenuSearchTrendRequest;
import com.nansogong.dto.MenuSearchTrendResponse;
import com.nansogong.dto.MenuSettingResponse;
import com.nansogong.dto.MenuSuggestContextResponse;
import com.nansogong.dto.MenuSuggestTrendRequest;
import com.nansogong.dto.MenuSuggestTrendResponse;
import com.nansogong.dto.MenuSuggestionAddRequest;
import com.nansogong.dto.MenuSuggestionResponse;
import com.nansogong.dto.MenuSuggestionSummaryResponse;
import com.nansogong.dto.RecipeContextResponse;
import com.nansogong.dto.RecipeDraftValidateRequest;
import com.nansogong.dto.RecipeDraftValidateResponse;
import com.nansogong.dto.RecipeSaveRequest;
import com.nansogong.exception.MenuSearchTrendException;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuCategory;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuSource;
import com.nansogong.model.MenuType;
import com.nansogong.model.RecipeItem;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.MenuCategoryRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.MenuSettingRepository;
import com.nansogong.repository.RecipeItemRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * AI 신메뉴 추천 (#133, UF-16 2~5단계 · 구현-4-5). 계약 예시: contracts/new-menu/
 * <ul>
 *   <li>작업 시작 → Python 이 맥락 · 트렌드(내부 API)를 읽고 MENU 제안 1개를 저장한다 (한 작업 = 후보 1개)</li>
 *   <li>금액(원가 · 추천 판매가 · 마진)은 서버가 화면에 보여 줄 때 지금 단가로 계산한다. AI 가 만든 금액은 쓰지 않는다</li>
 *   <li>메뉴 추가하기는 승인 대기 없이 메뉴 + 레시피를 한 트랜잭션으로 저장하고 제안에 메뉴를 기록한다 (같은 제안은 한 번만)</li>
 *   <li>추천 · 추가만으로 기존 메뉴 · 레시피 · 재고 · 발주 · POS 를 바꾸지 않는다</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class MenuSuggestService {

    /** 매장이 목표 원가율을 정하지 않았을 때 쓰는 값 % */
    public static final BigDecimal DEFAULT_TARGET_COST_RATE = new BigDecimal("30.00");
    static final int SALES_DAYS = 28;
    static final int TREND_WEEKS = 12;
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final StoreService storeService;
    private final InventoryItemService inventoryItemService;      // 품목(준표)은 service 로만
    private final AgentJobStartService agentJobStartService;      // AI 작업 시작은 에이전트 쪽 service 로만
    private final AgentSuggestionService agentSuggestionService;  // 제안 조회 · 메뉴 추가 기록도 에이전트 쪽 service 로만
    private final RecipeDraftService recipeDraftService;
    private final RecipeService recipeService;
    private final MenuService menuService;
    private final MenuAnalysisService menuAnalysisService;
    private final MenuSearchTrendService menuSearchTrendService;
    private final MenuRepository menuRepository;
    private final MenuCategoryRepository categoryRepository;
    private final MenuSettingRepository settingRepository;
    private final RecipeItemRepository recipeItemRepository;
    private final JsonMapper jsonMapper;

    // ---- 작업 시작 (화면) ----

    /**
     * 신메뉴 추천 작업 시작. 같은 매장의 추천이 진행 중이면 새로 만들지 않고 그 작업을 돌려준다 (created = false).
     * Python 호출이 있어 트랜잭션을 걸지 않는다 (작업 행은 AgentJobStartService 가 따로 커밋한다).
     */
    public AgentJobStartService.Started start(Long memberId, Long storeId, String focus) {
        storeService.checkOwner(memberId, storeId);
        String trimmed = focus == null || focus.isBlank() ? null : focus.strip();
        Map<String, Object> input = new HashMap<>();
        input.put("focus", trimmed);
        return agentJobStartService.start(storeId, memberId, AgentJobType.NEW_MENU_SUGGEST,
                RecipeDraftService.newMenuWorkflowKey(storeId), input, input);
    }

    // ---- 내부 API (Python) ----

    /** 맥락: 사용 중 품목 · 모든 기본 메뉴와 지금 레시피 · 최근 28일 판매 분석 · 부족한 자료 코드 */
    @Transactional(readOnly = true)
    public MenuSuggestContextResponse context(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        List<RecipeContextResponse.Item> items = recipeDraftService.contextItems(memberId, storeId);

        List<Menu> menus = menuRepository.findByStoreIdAndMenuTypeOrderByIdAsc(storeId, MenuType.MENU);
        Set<Long> menuIds = menus.stream().map(Menu::getId).collect(Collectors.toSet());
        Map<Long, List<RecipeItem>> recipeByMenu = recipeItemRepository.findByStoreIdAndValidToIsNull(storeId).stream()
                .filter(r -> menuIds.contains(r.getMenuId()))
                .collect(Collectors.groupingBy(RecipeItem::getMenuId));
        Set<Long> recipeItemIds = recipeByMenu.values().stream().flatMap(List::stream).map(RecipeItem::getItemId).collect(Collectors.toSet());
        Map<Long, InventoryItemResponse> itemInfo = inventoryItemService.getItemsByIds(storeId, recipeItemIds);
        List<MenuSuggestContextResponse.Menu> menuRows = menus.stream()
                .map(m -> new MenuSuggestContextResponse.Menu(m.getId(), m.getName(), m.getCategory(), m.getPrice(), m.getSaleStatus(), m.isDeleted(),
                        recipeByMenu.getOrDefault(m.getId(), List.of()).stream()
                                .map(r -> {
                                    InventoryItemResponse info = itemInfo.get(r.getItemId());
                                    return new RecipeContextResponse.Line(r.getItemId(), info == null ? null : info.name(),
                                            info == null ? null : info.unit(), r.getQuantity(), r.getAppliesTo());
                                })
                                .toList()))
                .toList();

        List<String> gaps = new ArrayList<>();
        MenuSuggestContextResponse.Sales sales = sales(memberId, storeId, gaps);
        if (items.stream().anyMatch(i -> i.unitCost() == null)) {
            gaps.add("MISSING_UNIT_COST");
        }
        gaps.add("STOCK_NOT_PROVIDED");   // 재고 수량은 재고 도메인 계약이 생기면 넣는다
        return new MenuSuggestContextResponse(items, menuRows, sales, gaps);
    }

    /** 어제까지 최근 28일 vs 그 앞 28일 (메뉴 분석 #116 재사용). 받은 날이 없으면 null */
    private MenuSuggestContextResponse.Sales sales(Long memberId, Long storeId, List<String> gaps) {
        LocalDate to = LocalDate.now(KST).minusDays(1);
        LocalDate from = to.minusDays(SALES_DAYS - 1);
        MenuAnalysisResponse analysis = menuAnalysisService.analyze(memberId, storeId, from, to, null, null);
        if (analysis.totalQuantity() == null) {
            gaps.add("SALES_NOT_RECEIVED");
            return null;
        }
        if (!analysis.received() || !analysis.previousReceived()) {
            gaps.add("SALES_PARTIAL");
        }
        return new MenuSuggestContextResponse.Sales(analysis.from(), analysis.to(), analysis.previousFrom(), analysis.previousTo(),
                analysis.received(), analysis.previousReceived(), salesMenus(analysis.popular()), salesMenus(analysis.poor()));
    }

    private static List<MenuSuggestContextResponse.SalesMenu> salesMenus(List<MenuAnalysisResponse.Row> rows) {
        return rows.stream()
                .map(r -> new MenuSuggestContextResponse.SalesMenu(r.menuId(), r.name(), r.category(), r.quantity(), r.changeRate()))
                .toList();
    }

    /**
     * 키워드(1~5개)의 최근 12주 주별 상대 검색 관심도. 키워드마다 한 묶음으로 한 번에 조회한다 (서로 비교할 수 있게).
     * 키가 없거나 외부 오류면 available = false 로 돌려준다 (추천은 트렌드 없이 계속). 외부 호출이라 트랜잭션을 걸지 않는다.
     */
    public MenuSuggestTrendResponse trends(Long memberId, Long storeId, MenuSuggestTrendRequest request) {
        List<String> keywords = request.keywords().stream().map(String::strip).toList();
        if (new LinkedHashSet<>(keywords).size() != keywords.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "같은 키워드를 두 번 보냈어요");
        }
        LocalDate[] period = trendPeriod(LocalDate.now(KST));
        MenuSearchTrendRequest lookup = new MenuSearchTrendRequest(period[0], period[1], "week",
                keywords.stream().map(k -> new MenuSearchTrendRequest.KeywordGroup(k, List.of(k))).toList());
        MenuSearchTrendResponse found;
        try {
            found = menuSearchTrendService.search(memberId, storeId, lookup);
        } catch (MenuSearchTrendException e) {
            return MenuSuggestTrendResponse.unavailable("NAVER_TREND_NOT_CONFIGURED".equals(e.getCode()) ? "NOT_CONFIGURED" : "UNAVAILABLE");
        }
        return new MenuSuggestTrendResponse(true, null, found.source(), found.mock(), found.fetchedAt(), found.startDate(), found.endDate(),
                found.timeUnit(), found.results().stream().map(g -> new MenuSuggestTrendResponse.Keyword(g.title(), g.data())).toList());
    }

    /**
     * 트렌드 기간 [시작 월요일, 끝 일요일]: 네이버는 주를 월 ~ 일로 나눈다. 끝을 오늘 전의 가장 가까운 일요일(어제가 일요일이면 어제),
     * 시작을 그 12주 전 월요일로 맞춰야 첫 주 · 마지막 주가 며칠짜리 조각으로 나와 관심도가 갑자기 떨어진 것처럼 보이지 않는다
     */
    static LocalDate[] trendPeriod(LocalDate today) {
        LocalDate end = today.minusDays(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
        return new LocalDate[] {end.minusWeeks(TREND_WEEKS).plusDays(1), end};
    }

    // ---- 추천 목록 · 상세 (화면) ----

    @Transactional(readOnly = true)
    public List<MenuSuggestionSummaryResponse> list(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        return agentSuggestionService.findByWorkflow(storeId, RecipeDraftService.newMenuWorkflowKey(storeId), SuggestionType.MENU).stream()
                .map(s -> {
                    Payload p = payload(s);
                    return new MenuSuggestionSummaryResponse(s.suggestionId(), p.menuName(), p.category(), p.reason(), s.addedMenuId(), s.createdAt());
                })
                .toList();
    }

    /** 추천 한 건: 재료 연결 · 원가는 지금 매장 품목 · 단가로 다시 검증 · 계산한다 (추천 뒤 품목 · 단가가 바뀌었을 수 있다) */
    @Transactional(readOnly = true)
    public MenuSuggestionResponse detail(Long memberId, Long storeId, Long suggestionId) {
        storeService.checkOwner(memberId, storeId);
        AgentSuggestionResponse s = findSuggestion(memberId, storeId, suggestionId);
        Payload p = payload(s);
        RecipeDraftValidateResponse check = recipeDraftService.validate(memberId, storeId,
                new RecipeDraftValidateRequest(p.menuName() == null || p.menuName().isBlank() ? "신메뉴" : p.menuName(), p.lines()));

        List<MenuSuggestionResponse.Line> lines = new ArrayList<>();
        for (int i = 0; i < p.lines().size(); i++) {
            RecipeDraftValidateRequest.Line draft = p.lines().get(i);
            RecipeDraftValidateResponse.Line result = check.lines().get(i);
            lines.add(new MenuSuggestionResponse.Line(result.itemId(), draft.itemName(),
                    // 관리 단위로 바꾸지 못한 줄(UNIT_MISMATCH · UNKNOWN_UNIT 등)은 초안의 수량 · 단위를 그대로 보여 준다 ('우유 20 G' 가 '20 ML' 로 보이지 않게)
                    result.normalizedQty() != null ? result.normalizedQty() : draft.quantity(),
                    result.normalizedQty() != null && result.unit() != null ? result.unit().name() : draft.unit(), result.ok(),
                    result.reason() == null ? null : result.reason().name(), result.unitCost()));
        }
        String costStatus = !check.valid() ? "INVALID"
                : check.lines().stream().anyMatch(l -> l.reason() == RecipeDraftValidateResponse.Reason.NEW_ITEM) ? "NEW_ITEMS"
                : check.totalCost() == null ? "MISSING_COST"
                : "COMPLETE";
        BigDecimal cost = "COMPLETE".equals(costStatus) ? check.totalCost() : null;

        MenuSettingResponse setting = setting(storeId);
        BigDecimal price = cost == null ? null : suggestedPrice(cost, setting.targetCostRate());
        BigDecimal priceCostRate = price == null ? null : cost.multiply(HUNDRED).divide(price, 1, RoundingMode.HALF_UP);
        BigDecimal profit = price == null ? null : price.subtract(cost).setScale(2, RoundingMode.HALF_UP);

        MenuCategory category = p.category() == null ? null
                : categoryRepository.findByStoreIdAndNameIgnoreCase(storeId, p.category()).orElse(null);
        Map<String, Object> evidence = s.evidence() == null ? Map.of() : s.evidence();
        return new MenuSuggestionResponse(s.suggestionId(), p.menuName(), p.category(), category == null ? null : category.getGroup(),
                p.description(), p.reason(), p.keywords(), lines, costStatus, cost, setting.targetCostRate(), setting.isDefault(),
                price, priceCostRate, profit, categoryPrice(storeId, p.category()),
                mapOrNull(evidence.get("sales")), mapOrNull(evidence.get("trends")), stringList(evidence.get("dataGaps")),
                textOrNull(evidence.get("baseDate")), textOrNull(evidence.get("focus")), s.addedMenuId(), s.createdAt());
    }

    /** 추천 판매가 = 원가 ÷ (목표 원가율 / 100), 100원 단위 반올림 (최소 100원) */
    static BigDecimal suggestedPrice(BigDecimal cost, BigDecimal targetCostRate) {
        BigDecimal raw = cost.multiply(HUNDRED).divide(targetCostRate, 4, RoundingMode.HALF_UP);
        BigDecimal rounded = raw.setScale(-2, RoundingMode.HALF_UP).setScale(0, RoundingMode.UNNECESSARY);
        return rounded.max(HUNDRED);
    }

    /** 같은 카테고리 기존 메뉴(삭제 · 판매 중지 제외)의 판매가 범위 */
    private MenuSuggestionResponse.PriceRange categoryPrice(Long storeId, String category) {
        if (category == null) {
            return null;
        }
        List<BigDecimal> prices = menuRepository.findByStoreIdAndMenuTypeOrderByIdAsc(storeId, MenuType.MENU).stream()
                .filter(m -> !m.isDeleted() && m.getSaleStatus() != MenuSaleStatus.INACTIVE)
                .filter(m -> m.getCategory() != null && m.getCategory().equalsIgnoreCase(category))
                .map(Menu::getPrice)
                .toList();
        if (prices.isEmpty()) {
            return null;
        }
        return new MenuSuggestionResponse.PriceRange(prices.stream().min(BigDecimal::compareTo).orElseThrow(),
                prices.stream().max(BigDecimal::compareTo).orElseThrow(), prices.size());
    }

    // ---- 메뉴 추가하기 (화면) ----

    /** created: 이번에 새로 만들었는지 (같은 추천으로 이미 추가했으면 false 와 그 메뉴) */
    public record Added(MenuResponse menu, boolean created) {}

    /**
     * 사장님이 확인 · 보완한 메뉴 + 레시피를 한 트랜잭션으로 저장하고 추천에 메뉴를 기록한다. 승인 대기는 없다.
     * 추천 행을 먼저 잠가서 동시에 눌러도 메뉴는 하나만 생긴다. 레시피 저장이 실패하면 메뉴도 저장되지 않는다.
     * 레시피 규칙은 레시피 저장과 같다 (매장 품목만 · 양수 · 같은 품목 한 줄 · 모든 주문 줄 필요).
     */
    @Transactional
    public Added addMenu(Long memberId, Long storeId, Long suggestionId, MenuSuggestionAddRequest request) {
        storeService.checkOwner(memberId, storeId);
        AgentSuggestionResponse locked = agentSuggestionService.lockForMenuAdd(storeId, suggestionId,
                RecipeDraftService.newMenuWorkflowKey(storeId), SuggestionType.MENU);
        if (locked.addedMenuId() != null) {
            return new Added(menuService.getMenu(memberId, storeId, locked.addedMenuId()), false);
        }
        MenuResponse menu = menuService.createMenu(memberId, storeId, request.menu(), MenuSource.AI_SUGGESTED);
        recipeService.saveNewMenuRecipe(memberId, storeId, menu.id(), new RecipeSaveRequest(request.items(), suggestionId));
        agentSuggestionService.markMenuAdded(storeId, suggestionId, menu.id());
        return new Added(menuService.getMenu(memberId, storeId, menu.id()), true);
    }

    // ---- 메뉴 설정 (목표 원가율) ----

    @Transactional(readOnly = true)
    public MenuSettingResponse getSetting(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        return setting(storeId);
    }

    @Transactional
    public MenuSettingResponse updateSetting(Long memberId, Long storeId, BigDecimal targetCostRate) {
        storeService.checkOwner(memberId, storeId);
        BigDecimal rate = targetCostRate.setScale(2, RoundingMode.UNNECESSARY);
        settingRepository.upsert(storeId, rate);   // 첫 저장을 동시에 해도 행은 하나 (INSERT … ON CONFLICT)
        return new MenuSettingResponse(rate, false);
    }

    private MenuSettingResponse setting(Long storeId) {
        return settingRepository.findByStoreId(storeId)
                .map(s -> new MenuSettingResponse(s.getTargetCostRate(), false))
                .orElse(new MenuSettingResponse(DEFAULT_TARGET_COST_RATE, true));
    }

    // ---- 도우미 ----

    /** 신메뉴 추천 제안만 (다른 업무의 MENU 제안 · 다른 매장 번호는 404) */
    private AgentSuggestionResponse findSuggestion(Long memberId, Long storeId, Long suggestionId) {
        AgentSuggestionResponse s = agentSuggestionService.get(memberId, storeId, suggestionId);
        if (s.suggestionType() != SuggestionType.MENU || !RecipeDraftService.newMenuWorkflowKey(storeId).equals(s.workflowKey())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "추천을 찾을 수 없어요");
        }
        return s;
    }

    /** 제안 payload (contracts/new-menu/suggestion.request.json). 저장 전에 검사를 통과한 값이다 */
    record Payload(String menuName, String category, String description, String reason, List<String> keywords,
                   List<RecipeDraftValidateRequest.Line> lines) {}

    private Payload payload(AgentSuggestionResponse s) {
        Payload p = jsonMapper.convertValue(s.payload() == null ? Map.of() : s.payload(), Payload.class);
        return new Payload(p.menuName(), p.category(), p.description(), p.reason(),
                p.keywords() == null ? List.of() : p.keywords(), p.lines() == null ? List.of() : p.lines());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOrNull(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    private static String textOrNull(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().filter(Objects::nonNull).map(String::valueOf).toList();
    }
}
