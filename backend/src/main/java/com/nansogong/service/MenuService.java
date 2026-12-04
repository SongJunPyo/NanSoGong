package com.nansogong.service;

import com.nansogong.dto.MenuCategoryRequest;
import com.nansogong.dto.MenuCategoryResponse;
import com.nansogong.dto.MenuForecastTarget;
import com.nansogong.dto.MenuOptionRequest;
import com.nansogong.dto.MenuOptionResponse;
import com.nansogong.dto.MenuPosCandidate;
import com.nansogong.dto.MenuPosTarget;
import com.nansogong.dto.MenuSimilarQuery;
import com.nansogong.dto.MenuRequest;
import com.nansogong.dto.MenuResponse;
import com.nansogong.dto.ResolvedMenu;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuCategory;
import com.nansogong.model.MenuPriceHistory;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuSize;
import com.nansogong.model.MenuSource;
import com.nansogong.model.MenuTemperature;
import com.nansogong.model.MenuType;
import com.nansogong.model.PosMappingStatus;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.model.RecipeItem;
import com.nansogong.repository.MenuCategoryRepository;
import com.nansogong.repository.MenuPriceHistoryRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.RecipeItemRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 메뉴 · 옵션. 모든 메서드는 맨 앞에서 checkOwner 로 내 매장인지 확인한다.
 * TODO: 공용 BusinessException 이 생기면 ResponseStatusException 을 업무 예외로 바꾼다.
 */
@Service
@RequiredArgsConstructor
public class MenuService {

    private final StoreService storeService;
    private final MenuRepository menuRepository;
    private final PosMenuMappingRepository posMenuMappingRepository;
    private final RecipeItemRepository recipeItemRepository;
    private final MenuCategoryRepository categoryRepository;
    private final MenuPriceHistoryRepository priceHistoryRepository;
    private final JsonMapper jsonMapper;

    /** 메뉴 목록: 기본 메뉴(삭제된 것 포함) + 각 메뉴의 옵션 + POS 연결 여부 + 가격 변경 기록 + 레시피 유무 (쿼리 5번) */
    @Transactional(readOnly = true)
    public List<MenuResponse> getMenus(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);

        List<Menu> menus = menuRepository.findByStoreIdAndMenuTypeOrderByIdAsc(storeId, MenuType.MENU);
        Map<Long, List<Menu>> optionsByParent = menuRepository.findByStoreIdAndMenuTypeOrderByIdAsc(storeId, MenuType.OPTION)
                .stream()
                .collect(Collectors.groupingBy(Menu::getParentMenuId));
        Set<Long> connected = connectedMenuIds(storeId);
        Map<Long, List<MenuResponse.PriceChange>> history = priceHistory(menus.stream().map(Menu::getId).toList());
        Set<Long> withRecipe = recipeItemRepository.findByStoreIdAndValidToIsNull(storeId).stream()
                .map(RecipeItem::getMenuId)
                .collect(Collectors.toSet());

