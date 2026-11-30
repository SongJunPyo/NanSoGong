package com.nansogong.service;

import com.nansogong.dto.MenuPosCandidate;
import com.nansogong.dto.MenuPosTarget;
import com.nansogong.dto.PosMenuMappingListResponse;
import com.nansogong.dto.PosMenuMappingResponse;
import com.nansogong.dto.PosMenuMappingUpdateRequest;
import com.nansogong.dto.PosMenuMappingUpdateResponse;
import com.nansogong.dto.PosMenuSyncResponse;
import com.nansogong.model.PosMappingStatus;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.service.PosMenuClient.PosMenu;
import com.nansogong.service.PosMenuClient.PosOption;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * POS 메뉴 연결 (#94, 구현-1-14, UF-04 5 · 6단계): POS 메뉴 불러오기 · 미연결 목록 · 연결 · 제외 · 연결 풀기.
 * 연결은 POS 연동마다 따로 있다. 판매 차감은 MenuService.resolve 로 이 연결을 읽는다.
 * 앱 메뉴 정보는 메뉴 쪽 계약(MenuService.findPosTargets · findSimilarMenus)으로만 읽는다.
 * TODO: 공용 BusinessException 이 생기면 ResponseStatusException 을 업무 예외로 바꾼다.
 */
@Service
public class PosMenuMappingService {

    static final int CANDIDATE_LIMIT = 3;

    /** POS 메뉴 코드 → 기본 메뉴("" 가 맨 앞) → 옵션 코드 순 */
    private static final Sort ORDER = Sort.by("posMenuCode", "posOptionCode", "id");

    private final StoreService storeService;
    private final IntegrationService integrationService;
    private final MenuService menuService;
    private final PosMenuClient posMenuClient;
    private final PosMenuMappingRepository mappingRepository;
    private final TransactionTemplate tx;

    public PosMenuMappingService(StoreService storeService, IntegrationService integrationService, MenuService menuService,
                                 PosMenuClient posMenuClient, PosMenuMappingRepository mappingRepository,
                                 PlatformTransactionManager transactionManager) {
        this.storeService = storeService;
        this.integrationService = integrationService;
        this.menuService = menuService;
        this.posMenuClient = posMenuClient;
        this.mappingRepository = mappingRepository;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /**
     * POS 메뉴 불러오기. 새 코드는 미연결로 추가하고, 이미 있는 행은 이름만 바꾼다 (연결 상태 · 메뉴는 그대로).
     * POS 에서 사라진 메뉴의 행은 지우지 않는다 (지난 판매가 그 코드를 쓴다).
     * POS 호출은 트랜잭션 밖에서 한다: POS 응답을 기다리는 동안 DB 연결을 붙잡지 않고, 실패하면 아무것도 저장하지 않는다.
     */
    public PosMenuSyncResponse sync(Long memberId, Long storeId, Long integrationId) {
        storeService.checkOwner(memberId, storeId);
        integrationService.checkPosIntegration(storeId, integrationId);
        List<PosMenu> menus = posMenuClient.fetchMenus();
        return tx.execute(status -> save(storeId, integrationId, menus));
    }

    private PosMenuSyncResponse save(Long storeId, Long integrationId, List<PosMenu> menus) {
        Map<List<String>, String> names = new LinkedHashMap<>();   // (메뉴 코드, 옵션 코드) → POS 이름
        for (PosMenu menu : menus) {
            names.put(List.of(menu.code(), ""), menu.name());
            for (PosOption option : menu.options()) {
                names.put(List.of(menu.code(), option.code()), option.name());
            }
        }

        int added = 0;
        for (Map.Entry<List<String>, String> entry : names.entrySet()) {
            added += mappingRepository.insertIfAbsent(storeId, integrationId, entry.getKey().get(0), entry.getKey().get(1), entry.getValue());
        }

        int renamed = 0;
        for (PosMenuMapping mapping : mappingRepository.findByIntegrationId(integrationId, ORDER)) {
            String name = names.get(List.of(mapping.getPosMenuCode(), mapping.getPosOptionCode()));
            if (name != null && !name.equals(mapping.getPosName())) {
                mapping.rename(name);   // 트랜잭션이 끝날 때 저장
                renamed++;
            }
        }
        return new PosMenuSyncResponse(added, renamed, names.size());
    }

    /**
     * 연결 목록. 개수는 status 로 거른 것과 상관없이 이 연동 전체다.
     * 정렬은 POS 메뉴 코드 순으로 고정한다 (요청의 sort 는 쓰지 않는다).
     */
    @Transactional(readOnly = true)
    public PosMenuMappingListResponse list(Long memberId, Long storeId, Long integrationId, PosMappingStatus status, Pageable pageable) {
        storeService.checkOwner(memberId, storeId);
        integrationService.checkPosIntegration(storeId, integrationId);

        PageRequest page = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), ORDER);
        Page<PosMenuMapping> rows = status == null
                ? mappingRepository.findByIntegrationId(integrationId, page)
                : mappingRepository.findByIntegrationIdAndStatus(integrationId, status, page);

        Map<String, PosMenuMapping> baseByCode = baseRows(integrationId, rows.getContent());
        Map<Long, MenuPosTarget> targets = menuService.findPosTargets(storeId,
                rows.stream().map(PosMenuMapping::getMenuId).filter(Objects::nonNull).collect(Collectors.toSet()));

        Page<PosMenuMappingResponse> mappings = rows.map(m -> toResponse(storeId, m, baseByCode.get(m.getPosMenuCode()), targets));
        return new PosMenuMappingListResponse(counts(integrationId), mappings);
    }

    /**
     * 연결 바꾸기. 잠금 순서는 POS 기본 메뉴 행 → 옵션 행이다:
     * 기본 메뉴 연결을 바꾸는 동안 다른 요청이 옵션을 옛 메뉴의 옵션에 연결하지 못하게 한다.
     * 이미 DONE 인 판매는 다시 계산하지 않는다. NEEDS_FIX 판매는 재고 차감 재시도에서 새 연결로 다시 차감한다.
     */
    @Transactional
    public PosMenuMappingUpdateResponse update(Long memberId, Long storeId, Long integrationId, Long mappingId,
                                               PosMenuMappingUpdateRequest request) {
        storeService.checkOwner(memberId, storeId);
        integrationService.checkPosIntegration(storeId, integrationId);

        // 엔티티를 잠그기 전에 읽어 두면 잠근 뒤에도 옛 값이 남으므로, 코드만 먼저 꺼낸다
        String posMenuCode = mappingRepository.findPosMenuCode(mappingId, integrationId).orElseThrow(PosMenuMappingService::notFound);
        PosMenuMapping base = mappingRepository.findForUpdate(integrationId, posMenuCode, "").orElse(null);
        PosMenuMapping mapping = base != null && base.getId().equals(mappingId)
                ? base
                : mappingRepository.findByIdForUpdate(mappingId, integrationId).orElseThrow(PosMenuMappingService::notFound);

        boolean mapped = request.status() == PosMappingStatus.MAPPED;
        if (mapped && request.menuId() == null) {
            throw badRequest("연결할 메뉴(menuId)를 보내 주세요");
        }
        if (!mapped && request.menuId() != null) {
            throw badRequest("연결하지 않을 때는 menuId 를 보내지 않아요");
        }

        switch (request.status()) {
            case MAPPED -> {
                checkTarget(storeId, mapping, base, request.menuId());
                mapping.mapTo(request.menuId());
            }
            case EXCLUDED -> mapping.exclude();
            case UNMAPPED -> mapping.unmap();
        }
        int reset = mapping.isOption() ? 0 : resetOptions(storeId, mapping);

        Map<Long, MenuPosTarget> targets = mapping.getMenuId() == null ? Map.of() : menuService.findPosTargets(storeId, Set.of(mapping.getMenuId()));
        return new PosMenuMappingUpdateResponse(toResponse(storeId, mapping, base, targets), reset);
    }

    // ---- 내부 도우미 ----

    /** 기본 메뉴 행에는 앱 기본 메뉴만, 옵션 행에는 그 POS 메뉴가 연결된 앱 메뉴의 옵션만 */
    private void checkTarget(Long storeId, PosMenuMapping mapping, PosMenuMapping base, Long menuId) {
        MenuPosTarget target = menuService.findPosTargets(storeId, Set.of(menuId)).get(menuId);
        if (target == null) {
            throw badRequest("이 매장의 메뉴가 아닙니다: " + menuId);
        }
        if (!mapping.isOption()) {
            if (target.isOption()) {
                throw badRequest("POS 메뉴에는 앱 기본 메뉴만 연결할 수 있어요");
            }
            return;
        }
        if (!target.isOption()) {
            throw badRequest("POS 옵션에는 앱 옵션만 연결할 수 있어요");
        }
        // 옵션 과다 차감 막기(#71)는 같은 기본 메뉴의 옵션끼리만 따진다. 다른 메뉴의 옵션을 섞으면 그 확인을 지나친다
        if (base == null || base.getStatus() != PosMappingStatus.MAPPED) {
            throw badRequest("POS 메뉴 '" + (base == null ? mapping.getPosMenuCode() : base.getPosName()) + "' 를 먼저 앱 메뉴에 연결해 주세요");
        }
        if (!target.parentMenuId().equals(base.getMenuId())) {
            throw badRequest("POS 메뉴 '" + base.getPosName() + "' 가 연결된 앱 메뉴의 옵션만 연결할 수 있어요");
        }
    }

    /**
     * 기본 메뉴 연결이 바뀌면, 그 POS 메뉴의 옵션 연결 중 지금 연결된 앱 메뉴의 옵션이 아닌 것을 미연결로 되돌린다.
     * 제외(EXCLUDED) 옵션은 그대로 둔다. 기본 메뉴 행을 잠근 뒤라 옵션 연결이 동시에 바뀌지 않는다.
     */
    private int resetOptions(Long storeId, PosMenuMapping base) {
        List<PosMenuMapping> options = mappingRepository
                .findByIntegrationIdAndPosMenuCodeAndPosOptionCodeNot(base.getIntegrationId(), base.getPosMenuCode(), "").stream()
                .filter(o -> o.getStatus() == PosMappingStatus.MAPPED)
                .toList();
        if (options.isEmpty()) {
            return 0;
        }
        Long baseMenuId = base.getStatus() == PosMappingStatus.MAPPED ? base.getMenuId() : null;
        Map<Long, MenuPosTarget> targets = menuService.findPosTargets(storeId,
                options.stream().map(PosMenuMapping::getMenuId).collect(Collectors.toSet()));
        int reset = 0;
        for (PosMenuMapping option : options) {
            MenuPosTarget target = targets.get(option.getMenuId());
            if (baseMenuId == null || target == null || !baseMenuId.equals(target.parentMenuId())) {
                option.unmap();
                reset++;
            }
        }
        return reset;
    }

    /** 옵션 행들의 POS 기본 메뉴 행 (POS 메뉴 이름 · 연결된 앱 메뉴). 페이지에 기본 메뉴 행이 있으면 그대로 쓴다 */
    private Map<String, PosMenuMapping> baseRows(Long integrationId, List<PosMenuMapping> rows) {
        Map<String, PosMenuMapping> byCode = rows.stream().filter(m -> !m.isOption())
                .collect(Collectors.toMap(PosMenuMapping::getPosMenuCode, Function.identity(), (a, b) -> a));
        Set<String> missing = rows.stream().filter(PosMenuMapping::isOption).map(PosMenuMapping::getPosMenuCode)
                .filter(code -> !byCode.containsKey(code)).collect(Collectors.toSet());
        if (!missing.isEmpty()) {
            mappingRepository.findByIntegrationIdAndPosOptionCodeAndPosMenuCodeIn(integrationId, "", missing)
                    .forEach(m -> byCode.put(m.getPosMenuCode(), m));
        }
        return byCode;
    }

    private PosMenuMappingResponse toResponse(Long storeId, PosMenuMapping m, PosMenuMapping base, Map<Long, MenuPosTarget> targets) {
        MenuPosTarget target = m.getStatus() == PosMappingStatus.MAPPED ? targets.get(m.getMenuId()) : null;
        String posMenuName = !m.isOption() ? m.getPosName() : base == null ? null : base.getPosName();
        Boolean recipeReady = target != null && !m.isOption() ? target.hasRecipe() : null;
        List<MenuPosCandidate> candidates = m.getStatus() == PosMappingStatus.UNMAPPED ? candidates(storeId, m, base) : List.of();
        return new PosMenuMappingResponse(m.getId(), m.getPosMenuCode(), m.getPosOptionCode(), m.getPosName(), posMenuName,
                m.getStatus(), m.getStatus() == PosMappingStatus.MAPPED ? m.getMenuId() : null,
                target == null ? null : target.name(), recipeReady, candidates);
    }

    /** 기본 메뉴 행은 기본 메뉴 중에서, 옵션 행은 그 POS 메뉴가 연결된 앱 메뉴의 옵션 중에서. 연결 전이면 옵션 후보는 없다 */
    private List<MenuPosCandidate> candidates(Long storeId, PosMenuMapping m, PosMenuMapping base) {
        if (!m.isOption()) {
            return menuService.findSimilarMenus(storeId, null, m.getPosName(), CANDIDATE_LIMIT);
        }
        if (base == null || base.getStatus() != PosMappingStatus.MAPPED) {
            return List.of();
        }
        return menuService.findSimilarMenus(storeId, base.getMenuId(), m.getPosName(), CANDIDATE_LIMIT);
    }

    private PosMenuMappingListResponse.Counts counts(Long integrationId) {
        Map<PosMappingStatus, Long> byStatus = mappingRepository.countByStatus(integrationId).stream()
                .collect(Collectors.toMap(PosMenuMappingRepository.StatusCount::getStatus, PosMenuMappingRepository.StatusCount::getCount));
        return new PosMenuMappingListResponse.Counts(
                byStatus.getOrDefault(PosMappingStatus.MAPPED, 0L),
                byStatus.getOrDefault(PosMappingStatus.UNMAPPED, 0L),
                byStatus.getOrDefault(PosMappingStatus.EXCLUDED, 0L));
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "POS 메뉴 연결을 찾을 수 없습니다");
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
