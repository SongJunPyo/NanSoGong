package com.nansogong.service;

import com.nansogong.dto.MenuAnalysisResponse;
import com.nansogong.dto.SalesMenuFirstSale;
import com.nansogong.dto.SalesMenuSales;
import com.nansogong.exception.MenuAnalysisException;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuGroup;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuType;
import com.nansogong.model.PosMappingStatus;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.repository.MenuCategoryRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 인기 · 부진 메뉴 분석 (#116, 구현-4-4). 규칙: docs/rules/domain.md "메뉴 분석".
 * <ul>
 *   <li>판매는 매출 쪽 계약(SalesSummaryService.sumByPosMenu)으로 받는다. 판매 엔티티 · 저장소를 직접 쓰지 않는다</li>
 *   <li>POS 메뉴 코드를 지금 기본 메뉴 연결(MenuService.resolveBaseMenus)로 앱 메뉴에 묶는다 (매출 집계 11). 판매 줄의 menu_id 는 쓰지 않는다</li>
 *   <li>비교 기간은 바로 앞 같은 길이. 받지 못한 날을 0 으로 보지 않는다 (매출 집계 10). 증감률은 두 기간을 모두 받았을 때만 계산한다</li>
 *   <li>출시 직후(#311): 비교 기간 시작일이 첫 판매일 + 14일보다 앞이면 대상이 아니다. 판매 기록 첫 14일 안에 처음 팔린 메뉴는
 *       출시일인지 기록 시작 전부터 있던 메뉴인지 알 수 없어 출시 직후로 보지 않는다</li>
 *   <li>잘못된 기간은 MenuAnalysisException(code) → MenuAnalysisExceptionHandler 가 { code, message } 로 응답</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class MenuAnalysisService {

    static final int MAX_DAYS = 366;
    static final int TOP = 3;
    /** 첫 판매 후 이 일수 안의 판매가 비교 기간에 걸리면 출시 직후로 본다 (#311) */
    static final int LAUNCH_DAYS = 14;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final StoreService storeService;
    private final SalesSummaryService salesSummaryService;   // 매출은 service 로만 부른다
    private final MenuService menuService;
    private final MenuRepository menuRepository;
    private final PosMenuMappingRepository posMenuMappingRepository;
    private final MenuCategoryRepository categoryRepository;

    @Transactional(readOnly = true)
    public MenuAnalysisResponse analyze(Long memberId, Long storeId, LocalDate from, LocalDate to, String category, MenuGroup group) {
        storeService.checkOwner(memberId, storeId);
        if (from.isAfter(to)) {
            throw new MenuAnalysisException(HttpStatus.BAD_REQUEST, "INVALID_PERIOD", "시작일이 종료일보다 늦어요. 기간을 다시 골라 주세요");
        }
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        if (days > MAX_DAYS) {
            throw new MenuAnalysisException(HttpStatus.BAD_REQUEST, "PERIOD_TOO_LONG", "분석 기간은 " + MAX_DAYS + "일까지 고를 수 있어요");
        }
        LocalDate previousTo = from.minusDays(1);
        LocalDate previousFrom = from.minusDays(days);

        SalesMenuSales current = salesSummaryService.sumByPosMenu(storeId, from, to);
        SalesMenuSales previous = salesSummaryService.sumByPosMenu(storeId, previousFrom, previousTo);
        boolean hasCurrent = current.receivedDays() > 0;
        boolean hasPrevious = previous.receivedDays() > 0;
        boolean comparable = current.fullyReceived() && previous.fullyReceived();   // 증감률은 두 기간을 모두 받았을 때만

        // POS 코드 → 앱 기본 메뉴 (연동마다, 기준 · 비교 기간 코드와 첫 판매일을 아는 코드를 한 번에)
        List<SalesMenuFirstSale> firstSales = salesSummaryService.firstSoldByPosMenu(storeId);
        Map<Long, Set<String>> codesByIntegration = new HashMap<>();
        for (SalesMenuSales.Line line : concat(current.menus(), previous.menus())) {
            codesByIntegration.computeIfAbsent(line.integrationId(), k -> new HashSet<>()).add(line.posMenuCode());
        }
        firstSales.forEach(f -> codesByIntegration.computeIfAbsent(f.integrationId(), k -> new HashSet<>()).add(f.posMenuCode()));
        Map<Long, Map<String, Long>> menuByCode = new HashMap<>();
        codesByIntegration.forEach((integrationId, codes) ->
                menuByCode.put(integrationId, menuService.resolveBaseMenus(storeId, integrationId, codes)));

        Map<Long, Tally> now = tally(current.menus(), menuByCode);
        Map<Long, Tally> before = tally(previous.menus(), menuByCode);
        Map<Long, LocalDate> firstSold = firstSoldByMenu(firstSales, menuByCode);
        // 판매 기록 첫 14일 안의 첫 판매는 출시일로 보지 않는다 (기록 시작 전부터 있던 메뉴일 수 있다)
        LocalDate launchKnownFrom = current.receivedFrom() == null ? null : current.receivedFrom().plusDays(LAUNCH_DAYS);

        // 상위 분류(음료 · 푸드)는 등록한 카테고리 이름으로 거른다 (등록하지 않은 카테고리의 메뉴는 분류로 거르면 빠진다)
        Set<String> groupCategories = group == null ? null : categoryRepository.findByStoreIdAndGroup(storeId, group).stream()
                .map(c -> c.getName().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        Set<Integer> periodMonths = months(from, to);
        List<Menu> menus = menuRepository.findByStoreIdAndMenuTypeOrderByIdAsc(storeId, MenuType.MENU).stream()
                .filter(menu -> category == null || category.equalsIgnoreCase(menu.getCategory()))   // 카테고리 이름은 대소문자를 구분하지 않는다
                .filter(menu -> groupCategories == null
                        || menu.getCategory() != null && groupCategories.contains(menu.getCategory().toLowerCase(Locale.ROOT)))
                .filter(menu -> menu.isOperating()
                        || now.containsKey(menu.getId()) || before.containsKey(menu.getId()))   // 비활성 · 삭제 메뉴는 판매가 있을 때만
                .toList();

        BigDecimal totalRaw = hasCurrent
                ? menus.stream().map(menu -> now.getOrDefault(menu.getId(), Tally.ZERO).revenue).reduce(BigDecimal.ZERO, BigDecimal::add)
                : null;
        Long totalQuantity = hasCurrent ? menus.stream().mapToLong(menu -> now.getOrDefault(menu.getId(), Tally.ZERO).quantity).sum() : null;

        List<MenuAnalysisResponse.Row> rows = new ArrayList<>();
        List<Menu> sorted = menus.stream().sorted(Comparator
                        .comparingLong((Menu menu) -> -now.getOrDefault(menu.getId(), Tally.ZERO).quantity)
                        .thenComparing((Menu menu) -> now.getOrDefault(menu.getId(), Tally.ZERO).revenue, Comparator.reverseOrder())
                        .thenComparing(Menu::getId))
                .toList();
        Integer rank = null;
        long lastQuantity = -1;
        for (int i = 0; i < sorted.size(); i++) {
            Menu menu = sorted.get(i);
            Tally t = now.getOrDefault(menu.getId(), Tally.ZERO);
            Tally b = before.getOrDefault(menu.getId(), Tally.ZERO);
            if (hasCurrent && t.quantity != lastQuantity) {
                rank = i + 1;                                   // 판매량이 같으면 같은 순위 (1, 1, 3)
                lastQuantity = t.quantity;
            }
            Long quantity = hasCurrent ? t.quantity : null;
            Long previousQuantity = hasPrevious ? b.quantity : null;
            LocalDate first = firstSold.get(menu.getId());
            boolean recentlyLaunched = first != null && launchKnownFrom != null && !first.isBefore(launchKnownFrom)
                    && previousFrom.isBefore(first.plusDays(LAUNCH_DAYS));
            String reason = menu.isDeleted() ? "DELETED"
                    : menu.getSaleStatus() == MenuSaleStatus.INACTIVE ? "NOT_ON_SALE"
                    : !periodMonths.stream().allMatch(menu::isInSeason) ? "OFF_SEASON"
                    : !current.fullyReceived() || !previous.fullyReceived() ? "NOT_RECEIVED"
                    : recentlyLaunched ? "RECENTLY_LAUNCHED"
                    : b.quantity == 0 ? "NO_PREVIOUS_SALES"
                    : null;
            rows.add(new MenuAnalysisResponse.Row(hasCurrent ? rank : null, menu.getId(), menu.getName(), menu.getCategory(),
                    menu.getSaleStatus(), quantity, hasCurrent ? won(t.revenue) : null, previousQuantity,
                    comparable ? rate(t.quantity - b.quantity, b.quantity) : null,
                    totalRaw == null ? null : rate(t.revenue, totalRaw),
                    reason == null, reason, first));
        }

        List<MenuAnalysisResponse.Row> eligible = rows.stream().filter(MenuAnalysisResponse.Row::eligible).toList();
        List<MenuAnalysisResponse.Row> popular = eligible.stream()
                .filter(row -> row.quantity() != null && row.quantity() > 0)
                .limit(TOP)
                .toList();   // rows 가 이미 판매량 순
        List<MenuAnalysisResponse.Row> poor = eligible.stream()
                .filter(row -> row.changeRate() != null && row.changeRate().signum() < 0)
                .sorted(Comparator.comparing(MenuAnalysisResponse.Row::changeRate).thenComparing(MenuAnalysisResponse.Row::menuId))
                .limit(TOP)
                .toList();

        List<MenuAnalysisResponse.Unlinked> unlinked = category != null || group != null ? List.of() : unlinked(current.menus(), menuByCode);
        return new MenuAnalysisResponse(from, to, previousFrom, previousTo, current.receivedFrom(), current.syncedUntil(),
                current.fullyReceived(), previous.fullyReceived(), totalQuantity, totalRaw == null ? null : won(totalRaw),
                rows, popular, poor, unlinked);
    }

    /** 기간에 걸친 달 (1~12). 시즌 메뉴는 이 달이 모두 판매 기간 안일 때만 인기 · 부진 대상이다 */
    private static Set<Integer> months(LocalDate from, LocalDate to) {
        Set<Integer> result = new HashSet<>();
        for (LocalDate d = from.withDayOfMonth(1); !d.isAfter(to); d = d.plusMonths(1)) {
            result.add(d.getMonthValue());
        }
        return result;
    }

    /** 앱 메뉴별 합 (같은 메뉴에 연결된 코드가 여럿이면 더한다). 연결 안 된 코드는 빠진다 */
    private static Map<Long, Tally> tally(List<SalesMenuSales.Line> lines, Map<Long, Map<String, Long>> menuByCode) {
        Map<Long, Tally> result = new HashMap<>();
        for (SalesMenuSales.Line line : lines) {
            Long menuId = menuByCode.getOrDefault(line.integrationId(), Map.of()).get(line.posMenuCode());
            if (menuId != null) {
                result.merge(menuId, new Tally(line.quantity(), line.salesAmount()), Tally::plus);
            }
        }
        return result;
    }

    /** 앱 메뉴별 첫 판매일 = 지금 연결된 코드들의 첫 판매일 중 가장 이른 날. 연결 안 된 코드는 빠진다 */
    private static Map<Long, LocalDate> firstSoldByMenu(List<SalesMenuFirstSale> firstSales, Map<Long, Map<String, Long>> menuByCode) {
        Map<Long, LocalDate> result = new HashMap<>();
        for (SalesMenuFirstSale f : firstSales) {
            Long menuId = menuByCode.getOrDefault(f.integrationId(), Map.of()).get(f.posMenuCode());
            if (menuId != null) {
                result.merge(menuId, f.firstSoldDate(), (a, b) -> a.isBefore(b) ? a : b);
            }
        }
        return result;
    }

    /** 연결 안 된 코드: 기본 메뉴 행이 EXCLUDED 면 제외, 그 밖(행 없음 · UNMAPPED)은 미연결. 판매량 순 */
    private List<MenuAnalysisResponse.Unlinked> unlinked(List<SalesMenuSales.Line> lines, Map<Long, Map<String, Long>> menuByCode) {
        Map<Long, List<SalesMenuSales.Line>> byIntegration = lines.stream()
                .filter(line -> !menuByCode.getOrDefault(line.integrationId(), Map.of()).containsKey(line.posMenuCode()))
                .collect(Collectors.groupingBy(SalesMenuSales.Line::integrationId, LinkedHashMap::new, Collectors.toList()));
        List<MenuAnalysisResponse.Unlinked> result = new ArrayList<>();
        byIntegration.forEach((integrationId, group) -> {
            Set<String> excluded = posMenuMappingRepository
                    .findByIntegrationIdAndPosOptionCodeAndPosMenuCodeIn(integrationId, "",
                            group.stream().map(SalesMenuSales.Line::posMenuCode).toList()).stream()
                    .filter(m -> m.getStatus() == PosMappingStatus.EXCLUDED)
                    .map(PosMenuMapping::getPosMenuCode)
                    .collect(Collectors.toSet());
            group.forEach(line -> result.add(new MenuAnalysisResponse.Unlinked(integrationId, line.posMenuCode(), line.posName(),
                    excluded.contains(line.posMenuCode()) ? PosMappingStatus.EXCLUDED : PosMappingStatus.UNMAPPED,
                    line.quantity(), won(line.salesAmount()))));
        });
        result.sort(Comparator.comparingLong((MenuAnalysisResponse.Unlinked u) -> -u.quantity())
                .thenComparing(MenuAnalysisResponse.Unlinked::posMenuCode));
        return result;
    }

    private record Tally(long quantity, BigDecimal revenue) {
        static final Tally ZERO = new Tally(0, BigDecimal.ZERO);

        Tally plus(Tally other) {
            return new Tally(quantity + other.quantity, revenue.add(other.revenue));
        }
    }

    private static List<SalesMenuSales.Line> concat(List<SalesMenuSales.Line> a, List<SalesMenuSales.Line> b) {
        List<SalesMenuSales.Line> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    /** part ÷ whole × 100, 소수 첫째 자리. whole 이 0 이면 null */
    private static BigDecimal rate(long part, long whole) {
        return whole == 0 ? null : rate(BigDecimal.valueOf(part), BigDecimal.valueOf(whole));
    }

    private static BigDecimal rate(BigDecimal part, BigDecimal whole) {
        return whole.signum() == 0 ? null : part.multiply(HUNDRED).divide(whole, 1, RoundingMode.HALF_UP);
    }

    /** 원 단위 반올림 (.5 는 올림, 매출 집계 2) */
    private static BigDecimal won(BigDecimal value) {
        return value.setScale(0, RoundingMode.HALF_UP);
    }
}