        return menus.stream()
                .map(menu -> toResponse(menu, optionsByParent.getOrDefault(menu.getId(), List.of()), connected,
                        history.getOrDefault(menu.getId(), List.of()), withRecipe.contains(menu.getId())))
                .toList();
    }

    /** 메뉴 하나 */
    @Transactional(readOnly = true)
    public MenuResponse getMenu(Long memberId, Long storeId, Long menuId) {
        storeService.checkOwner(memberId, storeId);
        return getMenuResponse(storeId, findMenu(storeId, menuId));
    }

    /** 메뉴 등록 (사장님이 직접 등록). 시즌 · 사이즈 · 온도 검사는 수정과 같다 */
    @Transactional
    public MenuResponse createMenu(Long memberId, Long storeId, MenuRequest request) {
        return createMenu(memberId, storeId, request, MenuSource.MANUAL);
    }

    /** 만든 경로를 정해 등록한다 (AI 신메뉴 추천으로 추가하면 AI_SUGGESTED, #133) */
    @Transactional
    public MenuResponse createMenu(Long memberId, Long storeId, MenuRequest request, MenuSource source) {
        storeService.checkOwner(memberId, storeId);
        String category = blankToNull(request.category());
        checkSeason(storeId, category, request);
        Menu menu = Menu.create(storeId, request.name().strip(), category, request.price(), source);
        menu.update(menu.getName(), category, request.price(), blankToNull(request.spec()));
        applyDetails(menu, request);
        menuRepository.save(menu);
        return MenuResponse.from(menu, false, false, List.of(), List.of());
    }

    /**
     * 메뉴 수정 (통째로). 옵션은 판매가 0원이 될 수 있어서 updateOption 으로만 고친다. 삭제된 메뉴는 먼저 복구해야 한다 (409).
     * 판매가가 바뀌면 가격 변경 기록을 남긴다.
     */
    @Transactional
    public MenuResponse updateMenu(Long memberId, Long storeId, Long menuId, MenuRequest request) {
        storeService.checkOwner(memberId, storeId);
        Menu menu = findMenu(storeId, menuId);
        if (menu.isOption()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "옵션은 옵션 수정으로 바꿔 주세요");
        }
        checkNotDeleted(menu);
        String category = blankToNull(request.category());
        checkSeason(storeId, category, request);
        if (menu.getPrice().compareTo(request.price()) != 0) {
            priceHistoryRepository.save(MenuPriceHistory.create(storeId, menu.getId(), menu.getPrice(), request.price()));
        }
        menu.update(request.name().strip(), category, request.price(), blankToNull(request.spec()));   // @Transactional 이 끝날 때 자동 저장
        applyDetails(menu, request);
        return getMenuResponse(storeId, menu);
    }

    /** 판매 상태 변경. 기본 메뉴 · 옵션 모두. 삭제된 메뉴(또는 그 옵션)는 409 */
    @Transactional
    public MenuResponse changeSaleStatus(Long memberId, Long storeId, Long menuId, MenuSaleStatus saleStatus) {
        storeService.checkOwner(memberId, storeId);
        Menu menu = findMenu(storeId, menuId);
        checkNotDeleted(menu.isOption() ? findMenu(storeId, menu.getParentMenuId()) : menu);
        menu.changeSaleStatus(saleStatus);
        return getMenuResponse(storeId, menu);
    }

    /**
     * 기본 메뉴 삭제: 행은 남기고 삭제 시각만 적는다 (지난 판매 · 레시피 · POS 연결은 그대로). 이미 삭제됐으면 그대로 둔다.
     * 옵션은 지우지 않고 판매 상태를 INACTIVE 로 바꾼다 (400).
     */
    @Transactional
    public void deleteMenu(Long memberId, Long storeId, Long menuId) {
        storeService.checkOwner(memberId, storeId);
        Menu menu = findMenu(storeId, menuId);
        if (menu.isOption()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "옵션은 삭제 대신 판매 중지로 바꿔 주세요");
        }
        menu.delete(Instant.now());
    }

    /** 삭제한 기본 메뉴 복구. 판매 상태는 삭제 전 그대로다. 삭제되지 않았으면 그대로 돌려준다 */
    @Transactional
    public MenuResponse restoreMenu(Long memberId, Long storeId, Long menuId) {
        storeService.checkOwner(memberId, storeId);
        Menu menu = findMenu(storeId, menuId);
        if (menu.isOption()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "옵션은 복구할 수 없어요. 판매 상태를 바꿔 주세요");
        }
        menu.restore();
        return getMenuResponse(storeId, menu);
    }

    /** 옵션 등록. 부모는 같은 매장의 삭제되지 않은 기본 메뉴만 (옵션에 옵션을 붙일 수 없다) */
    @Transactional
    public MenuOptionResponse createOption(Long memberId, Long storeId, Long parentMenuId, MenuOptionRequest request) {
        storeService.checkOwner(memberId, storeId);
        Menu parent = findMenu(storeId, parentMenuId);
        if (parent.isOption()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "옵션에는 옵션을 붙일 수 없습니다");
        }
        checkNotDeleted(parent);
        Menu option = Menu.createOption(storeId, parent.getId(), request.name().strip(), request.price(), MenuSource.MANUAL);
        menuRepository.save(option);
        return MenuOptionResponse.from(option, false);
    }

    /** 옵션 이름 · 가격 수정 (0원 가능). 경로의 기본 메뉴에 붙은 옵션이 아니면 404, 기본 메뉴가 삭제됐으면 409 */
    @Transactional
    public MenuOptionResponse updateOption(Long memberId, Long storeId, Long parentMenuId, Long optionId, MenuOptionRequest request) {
        storeService.checkOwner(memberId, storeId);
        Menu option = menuRepository.findByIdAndStoreId(optionId, storeId)
                .filter(m -> m.isOption() && m.getParentMenuId().equals(parentMenuId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "옵션을 찾을 수 없습니다"));
        checkNotDeleted(findMenu(storeId, parentMenuId));
        option.updateOption(request.name().strip(), request.price());   // @Transactional 이 끝날 때 자동 저장
        return MenuOptionResponse.from(option, connectedMenuIds(storeId).contains(option.getId()));
    }

    /**
     * 카테고리 목록: 등록한 카테고리(등록 순) 뒤에, 등록하지 않았지만 기본 메뉴가 쓰는 이름을 이름 순으로 붙인다 (id · group 이 null).
     */
    @Transactional(readOnly = true)
    public List<MenuCategoryResponse> getCategories(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        List<MenuCategory> registered = categoryRepository.findByStoreIdOrderByIdAsc(storeId);
        Set<String> known = registered.stream().map(c -> c.getName().toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        List<MenuCategoryResponse> result = new ArrayList<>(registered.stream().map(MenuCategoryResponse::from).toList());
        menuRepository.findByStoreIdAndMenuTypeOrderByIdAsc(storeId, MenuType.MENU).stream()
                .map(Menu::getCategory)
                .filter(Objects::nonNull)
                .filter(name -> !known.contains(name.toLowerCase(Locale.ROOT)))
                .distinct()
                .sorted()
                .forEach(name -> result.add(MenuCategoryResponse.unregistered(name)));
        return result;
    }

    /**
     * 카테고리 등록. 같은 이름(대소문자 무시)이 이미 있으면 409. '전체' 는 400.
     * 메뉴가 이미 쓰고 있던 이름(등록 전)도 등록할 수 있다: 그 메뉴들이 이 분류를 따른다.
     */
    @Transactional
    public MenuCategoryResponse createCategory(Long memberId, Long storeId, MenuCategoryRequest request) {
        storeService.checkOwner(memberId, storeId);
        String name = request.name().strip();
        if (name.isEmpty() || name.equals("전체")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "카테고리는 '전체'를 제외한 1~20자 이름으로 입력해 주세요");
        }
        if (categoryRepository.findByStoreIdAndNameIgnoreCase(storeId, name).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 등록된 카테고리예요");
        }
        try {
            MenuCategory category = categoryRepository.saveAndFlush(
                    MenuCategory.create(storeId, name, request.group(), Boolean.TRUE.equals(request.seasonal())));
            return MenuCategoryResponse.from(category);
        } catch (DataIntegrityViolationException e) {   // 같은 이름을 동시에 등록하면 유일 인덱스가 막는다
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 등록된 카테고리예요");
        }
    }

    /**
     * POS 코드 → 앱 메뉴 번호 (docs/rules/domain.md 도메인 사이 메서드 계약, 준표 판매 저장 · 재고 차감에서 부른다).
     * 화면에서 부르는 API 가 아니라 서버 안에서 부르는 함수라 checkOwner 를 하지 않는다.
     * 옵션 연결은 (메뉴 코드, 옵션 코드) 묶음으로 찾는다: 같은 O101(샷 추가)이라도 메뉴마다 다른 옵션 행이다.
     * 연결은 POS 연동마다 따로 있다 (#66): 한 매장에 POS 연동이 둘이면 같은 코드가 연동마다 다른 메뉴일 수 있다.
     *
     * @param integrationId 판매를 받은 POS 연동. 이 매장의 POS 연동인지는 부르는 쪽이 IntegrationService.checkPosIntegration 으로 확인한다
     * @param optionCodes   메뉴 1개에 붙은 POS 옵션 코드들 (없으면 빈 목록)
     */
    @Transactional(readOnly = true)
    public ResolvedMenu resolve(Long storeId, Long integrationId, String posMenuCode, List<String> optionCodes) {
        List<String> codes = new ArrayList<>();
        codes.add("");                       // 기본 메뉴 연결은 옵션 코드가 빈 문자열
        codes.addAll(optionCodes);

        Map<String, PosMenuMapping> byOptionCode = posMenuMappingRepository
                .findByStoreIdAndIntegrationIdAndPosMenuCodeAndPosOptionCodeIn(storeId, integrationId, posMenuCode, codes).stream()
                .collect(Collectors.toMap(PosMenuMapping::getPosOptionCode, Function.identity(), (a, b) -> a));

        PosMenuMapping menuMapping = byOptionCode.get("");
        List<ResolvedMenu.ResolvedOption> options = optionCodes.stream()
                .map(code -> {
                    PosMenuMapping m = byOptionCode.get(code);
                    return new ResolvedMenu.ResolvedOption(code, menuIdOf(m), statusOf(m));
                })
                .toList();

        return new ResolvedMenu(posMenuCode, menuIdOf(menuMapping), statusOf(menuMapping), options);
    }

    /**
     * 지금 기본 메뉴 연결로 POS 메뉴 코드 여러 개를 한 번에 앱 기본 메뉴로 바꾼다 (#99, 수요예측 입력 · 메뉴별 집계).
     * 판매에 저장된 menu_id 는 저장할 때만 채워져서, 기간 집계는 이 메서드로 지금 연결 기준으로 센다 (#52 ⑤).
     * 기본 메뉴 연결 = 옵션 코드 "" · MAPPED · 연결된 메뉴가 이 매장의 기본 메뉴 (옵션 연결까지 세면 두 번 세게 된다).
     * 판매 중지 · 비활성 메뉴도 연결돼 있으면 넣는다 (지난 판매를 세야 해서).
     *
     * @param integrationId 판매를 받은 POS 연동. 이 매장의 POS 연동인지는 부르는 쪽이 IntegrationService.checkPosIntegration 으로 확인한다
     * @return posMenuCode → menuId. 연결 안 됨 · 제외 · 없는 코드는 빠진다. 빈 목록을 받으면 DB 를 부르지 않는다
     */
    @Transactional(readOnly = true)
    public Map<String, Long> resolveBaseMenus(Long storeId, Long integrationId, Collection<String> posMenuCodes) {
        Set<String> codes = posMenuCodes.stream().filter(Objects::nonNull).collect(Collectors.toSet());
        if (codes.isEmpty()) {
            return Map.of();
        }
        return posMenuMappingRepository.findMappedBaseMenus(storeId, integrationId, codes).stream()
                .collect(Collectors.toMap(PosMenuMappingRepository.BaseMenuCode::getPosMenuCode,
                        PosMenuMappingRepository.BaseMenuCode::getMenuId));
    }

    /**
     * 수요예측 스케줄러(#267, `AgentForecastInputService.build`)가 부른다: 예측할 기본 메뉴와 분류(모델 피처).
     * 옵션 · 삭제된 메뉴 · 판매 중지(INACTIVE)는 빼고 품절(SOLD_OUT)은 넣는다. 레시피 유무는 보지 않는다
     * — 재고 운영 기준이 이 예측에 메뉴별 사용량을 곱하므로 {@code RecipeService.baseUsageByMenu} 와 범위를 맞춘다.
     * 서버 안 스케줄러가 부르는 함수라 checkOwner 를 하지 않는다 (매장 권한은 부르는 쪽이 확인한다).
     *
     * @return 메뉴 번호 순. 분류를 넣지 않은 메뉴는 category 가 null 이고, 대상 메뉴가 없으면 빈 목록
     */
    @Transactional(readOnly = true)
    public List<MenuForecastTarget> forecastMenus(Long storeId) {
        return menuRepository.findOperatingBaseMenus(storeId).stream()
                .map(menu -> new MenuForecastTarget(menu.getId(), menu.getCategory()))
                .toList();
    }

    /**
     * POS 메뉴 연결(PosMenuMappingService, #94)이 부른다: 이 매장 메뉴들의 이름 · 기본 메뉴/옵션 · 지금 레시피 유무 · 삭제 여부.
     * 없는 번호 · 다른 매장 메뉴는 결과에 없다. 서버 안에서 부르는 함수라 checkOwner 를 하지 않는다 (부르는 쪽이 한다).
     */
    @Transactional(readOnly = true)
    public Map<Long, MenuPosTarget> findPosTargets(Long storeId, Collection<Long> menuIds) {
        if (menuIds.isEmpty()) {
            return Map.of();
        }
        List<Menu> menus = menuRepository.findByStoreIdAndIdIn(storeId, menuIds);
        Set<Long> parentIds = menus.stream().map(Menu::getParentMenuId).filter(Objects::nonNull).collect(Collectors.toSet());
        Set<Long> deletedParents = parentIds.isEmpty() ? Set.of() : menuRepository.findByStoreIdAndIdIn(storeId, parentIds).stream()
                .filter(Menu::isDeleted)
                .map(Menu::getId)
                .collect(Collectors.toSet());
        Set<Long> withRecipe = recipeItemRepository.findByMenuIdInAndValidToIsNull(menus.stream().map(Menu::getId).toList()).stream()
                .map(RecipeItem::getMenuId)
                .collect(Collectors.toSet());
        return menus.stream().collect(Collectors.toMap(Menu::getId,
                m -> new MenuPosTarget(m.getId(), m.getName(), m.getParentMenuId(), withRecipe.contains(m.getId()),
                        m.isDeleted() || m.getParentMenuId() != null && deletedParents.contains(m.getParentMenuId()))));
    }

    /**
     * POS 메뉴 이름과 비슷한 앱 메뉴 후보 (#94, 구현-1-14 '메뉴명 유사도로 연결 후보 제안'). 비활성 · 삭제된 메뉴는 뺀다.
     * 이름 여러 개를 쿼리 한 번으로 찾는다 (PR #95 리뷰: 미연결 행마다 쿼리를 보내지 않게).
     * 서버 안에서 부르는 함수라 checkOwner 를 하지 않는다.
     *
     * @return queries 와 같은 순서 · 개수. 이름마다 유사도 높은 순 (같으면 메뉴 번호 순) 최대 limit 개, 유사도 0 은 뺀다
     */
    @Transactional(readOnly = true)
    public List<List<MenuPosCandidate>> findSimilarMenus(Long storeId, List<MenuSimilarQuery> queries, int limit) {
        if (queries.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> json = queries.stream().map(q -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("parentMenuId", q.parentMenuId());
            item.put("name", q.name());
            return item;
        }).toList();
        List<List<MenuPosCandidate>> result = new ArrayList<>();
        queries.forEach(q -> result.add(new ArrayList<>()));
        for (MenuRepository.Similarity row : menuRepository.findSimilarMenus(storeId, jsonMapper.writeValueAsString(json), limit)) {
            result.get(row.getOrd() - 1).add(new MenuPosCandidate(row.getMenuId(), row.getName(),
                    BigDecimal.valueOf(row.getScore()).setScale(3, RoundingMode.HALF_UP)));
        }
        return result;
    }

    /** MAPPED 일 때만 메뉴 번호. 제외 · 미연결이면 null */
    private Long menuIdOf(PosMenuMapping mapping) {
        return mapping != null && mapping.getStatus() == PosMappingStatus.MAPPED ? mapping.getMenuId() : null;
    }

    /** 연결 행이 없으면 UNMAPPED */
    private PosMappingStatus statusOf(PosMenuMapping mapping) {
        return mapping == null ? PosMappingStatus.UNMAPPED : mapping.getStatus();
    }

    // ---- 내부 도우미 ----

    /** 이 매장의 메뉴만 찾는다. 다른 매장 메뉴 번호면 404 */
    private Menu findMenu(Long storeId, Long menuId) {
        return menuRepository.findByIdAndStoreId(menuId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "메뉴를 찾을 수 없습니다"));
    }

    /** POS 메뉴와 연결된 앱 메뉴 번호들 */
    private Set<Long> connectedMenuIds(Long storeId) {
        return posMenuMappingRepository.findByStoreIdAndStatus(storeId, PosMappingStatus.MAPPED).stream()
                .map(PosMenuMapping::getMenuId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    private MenuResponse getMenuResponse(Long storeId, Menu menu) {
        List<Menu> options = menu.isOption() ? List.of() : menuRepository.findByParentMenuIdOrderByIdAsc(menu.getId());
        return toResponse(menu, options, connectedMenuIds(storeId),
                priceHistory(List.of(menu.getId())).getOrDefault(menu.getId(), List.of()),
                !recipeItemRepository.findByMenuIdAndValidToIsNull(menu.getId()).isEmpty());
    }

    private MenuResponse toResponse(Menu menu, List<Menu> options, Set<Long> connected, List<MenuResponse.PriceChange> history, boolean hasRecipe) {
        List<MenuOptionResponse> optionResponses = options.stream()
                .map(o -> MenuOptionResponse.from(o, connected.contains(o.getId())))
                .toList();
        return MenuResponse.from(menu, connected.contains(menu.getId()), hasRecipe, history, optionResponses);
    }

    /** 메뉴별 가격 변경 기록 (최근 것부터, 쿼리 한 번) */
    private Map<Long, List<MenuResponse.PriceChange>> priceHistory(List<Long> menuIds) {
        if (menuIds.isEmpty()) {
            return Map.of();
        }
        return priceHistoryRepository.findByMenuIdInOrderByChangedAtDescIdDesc(menuIds).stream()
                .collect(Collectors.groupingBy(MenuPriceHistory::getMenuId, LinkedHashMap::new,
                        Collectors.mapping(MenuResponse.PriceChange::from, Collectors.toList())));
    }

    /** 삭제된 기본 메뉴는 고칠 수 없다 (409). 복구한 뒤 고친다 */
    private void checkNotDeleted(Menu menu) {
        if (menu.isDeleted()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "삭제된 메뉴예요. 메뉴 기록에서 먼저 복구해 주세요");
        }
    }

    /**
     * 시즌 판매 기간 검사: 등록한 시즌 카테고리면 시작 · 종료 월이 모두 있어야 하고,
     * 그 밖의 카테고리(등록하지 않은 이름 포함)면 비어 있어야 한다.
     */
    private void checkSeason(Long storeId, String category, MenuRequest request) {
        boolean seasonal = category != null && categoryRepository.findByStoreIdAndNameIgnoreCase(storeId, category)
                .map(MenuCategory::isSeasonal).orElse(false);
        boolean hasStart = request.seasonStartMonth() != null, hasEnd = request.seasonEndMonth() != null;
        if (seasonal && !(hasStart && hasEnd)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "시즌 판매 기간의 시작 월과 종료 월을 골라 주세요");
        }
        if (!seasonal && (hasStart || hasEnd)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "시즌 판매 기간은 시즌 카테고리 메뉴만 정할 수 있어요");
        }
    }

    /**
     * 메뉴별 하루 예상 판매량 (#327 후속, 재고 부족 기준이 예측 없는 메뉴 몫을 채울 때 부른다). 값이 없는 메뉴 · 없거나 다른 매장 메뉴는 빠진다.
     * 매장 권한은 부르는 쪽이 확인한다. 읽기만 한다
     */
    @Transactional(readOnly = true)
    public Map<Long, Integer> expectedDailySalesOf(Long storeId, Collection<Long> menuIds) {
        if (menuIds == null || menuIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Integer> result = new HashMap<>();
        menuRepository.findByStoreIdAndIdIn(storeId, menuIds).forEach(menu -> {
            if (menu.getExpectedDailySales() != null) {
                result.put(menu.getId(), menu.getExpectedDailySales());
            }
        });
        return result;
    }

    /**
     * 메뉴별 판매가 (#393 POS 플러그인 쿠폰 할인 계산, 쿠폰 할인율의 기준 가격). 가격이 없는 메뉴 · 삭제된 메뉴 · 없거나 다른 매장 메뉴는 빠진다.
     * 매장 권한은 부르는 쪽이 확인한다. 읽기만 한다
     */
    @Transactional(readOnly = true)
    public Map<Long, BigDecimal> pricesOf(Long storeId, Collection<Long> menuIds) {
        if (menuIds == null || menuIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, BigDecimal> result = new HashMap<>();
        menuRepository.findByStoreIdAndIdIn(storeId, menuIds).forEach(menu -> {
            if (menu.getPrice() != null && !menu.isDeleted()) {
                result.put(menu.getId(), menu.getPrice());
            }
        });
        return result;
    }

    /** 시즌 · 사이즈 · 온도를 요청대로 바꾼다 (같은 값은 한 번만, 고른 순서대로) */
    private static void applyDetails(Menu menu, MenuRequest request) {
        menu.changeSeason(request.seasonStartMonth(), request.seasonEndMonth());
        List<String> sizes = request.sizes() == null ? List.of()
                : request.sizes().stream().distinct().map(MenuSize::name).toList();
        List<String> temperatures = request.temperatures() == null ? List.of()
                : request.temperatures().stream().distinct().map(MenuTemperature::name).toList();
        menu.changeVariants(sizes, temperatures);
        menu.changeExpectedDailySales(request.expectedDailySales());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
