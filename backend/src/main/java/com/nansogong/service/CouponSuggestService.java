package com.nansogong.service;

import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentRunningJobResponse;
import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.dto.CouponConditionRequest;
import com.nansogong.dto.CouponEditRequest;
import com.nansogong.dto.CouponContextResponse;
import com.nansogong.dto.CouponIssue;
import com.nansogong.dto.CouponSettingsResponse;
import com.nansogong.dto.CouponTimeRange;
import com.nansogong.dto.CouponValidateResponse;
import com.nansogong.dto.InventoryStockSummaryResponse;
import com.nansogong.dto.MenuCostResponse;
import com.nansogong.dto.MenuResponse;
import com.nansogong.dto.SalesMenuSales;
import com.nansogong.dto.SalesWeekdaySales;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Coupon;
import com.nansogong.model.CouponDayOfWeek;
import com.nansogong.model.CouponDiscountType;
import com.nansogong.model.CouponIssueCode;
import com.nansogong.model.InventoryStockStatus;
import com.nansogong.model.SuggestionStatus;
import com.nansogong.exception.CouponEditRejectedException;
import com.nansogong.exception.CouponException;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuType;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.CouponRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 쿠폰 제안 맥락 · 조건 검증 (구현-2-6 ②, #150). Python 쿠폰 제안 그래프(#41)가 내부 API 로 부른다.
 * 계약 · 계산식 · 코드: contracts/coupon-suggest/README.md
 * <ul>
 *   <li>할인액 · 적용 가격 · 마진 · 최대 할인 부담 · 예산은 모두 여기서 계산한다. AI 는 조건 후보만 만든다</li>
 *   <li>모르는 값(원가 · 판매 · 예산 · 대상 메뉴)은 0 이 아니라 null. 계산할 수 없으면 실패 코드로 알리고 임의 값으로 채우지 않는다</li>
 *   <li>다른 도메인은 service 로만 읽는다: 메뉴 목록 · 원가 · 레시피 재료(메뉴), 재고 상태(재고), 판매(매출), 운영 설정(쿠폰 ← 매장)</li>
 *   <li>매장 · 사장님은 부르는 쪽(AgentJobService)이 ai_job 행에서 정해 넘긴다</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponSuggestService {

    /** 최근 판매를 세는 날 수 (어제까지) */
    static final int SALES_DAYS = 28;
    /** 1개당 최대 할인 = (판매가 − 원가) × 이 비율. LOW_MARGIN 기준은 이 한 곳에만 둔다 (#150 리뷰 A) */
    static final BigDecimal MAX_DISCOUNT_SHARE_OF_MARGIN = new BigDecimal("0.5");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal MAX_RATE = BigDecimal.valueOf(99);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 재고 충돌 문장에 이름을 적는 재료 수 (나머지는 "외 N개") */
    private static final int STOCK_CONFLICT_NAMES = 3;

    private final CouponSettingsService couponSettingsService;
    private final CouponRepository couponRepository;
    private final MenuService menuService;                   // 메뉴는 service 로만 부른다
    private final MenuCostService menuCostService;
    private final RecipeService recipeService;               // 메뉴별 재료 사용량 (메뉴 도메인)
    private final InventoryStockService inventoryStockService;   // 재료 재고 상태는 재고 service 로만 부른다
    private final SalesSummaryService salesSummaryService;   // 매출은 service 로만 부른다
    private final JsonMapper jsonMapper;
    private final StoreService storeService;
    private final AgentJobStartService agentJobStartService;      // AI 작업 시작은 에이전트 쪽 service 로만
    private final AgentSuggestionService agentSuggestionService;
    private final PlatformTransactionManager transactionManager;   // 재고 현황을 따로 REPEATABLE_READ 로 읽는다 (stockSummaries)

    // ---- 작업 시작 (화면, #151) ----

    /**
     * 새 쿠폰 추천의 업무 키 = coupon:store:{매장}:{AI 가 새로 만든(AI_GENERATED) 가장 최근 쿠폰 제안 번호, 없으면 0}.
     * - 새 추천 작업만 AI_GENERATED 를 저장하고, 새 추천 작업은 같은 키라 하나만 돈다 → 도는 동안 키가 그대로다.
     *   다시 추천 · 직접 수정 버전이 그사이 저장돼도 키가 바뀌지 않아 두 번 눌러도 · 진행 중 조회도 그 작업 하나다
     * - 작업이 제안을 저장하면 다음 새 추천은 새 키 → 기존 추천을 대체하지 않고 따로 쌓인다. 같은 업무의 새 버전은 다시 추천 · 직접 수정만 만든다
     * - 이 키의 업무에는 아직 제안이 없다 (업무의 첫 버전은 새 추천이 만들고, 그 번호는 늘 키의 번호보다 크다)
     *   → 승인 쿠폰(coupon.workflow_key, 전역 UNIQUE)과 겹치지 않는다
     * 단, 가장 최근 새 추천이 아직 사전 점검 보류(NEEDS_FIX · PRECHECK, 조건 없음)면 그 업무 키를 그대로 쓴다:
     * 설정 · 원가를 채우기 전에 여러 번 눌러도 빈 보류 추천이 쌓이지 않고 새 결과가 대체한다
     */
    static String workflowKey(Long storeId, Long latestSuggestionId) {
        return "coupon:store:" + storeId + ":" + (latestSuggestionId == null ? 0 : latestSuggestionId);
    }

    private String newSuggestionKey(Long storeId) {
        return agentSuggestionService.latestAiGenerated(storeId, SuggestionType.COUPON)
                .map(latest -> isPrecheckHold(latest) ? latest.workflowKey() : workflowKey(storeId, latest.suggestionId()))
                .orElse(workflowKey(storeId, null));
    }

    /** 사전 점검 보류 (조건 없음). 결정 전 상태라 그 업무의 최신 버전이다 (새 버전이 저장되면 대체됨이 된다) */
    private static boolean isPrecheckHold(AgentSuggestionResponse suggestion) {
        return suggestion.status() == SuggestionStatus.NEEDS_FIX && suggestion.evidence() != null
                && "PRECHECK".equals(suggestion.evidence().get("stage"));
    }

    /**
     * 쿠폰 제안 작업 시작. 새 추천 작업이 진행 중이면 새로 만들지 않고 그 작업을 돌려준다 (created = false).
     * 설정 · 원가 · 판매가 부족해도 시작한다 — 사전 점검 보류(NEEDS_FIX)로 사유를 보여 준다.
     * Python 호출이 있어 트랜잭션을 걸지 않는다 (작업 행은 AgentJobStartService 가 따로 커밋한다). 작업 입력은 지금 빈 객체 (계약 README)
     */
    public AgentJobStartService.Started start(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        return agentJobStartService.start(storeId, memberId, AgentJobType.COUPON_SUGGEST, newSuggestionKey(storeId), Map.of(), Map.of());
    }

    /**
     * 진행 중인 쿠폰 제안 작업 (#573). 없으면 runningJob = null.
     * - suggestionId 가 없으면 새 추천 작업 (시작과 같은 업무 키): 쿠폰 생성 화면을 다시 열었을 때 진행을 이어서 보여 준다
     * - suggestionId 가 있으면 그 추천의 업무로 도는 작업 (다시 추천): 추천 화면이 진행을 보여 주고 직접 수정 버튼을 끄는 데 쓴다.
     *   없거나 다른 매장 · 쿠폰이 아닌 제안은 404
     */
    public AgentRunningJobResponse running(Long memberId, Long storeId, Long suggestionId) {
        storeService.checkOwner(memberId, storeId);
        String key;
        if (suggestionId == null) {
            key = newSuggestionKey(storeId);
        } else {
            AgentSuggestionResponse suggestion = agentSuggestionService.get(memberId, storeId, suggestionId);
            if (suggestion.suggestionType() != SuggestionType.COUPON) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "쿠폰 추천을 찾을 수 없어요");
            }
            key = suggestion.workflowKey();
        }
        return new AgentRunningJobResponse(agentJobStartService.findRunning(storeId, AgentJobType.COUPON_SUGGEST, key).orElse(null));
    }

    /**
     * 쿠폰 추천안 재생성 (구현-2-7 ②, #195). "이렇게 바꿔서 다시 추천해 줘" 요청 문구와 기준 제안으로 같은 업무 키의 AI 작업을 시작한다.
     * - 기준 제안: 그 업무의 최신 버전 · 검토 대기 · 보완 필요 · 보류 (AgentSuggestionService.checkRegenerable)
     * - 작업 입력 · request_params = { baseSuggestionId, request }
     * - 같은 업무 키로 AI 작업이 진행 중이면 409 (그 작업을 돌려주면 요청 문구가 어디에도 남지 않는다, #255 리뷰. 직접 수정과 같음)
     */
    public AgentJobResponse regenerate(Long memberId, Long storeId, Long suggestionId, String request) {
        storeService.checkOwner(memberId, storeId);
        String key = agentSuggestionService.checkRegenerable(storeId, suggestionId, SuggestionType.COUPON);
        Map<String, Object> input = Map.of("baseSuggestionId", suggestionId, "request", request.strip());
        // 진행 중인 작업이 있으면 start 가 새로 만들지 않고 그 작업을 돌려준다 (동시 요청 포함) → 요청 문구를 버리지 않게 409
        AgentJobStartService.Started started = agentJobStartService.start(storeId, memberId, AgentJobType.COUPON_SUGGEST, key, input, input);
        if (!started.created()) {
            throw new CouponException(HttpStatus.CONFLICT, "COUPON_SUGGESTION_JOB_RUNNING", "AI 가 다시 추천하는 중이에요. 끝난 뒤 요청해 주세요");
        }
        return started.job();
    }

    /** 판매 중인 기본 메뉴 */
    private record StoreMenu(Long id, String name, String category, BigDecimal price) {}

    /**
     * 승인 쿠폰을 해석한 값
     * @param menuIds 적용 메뉴. null 이면 대상 불명, 빈 목록이면 매장 전체
     * @param burden  최대 할인 부담. 계산할 수 없으면 null
     */
    private record LiveCoupon(Coupon coupon, List<Long> menuIds, List<CouponDayOfWeek> days, List<CouponTimeRange> times, BigDecimal burden) {}

    @Transactional(readOnly = true)
    public CouponContextResponse context(Long memberId, Long storeId) {
        return context(memberId, storeId, null, null);
    }

    /**
     * @param workflowKey      작업의 업무 키 (재생성 기준 제안을 찾을 때만 쓴다)
     * @param baseSuggestionId 재생성 작업의 기준 제안 (#195). 아니면 null → baseSuggestion = null
     */
    @Transactional(readOnly = true)
    public CouponContextResponse context(Long memberId, Long storeId, String workflowKey, Long baseSuggestionId) {
        Map<String, Object> baseSuggestion = baseSuggestionId == null ? null : baseSuggestion(storeId, workflowKey, baseSuggestionId);
        LocalDate today = LocalDate.now(KST);
        CouponSettingsResponse settings = couponSettingsService.forStore(storeId);
        List<StoreMenu> menus = storeMenus(memberId, storeId);
        Map<Long, BigDecimal> costs = costs(memberId, storeId, menus.stream().map(StoreMenu::id).toList());
        Map<Long, BigDecimal> prices = prices(menus);

        LocalDate salesFrom = today.minusDays(SALES_DAYS);
        LocalDate salesTo = today.minusDays(1);
        SalesMenuSales sales = salesSummaryService.sumByPosMenu(storeId, salesFrom, salesTo);
        Map<Long, Long> sold = recentSales(storeId, sales);

        YearMonth month = YearMonth.from(today);
        BigDecimal used = settings.monthlyBudget() == null ? null : usedIn(storeId, month, prices);
        CouponContextResponse.Budget budget = new CouponContextResponse.Budget(month, used,
                used == null ? null : won(settings.monthlyBudget().subtract(used)));

        List<CouponIssue> issues = new ArrayList<>();
        if (!settingsReady(settings)) issues.add(noSettings());
        Set<Long> excluded = new HashSet<>(settings.excludedMenuIds());
        List<StoreMenu> candidates = menus.stream().filter(m -> !excluded.contains(m.id())).toList();
        if (candidates.stream().noneMatch(m -> costs.get(m.id()) != null)) {
            issues.add(new CouponIssue(CouponIssueCode.COST_UNKNOWN, null,
                    "원가가 확인된 메뉴가 없어요. 메뉴 레시피와 재료 단가를 등록해 주세요"));
        } else if (candidates.stream().map(m -> maxUnitDiscount(m.price(), costs.get(m.id())))
                .noneMatch(cap -> cap != null && cap.signum() > 0)) {
            issues.add(new CouponIssue(CouponIssueCode.NO_DISCOUNTABLE_MENU, null,
                    "원가를 빼면 할인할 여유가 있는 메뉴가 없어요. 판매가나 재료 단가를 확인해 주세요"));
        }
        if (sold == null) {
            issues.add(new CouponIssue(CouponIssueCode.NO_SALES_DATA, null,
                    "최근 " + SALES_DAYS + "일 판매 기록을 받지 못했어요. POS 연동을 확인해 주세요"));
        }

        return new CouponContextResponse(
                settings,
                new CouponContextResponse.SalesPeriod(salesFrom, salesTo, sales.receivedDays()),
                menus.stream().map(m -> new CouponContextResponse.Menu(m.id(), m.name(), m.category(), m.price(), costs.get(m.id()),
                        maxUnitDiscount(m.price(), costs.get(m.id())), sold == null ? null : sold.getOrDefault(m.id(), 0L))).toList(),
                salesSummaryService.sumByHour(storeId, salesFrom, salesTo),
                weekdaySales(storeId, salesFrom, salesTo),
                liveCoupons(storeId, today, prices).stream().map(c -> new CouponContextResponse.ActiveCoupon(c.coupon().getId(),
                        c.coupon().getName(), c.coupon().getValidFrom(), c.coupon().getValidTo(), c.menuIds(), c.days(), c.times())).toList(),
                budget,
                new CouponContextResponse.Precheck(issues.isEmpty(), List.copyOf(issues)),
                baseSuggestion);
    }

    /** 조건 후보를 계산 · 검증한다. 저장하지 않는다 */
    @Transactional(readOnly = true)
    public CouponValidateResponse validate(Long memberId, Long storeId, CouponConditionRequest request) {
        return validate(memberId, storeId, request, null, true);
    }

    /**
     * 승인한 쿠폰을 POS 에 보내기 직전 다시 검증한다 (#227, UF-19 실행 직전 조건 변경). 승인 때와 같은 계산이지만:
     * - 이 쿠폰 자신은 진행 쿠폰 · 예산 사용액에서 뺀다 (이미 승인돼 coupon 행이 있다 → 빼지 않으면 자기와 충돌 · 예산 이중 계산)
     * - 시작일이 지난 것(PAST_PERIOD)은 보지 않는다 (운영 중에 다시 보내는 경우. 종료일이 지났는지는 부르는 쪽이 따로 본다)
     * - 재고 충돌(STOCK_CONFLICT)은 보지 않는다. 재고는 판매 · 입고로 수시로 바뀐다. 승인 때 본 재고가 보내기 직전에 잠깐 부족해졌다고
     *   이미 승인한 쿠폰을 다시 보낼 수 없는 실패(재시도 불가)로 만들지 않는다 (재고는 추천 검증 · 직접 수정 · 승인 때 본다).
     *   쓰지 않을 레시피 · 재고도 읽지 않는다 (읽다 실패하면 POS 에 보내지도 않은 쿠폰이 확인 중이 된다)
     */
    @Transactional(readOnly = true)
    public CouponValidateResponse revalidateApproved(Long memberId, Long storeId, CouponConditionRequest request, Long couponId) {
        CouponValidateResponse result = validate(memberId, storeId, request, couponId, false);
        List<CouponIssue> issues = result.issues().stream()
                .filter(i -> i.code() != CouponIssueCode.PAST_PERIOD).toList();
        return new CouponValidateResponse(issues.isEmpty(), issues, result.calculated());
    }

    /** 새 버전은 이전 버전과의 기간 충돌만 빼며 이전에 승인한 예산은 계속 보수적으로 확보한다. */
    @Transactional(readOnly = true)
    public CouponValidateResponse validateReplacement(Long memberId, Long storeId, CouponConditionRequest request, Long previousId) {
        return validate(memberId, storeId, request, previousId, true, true);
    }

    /** checkStock = false 면 재고 충돌(STOCK_CONFLICT)을 보지 않고 레시피 · 재고도 읽지 않는다 */
    private CouponValidateResponse validate(Long memberId, Long storeId, CouponConditionRequest request, Long excludeCouponId,
                                            boolean checkStock) {
        return validate(memberId, storeId, request, excludeCouponId, checkStock, false);
    }

    private CouponValidateResponse validate(Long memberId, Long storeId, CouponConditionRequest request, Long excludeCouponId,
                                            boolean checkStock, boolean keepPreviousBudget) {
        checkShape(request);
        LocalDate today = LocalDate.now(KST);
        CouponSettingsResponse settings = couponSettingsService.forStore(storeId);
        Map<Long, StoreMenu> menus = new LinkedHashMap<>();
        storeMenus(memberId, storeId).forEach(m -> menus.put(m.id(), m));
        // 원가는 요청한 메뉴만 한 번에 계산한다 (일괄 조회 getCosts: 쿼리 수는 메뉴 수와 관계없이 같다)
        Map<Long, BigDecimal> costs = costs(memberId, storeId, request.menuIds().stream().filter(menus::containsKey).toList());
        Map<Long, List<String>> shortItems = checkStock
                ? stockConflicts(storeId, request.menuIds().stream().filter(menus::containsKey).toList())
                : Map.of();
        Set<Long> excluded = new HashSet<>(settings.excludedMenuIds());

        List<CouponIssue> issues = new ArrayList<>();
        if (!settingsReady(settings)) issues.add(noSettings());
        if (request.validFrom().isBefore(today)) {
            issues.add(new CouponIssue(CouponIssueCode.PAST_PERIOD, null, "시작일이 이미 지났어요. 오늘 이후로 정해 주세요"));
        }

        List<CouponValidateResponse.MenuCalc> calcs = new ArrayList<>();
        BigDecimal maxPerUse = BigDecimal.ZERO;
        for (Long menuId : request.menuIds()) {
            StoreMenu menu = menus.get(menuId);
            if (menu == null) {
                issues.add(new CouponIssue(CouponIssueCode.UNKNOWN_MENU, menuId, "판매 중인 메뉴가 아니에요 (메뉴 번호 " + menuId + ")"));
                continue;
            }
            if (excluded.contains(menuId)) {
                issues.add(new CouponIssue(CouponIssueCode.EXCLUDED_MENU, menuId, menu.name() + "은(는) 쿠폰에서 제외한 메뉴예요"));
            }
            BigDecimal price = won(menu.price());
            BigDecimal discount = discountOf(request.discountType(), request.discountValue(), price);
            maxPerUse = maxPerUse.max(discount.min(price));   // 판매가보다 큰 할인은 판매가까지만 실제로 깎인다
            BigDecimal couponPrice = price.subtract(discount);
            if (couponPrice.signum() <= 0) {
                couponPrice = null;
                issues.add(new CouponIssue(CouponIssueCode.DISCOUNT_EXCEEDS_PRICE, menuId, menu.name() + "은(는) 할인액이 판매가와 같거나 커요"));
            }
            BigDecimal cost = costs.get(menuId);
            BigDecimal maxUnit = maxUnitDiscount(price, cost);
            if (cost == null) {
                issues.add(new CouponIssue(CouponIssueCode.COST_UNKNOWN, menuId, menu.name() + "은(는) 원가를 몰라서 손익을 계산할 수 없어요"));
            } else if (couponPrice != null && discount.compareTo(maxUnit) > 0) {
                issues.add(new CouponIssue(CouponIssueCode.LOW_MARGIN, menuId,
                        menu.name() + "은(는) 1개에 " + maxUnit.toPlainString() + "원까지만 할인할 수 있어요 (마진의 절반)"));
            }
            List<String> shortNames = shortItems.get(menuId);
            if (shortNames != null) {
                issues.add(new CouponIssue(CouponIssueCode.STOCK_CONFLICT, menuId, menu.name() + "에 쓰는 " + names(shortNames)
                        + "의 재고가 부족하거나 확인이 필요해요. 재고를 확인하거나 다른 메뉴로 바꿔 주세요"));
            }
            BigDecimal margin = couponPrice == null || cost == null ? null : marginRate(couponPrice, cost);
            calcs.add(new CouponValidateResponse.MenuCalc(menuId, price, discount, couponPrice, cost, margin));
        }

        if (!settings.excludedHours().isEmpty() && overlaps(request.timeRanges(), settings.excludedHours())) {
            issues.add(new CouponIssue(CouponIssueCode.EXCLUDED_TIME, null, "쿠폰을 쓰지 않기로 한 시간대와 겹쳐요"));
        }

        BigDecimal maxDiscount = won(maxPerUse.multiply(BigDecimal.valueOf(uses(request.issueQty(), request.usageLimitQty()))));

        Map<Long, BigDecimal> prices = prices(menus.values());
        BigDecimal remainingAfter = null;
        if (settings.monthlyBudget() != null) {
            YearMonth month = YearMonth.from(request.validFrom());
            BigDecimal used = usedIn(storeId, month, prices, keepPreviousBudget ? null : excludeCouponId);
            if (used == null) {
                issues.add(new CouponIssue(CouponIssueCode.BUDGET_UNKNOWN, null,
                        month.getMonthValue() + "월에 시작한 쿠폰 중 할인 부담을 계산할 수 없는 쿠폰이 있어 예산을 확인할 수 없어요"));
            } else {
                remainingAfter = won(settings.monthlyBudget().subtract(used).subtract(maxDiscount));
                if (remainingAfter.signum() < 0) {
                    issues.add(new CouponIssue(CouponIssueCode.OVER_BUDGET, null, "최대 할인 부담이 운영 시작 달(" + month.getMonthValue()
                            + "월)의 남은 예산을 넘어요. 그 달에 시작한 쿠폰의 최대 할인 부담을 합쳐서 봐요"));
                }
            }
        }

        for (LiveCoupon live : liveCoupons(storeId, today, prices)) {
            if (live.coupon().getId().equals(excludeCouponId)) continue;
            Long hit = conflict(request, live);
            if (hit != null) {
                Coupon c = live.coupon();
                issues.add(new CouponIssue(CouponIssueCode.PERIOD_CONFLICT, hit,
                        "'" + c.getName() + "' 쿠폰(" + c.getValidFrom() + " ~ " + c.getValidTo() + ")과 같은 메뉴 · 날짜 · 요일 · 시간대가 겹쳐요"));
            }
        }

        return new CouponValidateResponse(issues.isEmpty(), List.copyOf(issues),
                new CouponValidateResponse.Calculated(List.copyOf(calcs), maxDiscount, remainingAfter));
    }

    // ---- 추천안 직접 수정 (화면, #194) ----

    /**
     * 사장님이 고친 조건을 다시 검증하고, 통과하면 새 버전(OWNER_EDITED · PENDING)으로 저장한다. AI 를 부르지 않는다.
     * - 쿠폰 제안의 최신 버전 · 검토 대기 또는 보완 필요(VALIDATION)만 고칠 수 있다. 사전 점검 보류는 조건이 없어 409 (보완 후 재생성)
     * - 재검증에 실패하면 저장하지 않고 422 + 검증 결과 (버전이 쌓이지 않게)
     * - 최신 버전 · 상태 · 같은 업무의 승인 여부는 에이전트 쪽이 업무 키를 잠근 뒤 다시 확인한다
     * 트랜잭션을 걸지 않는다: 저장(saveOwnerEdit)이 업무 키를 잠근 뒤 제안을 새로 읽어야 해서, 앞에서 읽은 제안이 같은 영속성 컨텍스트에 남으면 안 된다
     */
    public AgentSuggestionResponse edit(Long memberId, Long storeId, Long suggestionId, CouponEditRequest request) {
        AgentSuggestionResponse base = agentSuggestionService.get(memberId, storeId, suggestionId);   // 매장 권한 · 다른 매장 제안은 404
        if (base.suggestionType() != SuggestionType.COUPON) {
            throw new CouponException(HttpStatus.NOT_FOUND, "NOT_FOUND", "쿠폰 추천안을 찾을 수 없어요");
        }
        if (base.status() == SuggestionStatus.NEEDS_FIX && "PRECHECK".equals(base.evidence().get("stage"))) {
            throw new CouponException(HttpStatus.CONFLICT, "COUPON_SUGGESTION_NOT_EDITABLE",
                    "조건 없이 보류된 추천안이라 고칠 수 없어요. 보완 항목을 해결한 뒤 다시 추천받아 주세요");
        }
        CouponConditionRequest condition = request.condition();
        CouponValidateResponse validation = validate(memberId, storeId, condition, null, true);   // 형식 오류는 400
        if (!validation.valid()) {
            throw new CouponEditRejectedException(validation);
        }
        Map<String, Object> evidence = new LinkedHashMap<>();   // AI 저장과 같은 모양 (contracts/coupon-suggest README "제안 저장")
        evidence.put("stage", null);
        evidence.put("issues", List.of());
        evidence.put("validation", jsonMapper.convertValue(validation, Map.class));
        evidence.put("revisions", 0);
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = jsonMapper.convertValue(condition, Map.class);
        String reason = request.changeReason() == null || request.changeReason().isBlank() ? null : request.changeReason().strip();
        return agentSuggestionService.saveOwnerEdit(storeId, suggestionId, SuggestionType.COUPON, condition.name(), condition.reason(),
                payload, evidence, reason);
    }

    // ---- 계산 (contracts/coupon-suggest/README.md) ----

    /** AMOUNT 는 그대로, RATE 는 판매가 × 할인율 ÷ 100 을 원 미만 버림 */
    static BigDecimal discountOf(CouponDiscountType type, BigDecimal value, BigDecimal price) {
        return type == CouponDiscountType.AMOUNT
                ? won(value)
                : price.multiply(value).divide(HUNDRED, 0, RoundingMode.FLOOR);
    }

    /** (적용 가격 − 원가) ÷ 적용 가격 × 100, 소수 첫째 자리 HALF_UP. 적용 가격은 0 보다 커야 한다 */
    static BigDecimal marginRate(BigDecimal couponPrice, BigDecimal unitCost) {
        return couponPrice.subtract(unitCost).multiply(HUNDRED).divide(couponPrice, 1, RoundingMode.HALF_UP);
    }

    /** 1개당 최대 할인 = (판매가 − 원가) × 50%, 원 미만 버림. 마진이 없으면 0, 원가를 모르면 null */
    static BigDecimal maxUnitDiscount(BigDecimal price, BigDecimal unitCost) {
        if (unitCost == null) return null;
        return price.subtract(unitCost).max(BigDecimal.ZERO).multiply(MAX_DISCOUNT_SHARE_OF_MARGIN).setScale(0, RoundingMode.FLOOR);
    }

    /** 실제로 쓸 수 있는 횟수 = min(발행 수량, 사용 한도). 둘 다 없으면 null (무제한) */
    static Integer uses(Integer issueQty, Integer usageLimitQty) {
        if (issueQty == null) return usageLimitQty;
        return usageLimitQty == null ? issueQty : Math.min(issueQty, usageLimitQty);
    }

    /** 두 시간대 목록(빈 목록 = 하루 종일)이 겹치는지. 끝 시각은 포함하지 않는다 */
    static boolean overlaps(List<CouponTimeRange> a, List<CouponTimeRange> b) {
        for (CouponTimeRange x : allDayIfEmpty(a)) {
            for (CouponTimeRange y : allDayIfEmpty(b)) {
                if (x.start().isBefore(y.end()) && y.start().isBefore(x.end())) return true;
            }
        }
        return false;
    }

    private static List<CouponTimeRange> allDayIfEmpty(List<CouponTimeRange> ranges) {
        return ranges.isEmpty() ? List.of(new CouponTimeRange(LocalTime.MIN, LocalTime.MAX)) : ranges;
    }

    /**
     * 후보와 진행 쿠폰이 실제로 겹치는 메뉴 (없으면 null). 메뉴 · 날짜 · 요일 · 시간대가 모두 겹쳐야 충돌이다.
     * 대상 불명 쿠폰(menuIds null)은 판단할 수 없어 충돌로 보지 않는다 (맥락에는 그대로 보여 준다)
     */
    static Long conflict(CouponConditionRequest r, LiveCoupon live) {
        Coupon c = live.coupon();
        if (live.menuIds() == null) return null;
        LocalDate from = r.validFrom().isAfter(c.getValidFrom()) ? r.validFrom() : c.getValidFrom();
        LocalDate to = r.validTo().isBefore(c.getValidTo()) ? r.validTo() : c.getValidTo();
        if (from.isAfter(to)) return null;
        Long menu = r.menuIds().stream().filter(id -> live.menuIds().isEmpty() || live.menuIds().contains(id)).findFirst().orElse(null);
        if (menu == null) return null;
        boolean dayHit = false;
        for (LocalDate d = from; !d.isAfter(to) && !d.isAfter(from.plusDays(6)); d = d.plusDays(1)) {   // 겹친 날짜 안의 요일만 (최대 7일 보면 충분)
            if (dayAllowed(r.daysOfWeek(), d) && dayAllowed(live.days(), d)) {
                dayHit = true;
                break;
            }
        }
        if (!dayHit || !overlaps(r.timeRanges(), live.times())) return null;
        return menu;
    }

    private static boolean dayAllowed(List<CouponDayOfWeek> days, LocalDate date) {
        return days.isEmpty() || days.stream().anyMatch(d -> d.toDayOfWeek() == date.getDayOfWeek());
    }

    /** 형식 오류는 400 (Python 모델이 미리 거른다). 내용 문제는 issues 로 */
    private static void checkShape(CouponConditionRequest r) {
        if (new HashSet<>(r.menuIds()).size() != r.menuIds().size()) throw bad("같은 메뉴를 두 번 넣을 수 없습니다");
        if (new HashSet<>(r.daysOfWeek()).size() != r.daysOfWeek().size()) throw bad("같은 요일을 두 번 넣을 수 없습니다");
        if (r.discountType() == CouponDiscountType.RATE && (r.discountValue().compareTo(BigDecimal.ONE) < 0 || r.discountValue().compareTo(MAX_RATE) > 0)) {
            throw bad("할인율은 1 ~ 99 사이여야 합니다");
        }
        if (r.discountType() == CouponDiscountType.AMOUNT && r.discountValue().stripTrailingZeros().scale() > 0) {
            throw bad("할인액은 원 단위 정수여야 합니다");
        }
        if (r.validTo().isBefore(r.validFrom())) throw bad("종료일이 시작일보다 빠릅니다");
        for (CouponTimeRange t : r.timeRanges()) {
            if (!t.start().isBefore(t.end())) throw bad("시간대는 시작이 끝보다 빨라야 합니다");
        }
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static BigDecimal won(BigDecimal amount) {
        return amount.setScale(0, RoundingMode.HALF_UP);
    }

    private static boolean settingsReady(CouponSettingsResponse s) {
        return s.configured() && s.goal() != null && s.monthlyBudget() != null;
    }

    private static CouponIssue noSettings() {
        return new CouponIssue(CouponIssueCode.NO_COUPON_SETTINGS, null, "프로모션 운영 설정에서 목표와 월 예산을 저장해 주세요");
    }

    /** 재생성 맥락의 기준 제안 { suggestionId, version, status, payload, evidence } (#195). 시작 때 확인했으므로 없으면 작업 입력이 잘못된 것 */
    private Map<String, Object> baseSuggestion(Long storeId, String workflowKey, Long suggestionId) {
        AgentSuggestionResponse base = agentSuggestionService.findInWorkflow(storeId, suggestionId, workflowKey, SuggestionType.COUPON)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "재생성 기준 제안을 찾을 수 없습니다"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("suggestionId", base.suggestionId());
        result.put("version", base.version());
        result.put("status", base.status().name());
        result.put("payload", base.payload());
        result.put("evidence", base.evidence());
        return result;
    }

    // ---- 다른 도메인 읽기 ----

    /** 요일별 판매 (SLOW_DAYS 목표의 근거, #258). 받지 못했으면 null, 받은 날이 없는 요일은 줄이 없다 */
    private List<CouponContextResponse.WeekdaySales> weekdaySales(Long storeId, LocalDate from, LocalDate to) {
        List<SalesWeekdaySales> rows = salesSummaryService.sumByWeekday(storeId, from, to);
        return rows == null ? null : rows.stream()
                .map(r -> new CouponContextResponse.WeekdaySales(CouponDayOfWeek.from(r.dayOfWeek()), r.orders(), r.salesAmount(),
                        r.days(), BigDecimal.valueOf(r.orders()).divide(BigDecimal.valueOf(r.days()), 2, RoundingMode.HALF_UP)))
                .toList();
    }

    /** 판매 중인 기본 메뉴 (삭제 · 판매 중지 · 옵션 제외, 품절은 포함) */
    private List<StoreMenu> storeMenus(Long memberId, Long storeId) {
        List<StoreMenu> result = new ArrayList<>();
        for (MenuResponse menu : menuService.getMenus(memberId, storeId)) {
            if (menu.menuType() != MenuType.MENU || menu.deletedAt() != null || menu.saleStatus() == MenuSaleStatus.INACTIVE) continue;
            result.add(new StoreMenu(menu.id(), menu.name(), menu.category(), menu.price()));
        }
        return result;
    }

    /**
     * 메뉴별 지금 원가 (레시피 · 단가가 다 있을 때만). 모르는 메뉴는 map 에 없다.
     * 메뉴 원가 일괄 조회(MenuCostService.getCosts, #225)로 한 번에 읽는다. 매장 권한도 거기서 한 번만 확인한다
     */
    private Map<Long, BigDecimal> costs(Long memberId, Long storeId, Collection<Long> menuIds) {
        Map<Long, BigDecimal> result = new HashMap<>();
        menuCostService.getCosts(memberId, storeId, menuIds, Instant.now()).forEach((menuId, cost) -> {
            if (cost.status() == MenuCostResponse.Status.COMPLETE) result.put(menuId, cost.cost());
        });
        return result;
    }

    /**
     * 재고 충돌 (STOCK_CONFLICT): 메뉴의 지금 레시피 재료 중 {@link #isStockConflict} 인 재료 이름 (이름 순).
     * 충돌이 없는 메뉴 · 레시피가 없는 메뉴는 map 에 없다. 사용 중지된 재료(재고 현황에 없음)는 보지 않는다.
     * 메뉴 1개당 사용량은 메뉴 도메인(RecipeService.baseUsageByMenu), 재료 상태는 재고 현황 목록과 같은 값(InventoryStockService.activeStockSummaries)
     */
    private Map<Long, List<String>> stockConflicts(Long storeId, Collection<Long> menuIds) {
        if (menuIds.isEmpty()) return Map.of();
        Map<Long, Map<Long, BigDecimal>> usage = recipeService.baseUsageByMenu(storeId, Instant.now());
        if (menuIds.stream().noneMatch(usage::containsKey)) return Map.of();   // 레시피가 있는 메뉴가 없으면 재고를 읽지 않는다
        Map<Long, InventoryStockSummaryResponse> stocks = new HashMap<>();
        stockSummaries(storeId).forEach(s -> stocks.put(s.itemId(), s));
        Map<Long, List<String>> result = new HashMap<>();
        for (Long menuId : menuIds) {
            List<String> names = usage.getOrDefault(menuId, Map.of()).keySet().stream()
                    .map(stocks::get)
                    .filter(s -> s != null && isStockConflict(s))
                    .map(InventoryStockSummaryResponse::name)
                    .sorted()
                    .toList();
            if (!names.isEmpty()) result.put(menuId, names);
        }
        return result;
    }

    /**
     * 재료 재고 현황을 새 읽기 전용 REPEATABLE_READ 트랜잭션에서 읽는다. 추정 재고와 입고 예정을 같은 시점으로 봐서,
     * 그 사이 확정된 입고를 두 번 세지 않는다 (PurchaseNeedService 와 같은 이유).
     * 부르는 쪽 트랜잭션에 합류하면 그 격리 수준(승인 · AI 작업 검증은 READ COMMITTED)을 따르므로 새로 연다.
     * 승인 트랜잭션 자체를 REPEATABLE_READ 로 바꾸지 않는다: 업무 키를 잠그기 전에 잡힌 스냅숏으로 잠근 뒤의 제안 상태를 보지 못한다
     */
    private List<InventoryStockSummaryResponse> stockSummaries(Long storeId) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.setReadOnly(true);
        return tx.execute(s -> inventoryStockService.activeStockSummaries(storeId));
    }

    /**
     * 재료 하나가 재고 충돌인지.
     * - 확인 필요(CHECK_NEEDED: 추정 재고 음수): 기록이 맞지 않아 입고 예정과 상관없이 충돌
     * - 부족(SHORTAGE): 추정 재고 + 입고 예정으로 다시 판정해도 부족일 때만 충돌 (발주 검토 기준 이하는 발주 주기마다 생겨,
     *   이미 발주한 재료로 쿠폰 승인을 막지 않는다). 입고 예정은 재고 현황 목록과 같은 값(도착 예정일이 지난 양도 들어 있다)
     * - 재고를 모르거나(NOT_INITIALIZED) 기준이 없는(NO_THRESHOLD) 재료는 부족한지 판단할 수 없어 충돌이 아니다
     */
    static boolean isStockConflict(InventoryStockSummaryResponse s) {
        if (s.status() == InventoryStockStatus.CHECK_NEEDED) return true;
        if (s.status() != InventoryStockStatus.SHORTAGE) return false;
        BigDecimal incoming = s.incomingQty() == null ? BigDecimal.ZERO : s.incomingQty();
        return InventoryStockStatus.of(s.estimatedQty().add(incoming), s.reorderPoint()) == InventoryStockStatus.SHORTAGE;
    }

    /** "우유" · "우유, 원두" · "우유, 원두, 시럽 외 2개" */
    private static String names(List<String> names) {
        String shown = String.join(", ", names.subList(0, Math.min(names.size(), STOCK_CONFLICT_NAMES)));
        return names.size() > STOCK_CONFLICT_NAMES ? shown + " 외 " + (names.size() - STOCK_CONFLICT_NAMES) + "개" : shown;
    }

    private static Map<Long, BigDecimal> prices(Collection<StoreMenu> menus) {
        Map<Long, BigDecimal> result = new HashMap<>();
        menus.forEach(m -> result.put(m.id(), won(m.price())));
        return result;
    }

    /** 기간 판매 수량을 앱 기본 메뉴별로 (메뉴 분석과 같은 기준: 지금 기본 메뉴 연결). 하루도 받지 못했으면 null */
    private Map<Long, Long> recentSales(Long storeId, SalesMenuSales sales) {
        if (sales.receivedDays() == 0) return null;
        Map<Long, Set<String>> codes = new HashMap<>();
        sales.menus().forEach(line -> codes.computeIfAbsent(line.integrationId(), k -> new HashSet<>()).add(line.posMenuCode()));
        Map<Long, Map<String, Long>> menuByCode = new HashMap<>();
        codes.forEach((integrationId, c) -> menuByCode.put(integrationId, menuService.resolveBaseMenus(storeId, integrationId, c)));
        Map<Long, Long> result = new HashMap<>();
        for (SalesMenuSales.Line line : sales.menus()) {
            Long menuId = menuByCode.getOrDefault(line.integrationId(), Map.of()).get(line.posMenuCode());
            if (menuId != null) result.merge(menuId, line.quantity(), Long::sum);
        }
        return result;
    }

    // ---- 승인 쿠폰 (coupon 표) ----

    /** 끝나지 않았고 POS 에서 돌거나 돌 쿠폰 (반영 대기 · 완료 · 확인 중) */
    private List<LiveCoupon> liveCoupons(Long storeId, LocalDate today, Map<Long, BigDecimal> prices) {
        return couponRepository.findByStoreIdAndValidToGreaterThanEqualOrderByValidFromAscIdAsc(storeId, today).stream()
                .filter(c -> c.isActive() && c.getPosSyncStatus().isLive())
                .map(c -> parse(c, prices))
                .toList();
    }

    /**
     * 이 달 예산 사용액 = 운영 시작일이 이 달인 승인 쿠폰의 최대 할인 부담 합계 (실제 사용 내역 수집 전 기준, #175).
     * 쿠폰은 시작한 달에 전액 잡는다 (지난달 시작해 이어지는 쿠폰은 지난달 예산). 하나라도 계산할 수 없으면 null
     */
    private BigDecimal usedIn(Long storeId, YearMonth month, Map<Long, BigDecimal> prices) {
        return usedIn(storeId, month, prices, null);
    }

    /** excludeCouponId: 세지 않을 쿠폰 (보내기 직전 재검증의 자기 자신). 없으면 null */
    private BigDecimal usedIn(Long storeId, YearMonth month, Map<Long, BigDecimal> prices, Long excludeCouponId) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Coupon c : couponRepository.findByStoreIdAndValidFromBetween(storeId, month.atDay(1), month.atEndOfMonth())) {
            if (!c.getPosSyncStatus().isLive() || c.getId().equals(excludeCouponId)) continue;
            BigDecimal burden = parse(c, prices).burden();
            if (burden == null) return null;
            sum = sum.add(burden);
        }
        return sum;
    }

    /**
     * conditions(JSON)를 해석한다. 지금 키(menuIds · daysOfWeek · timeRanges · discountType · discountValue · maxDiscountAmount)와
     * 예전 데모 키(menus 글자 · days 소문자 · hours [시작, 끝] · discount {type, value})를 모두 읽는다. JSON 이 객체가 아니면 모두 모름
     */
    private LiveCoupon parse(Coupon coupon, Map<Long, BigDecimal> prices) {
        JsonNode c = readConditions(coupon);

        List<Long> menuIds = null;   // 대상 불명
        if (c.path("menuIds").isArray()) {
            menuIds = new ArrayList<>();
            for (JsonNode id : c.path("menuIds")) {
                if (id.isIntegralNumber()) menuIds.add(id.asLong());
            }
            menuIds = List.copyOf(menuIds);
        }

        List<CouponDayOfWeek> days = new ArrayList<>();
        for (JsonNode day : c.has("daysOfWeek") ? c.path("daysOfWeek") : c.path("days")) {
            if (!day.isString()) continue;
            try {
                days.add(CouponDayOfWeek.valueOf(day.asString().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
                // 모르는 요일 값은 건너뛴다
            }
        }

        List<CouponTimeRange> times = new ArrayList<>();
        try {
            if (c.path("timeRanges").isArray()) {
                for (JsonNode t : c.path("timeRanges")) {
                    times.add(new CouponTimeRange(LocalTime.parse(t.path("start").asString()), LocalTime.parse(t.path("end").asString())));
                }
            } else if (c.path("hours").isArray() && c.path("hours").size() == 2) {
                times.add(new CouponTimeRange(LocalTime.parse(c.path("hours").get(0).asString()), LocalTime.parse(c.path("hours").get(1).asString())));
            }
        } catch (DateTimeParseException ignored) {
            times.clear();   // 시간 형식을 모르면 하루 종일로 본다 (충돌 판단은 보수적으로)
        }

        return new LiveCoupon(coupon, menuIds, List.copyOf(days), List.copyOf(times), burden(coupon, c, menuIds, prices));
    }

    /**
     * 최대 할인 부담. conditions.maxDiscountAmount(숫자 · 글자)가 있으면 그 값 (구현-2-8 승인부터 저장한다).
     * 없으면 1회 할인 × min(발행 수량, 사용 한도). 정률은 적용 메뉴 중 가장 비싼 메뉴 기준 (대상 불명이면 매장 메뉴 중).
     * 수량 제한이 없거나 · 할인을 모르거나 · 정률인데 가격을 모르면 null (계산 불가)
     */
    private static BigDecimal burden(Coupon coupon, JsonNode c, List<Long> menuIds, Map<Long, BigDecimal> prices) {
        BigDecimal stored = number(c.path("maxDiscountAmount"));
        if (stored != null) return won(stored);
        JsonNode discount = c.path("discount").isObject() ? c.path("discount") : c;
        String type = discount.path(discount == c ? "discountType" : "type").asString(null);
        BigDecimal value = number(discount.path(discount == c ? "discountValue" : "value"));
        Integer uses = uses(coupon.getIssueQty(), coupon.getUsageLimitQty());
        if (type == null || value == null || uses == null) return null;
        BigDecimal perUse;
        if ("AMOUNT".equals(type)) {
            perUse = won(value);
        } else if ("RATE".equals(type)) {
            BigDecimal maxPrice = (menuIds == null || menuIds.isEmpty() ? prices.values().stream() : menuIds.stream().map(prices::get))
                    .filter(java.util.Objects::nonNull).max(BigDecimal::compareTo).orElse(null);
            if (maxPrice == null) return null;
            perUse = maxPrice.multiply(value).divide(HUNDRED, 0, RoundingMode.FLOOR);
        } else {
            return null;
        }
        return perUse.multiply(BigDecimal.valueOf(uses));
    }

    private JsonNode readConditions(Coupon coupon) {
        try {
            JsonNode node = coupon.getConditions() == null ? null : jsonMapper.readTree(coupon.getConditions());
            return node != null && node.isObject() ? node : jsonMapper.createObjectNode();
        } catch (RuntimeException e) {
            log.warn("쿠폰 조건을 읽지 못함: couponId={}", coupon.getId());
            return jsonMapper.createObjectNode();
        }
    }

    /** JSON 숫자 또는 숫자 글자("15000") → BigDecimal. 아니면 null */
    private static BigDecimal number(JsonNode node) {
        if (node.isNumber()) return node.decimalValue();
        if (node.isString()) {
            try {
                return new BigDecimal(node.asString().trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
