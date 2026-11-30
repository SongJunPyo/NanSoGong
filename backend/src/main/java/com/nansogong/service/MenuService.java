package com.nansogong.service;

import com.nansogong.dto.MenuOptionRequest;
import com.nansogong.dto.MenuOptionResponse;
import com.nansogong.dto.MenuPosCandidate;
import com.nansogong.dto.MenuPosTarget;
import com.nansogong.dto.MenuSimilarQuery;
import com.nansogong.dto.MenuRequest;
import com.nansogong.dto.MenuResponse;
import com.nansogong.dto.ResolvedMenu;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuSource;
import com.nansogong.model.MenuType;
import com.nansogong.model.PosMappingStatus;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.model.RecipeItem;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.RecipeItemRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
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
    private final JsonMapper jsonMapper;

    /** 메뉴 목록: 기본 메뉴 + 각 메뉴의 옵션 + POS 연결 여부 (쿼리 3번) */
    @Transactional(readOnly = true)
    public List<MenuResponse> getMenus(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);

        List<Menu> menus = menuRepository.findByStoreIdAndMenuTypeOrderByIdAsc(storeId, MenuType.MENU);
        Map<Long, List<Menu>> optionsByParent = menuRepository.findByStoreIdAndMenuTypeOrderByIdAsc(storeId, MenuType.OPTION)
                .stream()
                .collect(Collectors.groupingBy(Menu::getParentMenuId));
        Set<Long> connected = connectedMenuIds(storeId);

        return menus.stream()
                .map(menu -> toResponse(menu, optionsByParent.getOrDefault(menu.getId(), List.of()), connected))
                .toList();
    }

    /** 메뉴 하나 */
    @Transactional(readOnly = true)
    public MenuResponse getMenu(Long memberId, Long storeId, Long menuId) {
        storeService.checkOwner(memberId, storeId);
        Menu menu = findMenu(storeId, menuId);
        return toResponse(menu, menuRepository.findByParentMenuIdOrderByIdAsc(menu.getId()), connectedMenuIds(storeId));
    }

    /** 메뉴 등록 (사장님이 직접 등록) */
    @Transactional
    public MenuResponse createMenu(Long memberId, Long storeId, MenuRequest request) {
        storeService.checkOwner(memberId, storeId);
        Menu menu = Menu.create(storeId, request.name(), request.category(), request.price(), MenuSource.MANUAL);
        if (request.spec() != null) {
            menu.update(request.name(), request.category(), request.price(), request.spec());
        }
        menuRepository.save(menu);
        return MenuResponse.from(menu, false, List.of());
    }

    /** 메뉴 수정. 옵션은 판매가 0원이 될 수 있어서 updateOption 으로만 고친다 */
    @Transactional
    public MenuResponse updateMenu(Long memberId, Long storeId, Long menuId, MenuRequest request) {
        storeService.checkOwner(memberId, storeId);
        Menu menu = findMenu(storeId, menuId);
        if (menu.isOption()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "옵션은 옵션 수정으로 바꿔 주세요");
        }
        menu.update(request.name(), request.category(), request.price(), request.spec());   // @Transactional 이 끝날 때 자동 저장
        return getMenuResponse(storeId, menu);
    }

    /** 판매 상태 변경 (삭제 대신 INACTIVE) */
    @Transactional
    public MenuResponse changeSaleStatus(Long memberId, Long storeId, Long menuId, MenuSaleStatus saleStatus) {
        storeService.checkOwner(memberId, storeId);
        Menu menu = findMenu(storeId, menuId);
        menu.changeSaleStatus(saleStatus);
        return getMenuResponse(storeId, menu);
    }

    /** 옵션 등록. 부모는 같은 매장의 기본 메뉴만 (옵션에 옵션을 붙일 수 없다) */
    @Transactional
    public MenuOptionResponse createOption(Long memberId, Long storeId, Long parentMenuId, MenuOptionRequest request) {
        storeService.checkOwner(memberId, storeId);
        Menu parent = findMenu(storeId, parentMenuId);
        if (parent.isOption()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "옵션에는 옵션을 붙일 수 없습니다");
        }
        Menu option = Menu.createOption(storeId, parent.getId(), request.name(), request.price(), MenuSource.MANUAL);
        menuRepository.save(option);
        return MenuOptionResponse.from(option, false);
    }

    /** 옵션 이름 · 가격 수정 (0원 가능). 경로의 기본 메뉴에 붙은 옵션이 아니면 404 */
    @Transactional
    public MenuOptionResponse updateOption(Long memberId, Long storeId, Long parentMenuId, Long optionId, MenuOptionRequest request) {
        storeService.checkOwner(memberId, storeId);
        Menu option = menuRepository.findByIdAndStoreId(optionId, storeId)
                .filter(m -> m.isOption() && m.getParentMenuId().equals(parentMenuId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "옵션을 찾을 수 없습니다"));
        option.updateOption(request.name(), request.price());   // @Transactional 이 끝날 때 자동 저장
        return MenuOptionResponse.from(option, connectedMenuIds(storeId).contains(option.getId()));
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
     * POS 메뉴 연결(PosMenuMappingService, #94)이 부른다: 이 매장 메뉴들의 이름 · 기본 메뉴/옵션 · 지금 레시피 유무.
     * 없는 번호 · 다른 매장 메뉴는 결과에 없다. 서버 안에서 부르는 함수라 checkOwner 를 하지 않는다 (부르는 쪽이 한다).
     */
    @Transactional(readOnly = true)
    public Map<Long, MenuPosTarget> findPosTargets(Long storeId, Collection<Long> menuIds) {
        if (menuIds.isEmpty()) {
            return Map.of();
        }
        List<Menu> menus = menuRepository.findByStoreIdAndIdIn(storeId, menuIds);
        Set<Long> withRecipe = recipeItemRepository.findByMenuIdInAndValidToIsNull(menus.stream().map(Menu::getId).toList()).stream()
                .map(RecipeItem::getMenuId)
                .collect(Collectors.toSet());
        return menus.stream().collect(Collectors.toMap(Menu::getId,
                m -> new MenuPosTarget(m.getId(), m.getName(), m.getParentMenuId(), withRecipe.contains(m.getId()))));
    }

    /**
     * POS 메뉴 이름과 비슷한 앱 메뉴 후보 (#94, 구현-1-14 '메뉴명 유사도로 연결 후보 제안'). 비활성 메뉴는 뺀다.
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
        return toResponse(menu, options, connectedMenuIds(storeId));
    }

    private MenuResponse toResponse(Menu menu, List<Menu> options, Set<Long> connected) {
        List<MenuOptionResponse> optionResponses = options.stream()
                .map(o -> MenuOptionResponse.from(o, connected.contains(o.getId())))
                .toList();
        return MenuResponse.from(menu, connected.contains(menu.getId()), optionResponses);
    }
}
