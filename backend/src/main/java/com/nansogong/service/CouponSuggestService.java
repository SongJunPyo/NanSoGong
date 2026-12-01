package com.nansogong.service;

import com.nansogong.dto.CouponConditionRequest;
import com.nansogong.dto.CouponContextResponse;
import com.nansogong.dto.CouponIssue;
import com.nansogong.dto.CouponSettingsResponse;
import com.nansogong.dto.CouponTimeRange;
import com.nansogong.dto.CouponValidateResponse;
import com.nansogong.dto.MenuCostResponse;
import com.nansogong.dto.MenuResponse;
import com.nansogong.dto.SalesMenuSales;
import com.nansogong.model.Coupon;
import com.nansogong.model.CouponDayOfWeek;
import com.nansogong.model.CouponDiscountType;
import com.nansogong.model.CouponIssueCode;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuType;
import com.nansogong.repository.CouponRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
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
 *   <li>모르는 값(원가 · 판매 · 예산)은 0 이 아니라 null. 원가를 모르면 COST_UNKNOWN 으로 실패시키고 임의 값으로 채우지 않는다</li>
 *   <li>다른 도메인은 service 로만 읽는다: 메뉴 목록 · 원가(메뉴), 판매(매출), 운영 설정(쿠폰 ← 매장)</li>
 *   <li>매장 · 사장님은 부르는 쪽(AgentJobService)이 ai_job 행에서 정해 넘긴다</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class CouponSuggestService {

    /** 최근 판매를 세는 날 수 (어제까지) */
    static final int SALES_DAYS = 28;
    /** 할인 뒤 마진율이 이보다 낮으면 LOW_MARGIN (%). 첫 버전은 코드 상수 (#175 리뷰) */
    static final BigDecimal MIN_MARGIN_RATE = new BigDecimal("30");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal MAX_RATE = BigDecimal.valueOf(99);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final CouponSettingsService couponSettingsService;
    private final CouponRepository couponRepository;
    private final MenuService menuService;                   // 메뉴는 service 로만 부른다
    private final MenuCostService menuCostService;
    private final SalesSummaryService salesSummaryService;   // 매출은 service 로만 부른다

    /** 판매 중인 기본 메뉴 + 현재 원가 */
    private record StoreMenu(Long id, String name, String category, BigDecimal price, BigDecimal unitCost) {}

    @Transactional(readOnly = true)
    public CouponContextResponse context(Long memberId, Long storeId) {
        LocalDate today = LocalDate.now(KST);
        CouponSettingsResponse settings = couponSettingsService.forStore(storeId);
        List<StoreMenu> menus = storeMenus(memberId, storeId);

        LocalDate salesFrom = today.minusDays(SALES_DAYS);
        LocalDate salesTo = today.minusDays(1);
        Map<Long, Long> sold = recentSales(storeId, salesFrom, salesTo);

        YearMonth month = YearMonth.from(today);
        BigDecimal used = settings.monthlyBudget() == null ? null : usedIn(storeId, month);
        CouponContextResponse.Budget budget = new CouponContextResponse.Budget(month, used,
                used == null ? null : won(settings.monthlyBudget().subtract(used)));

        List<CouponIssue> issues = new ArrayList<>();
        if (!settings.configured() || settings.goal() == null || settings.monthlyBudget() == null) {
            issues.add(new CouponIssue(CouponIssueCode.NO_COUPON_SETTINGS, null,
                    "프로모션 운영 설정에서 목표와 월 예산을 저장해 주세요"));
        }
        Set<Long> excluded = new HashSet<>(settings.excludedMenuIds());
        if (menus.stream().filter(m -> !excluded.contains(m.id())).noneMatch(m -> m.unitCost() != null)) {
            issues.add(new CouponIssue(CouponIssueCode.COST_UNKNOWN, null,
                    "원가가 확인된 메뉴가 없어요. 메뉴 레시피와 재료 단가를 등록해 주세요"));
        }
        if (sold == null) {
            issues.add(new CouponIssue(CouponIssueCode.NO_SALES_DATA, null,
                    "최근 " + SALES_DAYS + "일 판매 기록을 받지 못했어요. POS 연동을 확인해 주세요"));
        }

        return new CouponContextResponse(
                settings,
                new CouponContextResponse.SalesPeriod(salesFrom, salesTo),
                menus.stream().map(m -> new CouponContextResponse.Menu(m.id(), m.name(), m.category(), m.price(), m.unitCost(),
                        sold == null ? null : sold.getOrDefault(m.id(), 0L))).toList(),
                liveCoupons(storeId, today).stream().map(c -> new CouponContextResponse.ActiveCoupon(c.getId(), c.getName(),
                        c.getValidFrom(), c.getValidTo(), menuIdsOf(c), daysOf(c))).toList(),
                budget,
                new CouponContextResponse.Precheck(issues.isEmpty(), List.copyOf(issues)),
                null);   // 재생성(baseSuggestion)은 구현-2-7 에서 작업 입력과 함께 채운다
    }

    /** 조건 후보를 계산 · 검증한다. 저장하지 않는다 */
    @Transactional(readOnly = true)
    public CouponValidateResponse validate(Long memberId, Long storeId, CouponConditionRequest request) {
        checkShape(request);
        LocalDate today = LocalDate.now(KST);
        CouponSettingsResponse settings = couponSettingsService.forStore(storeId);
        Map<Long, StoreMenu> menus = new LinkedHashMap<>();
        storeMenus(memberId, storeId).forEach(m -> menus.put(m.id(), m));
        Set<Long> excluded = new HashSet<>(settings.excludedMenuIds());

        List<CouponIssue> issues = new ArrayList<>();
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
            maxPerUse = maxPerUse.max(discount);
            BigDecimal couponPrice = price.subtract(discount);
            if (couponPrice.signum() <= 0) {
                couponPrice = null;
                issues.add(new CouponIssue(CouponIssueCode.DISCOUNT_EXCEEDS_PRICE, menuId, menu.name() + "은(는) 할인액이 판매가와 같거나 커요"));
            }
            BigDecimal cost = menu.unitCost();
            if (cost == null) {
                issues.add(new CouponIssue(CouponIssueCode.COST_UNKNOWN, menuId, menu.name() + "은(는) 원가를 몰라서 손익을 계산할 수 없어요"));
            }
            BigDecimal margin = couponPrice == null || cost == null ? null : marginRate(couponPrice, cost);
            if (margin != null && margin.compareTo(MIN_MARGIN_RATE) < 0) {
                issues.add(new CouponIssue(CouponIssueCode.LOW_MARGIN, menuId,
                        menu.name() + "은(는) 할인하면 마진율이 " + margin.toPlainString() + "%라 기준(" + MIN_MARGIN_RATE + "%)보다 낮아요"));
            }
            calcs.add(new CouponValidateResponse.MenuCalc(menuId, price, discount, couponPrice, cost, margin));
        }

        if (!settings.excludedHours().isEmpty() && overlapsExcludedHours(request.timeRanges(), settings.excludedHours())) {
            issues.add(new CouponIssue(CouponIssueCode.EXCLUDED_TIME, null, "쿠폰을 쓰지 않기로 한 시간대와 겹쳐요"));
        }

        int uses = request.usageLimitQty() == null ? request.issueQty() : Math.min(request.issueQty(), request.usageLimitQty());
        BigDecimal maxDiscount = maxPerUse.multiply(BigDecimal.valueOf(uses));

        BigDecimal remainingAfter = null;
        if (settings.monthlyBudget() != null) {
            YearMonth month = YearMonth.from(request.validFrom());
            remainingAfter = won(settings.monthlyBudget().subtract(usedIn(storeId, month)).subtract(maxDiscount));
            if (remainingAfter.signum() < 0) {
                issues.add(new CouponIssue(CouponIssueCode.OVER_BUDGET, null, "최대 할인 부담이 운영 시작 달의 남은 예산을 넘어요"));
            }
        }

        for (Coupon coupon : liveCoupons(storeId, today)) {
            boolean datesOverlap = !coupon.getValidFrom().isAfter(request.validTo()) && !coupon.getValidTo().isBefore(request.validFrom());
            if (!datesOverlap) continue;
            List<Long> couponMenus = menuIdsOf(coupon);   // 빈 목록 = 매장 전체 메뉴
            Long hit = request.menuIds().stream().filter(id -> couponMenus.isEmpty() || couponMenus.contains(id)).findFirst().orElse(null);
            if (hit != null) {
                issues.add(new CouponIssue(CouponIssueCode.PERIOD_CONFLICT, couponMenus.isEmpty() ? null : hit,
                        "'" + coupon.getName() + "' 쿠폰(" + coupon.getValidFrom() + " ~ " + coupon.getValidTo() + ")과 기간이 겹쳐요"));
            }
        }

        return new CouponValidateResponse(issues.isEmpty(), List.copyOf(issues),
                new CouponValidateResponse.Calculated(List.copyOf(calcs), won(maxDiscount), remainingAfter));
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

    /** 쿠폰을 쓰는 시간대(빈 목록 = 하루 종일)가 제외 시간대와 겹치는지. 끝 시각은 포함하지 않는다 */
    static boolean overlapsExcludedHours(List<CouponTimeRange> ranges, List<CouponTimeRange> excludedHours) {
        List<CouponTimeRange> use = ranges.isEmpty() ? List.of(new CouponTimeRange(LocalTime.MIN, LocalTime.MAX)) : ranges;
        for (CouponTimeRange r : use) {
            for (CouponTimeRange x : excludedHours) {
                if (r.start().isBefore(x.end()) && x.start().isBefore(r.end())) return true;
            }
        }
        return false;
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

    // ---- 다른 도메인 · 쿠폰 표 읽기 ----

    /** 판매 중인 기본 메뉴(삭제 · 판매 중지 제외, 품절은 포함) + 지금 원가 (레시피 · 단가가 다 있어야 값이 있다) */
    private List<StoreMenu> storeMenus(Long memberId, Long storeId) {
        Instant now = Instant.now();
        List<StoreMenu> result = new ArrayList<>();
        for (MenuResponse menu : menuService.getMenus(memberId, storeId)) {
            if (menu.menuType() != MenuType.MENU || menu.deletedAt() != null || menu.saleStatus() == MenuSaleStatus.INACTIVE) continue;
            MenuCostResponse cost = menuCostService.getCost(memberId, storeId, menu.id(), now);
            result.add(new StoreMenu(menu.id(), menu.name(), menu.category(), menu.price(),
                    cost.status() == MenuCostResponse.Status.COMPLETE ? cost.cost() : null));
        }
        return result;
    }

    /** 기간 판매 수량을 앱 기본 메뉴별로 (메뉴 분석과 같은 기준: 지금 기본 메뉴 연결). 하루도 받지 못했으면 null */
    private Map<Long, Long> recentSales(Long storeId, LocalDate from, LocalDate to) {
        SalesMenuSales sales = salesSummaryService.sumByPosMenu(storeId, from, to);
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

    /** 끝나지 않았고 POS 에서 돌거나 돌 쿠폰 (반영 대기 · 완료 · 확인 중) */
    private List<Coupon> liveCoupons(Long storeId, LocalDate today) {
        return couponRepository.findByStoreIdAndValidToGreaterThanEqualOrderByValidFromAscIdAsc(storeId, today).stream()
                .filter(c -> c.getPosSyncStatus().isLive())
                .toList();
    }

    /** 이 달 예산 사용액 = 운영 시작일이 이 달인 승인 쿠폰의 최대 할인 부담 합계 (실제 사용 내역 수집 전 기준, #175) */
    private BigDecimal usedIn(Long storeId, YearMonth month) {
        return couponRepository.findByStoreIdAndValidFromBetween(storeId, month.atDay(1), month.atEndOfMonth()).stream()
                .filter(c -> c.getPosSyncStatus().isLive())
                .map(CouponSuggestService::committedDiscount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * 승인 쿠폰 하나의 최대 할인 부담. conditions.maxDiscountAmount 가 있으면 그 값 (구현-2-8 승인부터 저장한다).
     * 없으면(예전 데모 값) 정액 할인 × min(발행 수량, 사용 한도). 정률이라 판매가를 모르면 0 으로 본다
     */
    static BigDecimal committedDiscount(Coupon coupon) {
        Map<String, Object> c = coupon.getConditions() == null ? Map.of() : coupon.getConditions();
        if (c.get("maxDiscountAmount") instanceof Number n) return new BigDecimal(n.toString());
        Object type = c.get("discountType");
        Object value = c.get("discountValue");
        if (c.get("discount") instanceof Map<?, ?> d) {          // 데모 데이터 모양 {"discount": {"type", "value"}}
            type = d.get("type");
            value = d.get("value");
        }
        BigDecimal perUse = "AMOUNT".equals(type) ? number(value) : null;
        Integer uses = coupon.getIssueQty() == null ? coupon.getUsageLimitQty()
                : coupon.getUsageLimitQty() == null ? coupon.getIssueQty() : Math.min(coupon.getIssueQty(), coupon.getUsageLimitQty());
        if (perUse == null || uses == null) return BigDecimal.ZERO;
        return perUse.multiply(BigDecimal.valueOf(uses));
    }

    /** 적용 메뉴. conditions.menuIds 가 없으면(예: 데모 "음료 전체") 빈 목록 = 매장 전체 메뉴로 본다 */
    static List<Long> menuIdsOf(Coupon coupon) {
        List<Long> result = new ArrayList<>();
        if (coupon.getConditions() != null && coupon.getConditions().get("menuIds") instanceof List<?> list) {
            for (Object id : list) {
                if (id instanceof Number n) result.add(n.longValue());
            }
        }
        return List.copyOf(result);
    }

    /** 요일. conditions.daysOfWeek(MON) 또는 예전 데모 값 days(mon). 없으면 빈 목록 = 매일 */
    static List<CouponDayOfWeek> daysOf(Coupon coupon) {
        Map<String, Object> c = coupon.getConditions() == null ? Map.of() : coupon.getConditions();
        Object raw = c.containsKey("daysOfWeek") ? c.get("daysOfWeek") : c.get("days");
        List<CouponDayOfWeek> result = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object day : list) {
                if (day instanceof String s) {
                    try {
                        result.add(CouponDayOfWeek.valueOf(s.toUpperCase(Locale.ROOT)));
                    } catch (IllegalArgumentException ignored) {
                        // 모르는 요일 값은 건너뛴다
                    }
                }
            }
        }
        return List.copyOf(result);
    }

    private static BigDecimal number(Object value) {
        if (value instanceof Number n) return new BigDecimal(n.toString());
        if (value instanceof String s) {
            try {
                return new BigDecimal(s);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
