package com.nansogong.service;

import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.dto.MenuPosCandidate;
import com.nansogong.dto.MenuPosTarget;
import com.nansogong.dto.MenuSimilarQuery;
import com.nansogong.dto.PosIntegrationConnectedEvent;
import com.nansogong.dto.PosIntegrationRef;
import com.nansogong.dto.PosMenuMappingListResponse;
import com.nansogong.dto.PosMenuMappingResponse;
import com.nansogong.dto.PosMenuMappingUpdateRequest;
import com.nansogong.dto.PosMenuMappingUpdateResponse;
import com.nansogong.dto.PosMenuSyncResponse;
import com.nansogong.model.IntegrationStatus;
import com.nansogong.model.PosMappingStatus;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.service.PosMenuClient.PosMenu;
import com.nansogong.service.PosMenuClient.PosOption;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashMap;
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
@Slf4j
@Service
public class PosMenuMappingService {

    static final int CANDIDATE_LIMIT = 3;
    /** 목록 한 페이지 최대 행 수 (요청의 size 가 더 커도 여기까지) */
    static final int MAX_PAGE_SIZE = 100;

    /** POS 메뉴 코드 → 기본 메뉴("" 가 맨 앞) → 옵션 코드 순 */
    private static final Sort ORDER = Sort.by("posMenuCode", "posOptionCode", "id");
    /** 카탈로그 웹훅이 남긴 다시 불러오기 요청 (Redis 집합, 값 "storeId:integrationId"). 같은 연동의 요청은 하나로 합쳐진다 */
    static final String SYNC_REQUESTS_KEY = "integration:menu-sync:requested";
    /** 이번 회차가 맡은 요청. 처리를 마치면 지운다. 서버가 중간에 죽어 남아 있으면 다음 회차가 요청으로 되돌린다 */
    static final String SYNC_PROCESSING_KEY = "integration:menu-sync:processing";
    /** 남은 처리 중 요청을 요청으로 되돌린 뒤, 요청 전체를 처리 중으로 옮긴다 (한 번에). 옮겼으면 1 */
    private static final RedisScript<Long> TAKE_REQUESTS = RedisScript.of("""
            if redis.call('EXISTS', KEYS[2]) == 1 then
              redis.call('SUNIONSTORE', KEYS[1], KEYS[1], KEYS[2])
              redis.call('DEL', KEYS[2])
            end
            if redis.call('EXISTS', KEYS[1]) == 1 then
              redis.call('RENAME', KEYS[1], KEYS[2])
              return 1
            end
            return 0
            """, Long.class);

    private final StoreService storeService;
    private final IntegrationService integrationService;
    private final MenuService menuService;
    private final PosMenuClient posMenuClient;
    private final PosMenuMappingRepository mappingRepository;
    private final TransactionTemplate tx;
    /** 자동 불러오기 저장용 새 트랜잭션. 연동 연결 이벤트는 연결 트랜잭션이 커밋된 뒤(AFTER_COMMIT)에 받는데,
     *  그때는 끝난 트랜잭션이 아직 묶여 있어서 기본 전파(REQUIRED)면 거기에 붙어 저장이 커밋되지 않는다 */
    private final TransactionTemplate autoTx;
    private final StringRedisTemplate redis;

    public PosMenuMappingService(StoreService storeService, IntegrationService integrationService, MenuService menuService,
                                 PosMenuClient posMenuClient, PosMenuMappingRepository mappingRepository,
                                 PlatformTransactionManager transactionManager, StringRedisTemplate redis) {
        this.redis = redis;
        this.storeService = storeService;
        this.integrationService = integrationService;
        this.menuService = menuService;
        this.posMenuClient = posMenuClient;
        this.mappingRepository = mappingRepository;
        this.tx = new TransactionTemplate(transactionManager);
        this.autoTx = new TransactionTemplate(transactionManager);
        this.autoTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * POS 메뉴 불러오기. 새 코드는 미연결로 추가하고, 이미 있는 행은 이름만 바꾼다 (연결 상태 · 메뉴는 그대로).
     * POS 에서 사라진 메뉴의 행은 지우지 않는다 (지난 판매가 그 코드를 쓴다).
     * POS 호출은 트랜잭션 밖에서 한다: POS 응답을 기다리는 동안 DB 연결을 붙잡지 않고, 실패하면 아무것도 저장하지 않는다.
     * 연결을 해제한(DISCONNECTED) 연동은 불러오지 않는다 (409). 연결 수정은 해제한 뒤에도 된다: 지난 판매의 NEEDS_FIX 를 고칠 때 쓴다
     */
    public PosMenuSyncResponse sync(Long memberId, Long storeId, Long integrationId) {
        storeService.checkOwner(memberId, storeId);
        return sync(storeId, integrationId, tx);
    }

    /**
     * 요청자가 없는 자동 불러오기(연동 직후 · 정기 작업, #312)용. 회원 권한 확인을 빼고, 저장은 항상 새 트랜잭션으로 한다.
     * 나머지는 {@link #sync} 와 같다 (예외도 같다).
     */
    public PosMenuSyncResponse syncWithoutOwnerCheck(Long storeId, Long integrationId) {
        return sync(storeId, integrationId, autoTx);
    }

    private PosMenuSyncResponse sync(Long storeId, Long integrationId, TransactionTemplate saveTx) {
        IntegrationConnectionResponse connection = integrationService.getPosConnection(storeId, integrationId);
        if (connection.status() == IntegrationStatus.DISCONNECTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "연결을 해제한 POS 연동은 메뉴를 불러올 수 없어요");
        }
        if (connection.externalStoreId() == null || connection.externalStoreId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "가맹점 ID 가 없는 POS 연동이에요. 토스 POS 를 다시 연결해 주세요");
        }
        List<PosMenu> menus = posMenuClient.fetchMenus(connection.externalStoreId());
        return saveTx.execute(status -> save(storeId, integrationId, menus));
    }

    /**
     * POS 연동을 연결한 직후 한 번 불러온다 (#312). 연결 트랜잭션이 커밋된 뒤에 돌고, 트랜잭션 밖에서 발행하면 바로 돈다.
     * 실패해도 연결은 그대로 두고 로그만 남긴다 (다음 날 정기 작업이 다시 불러온다).
     */
    @TransactionalEventListener(fallbackExecution = true)
    public void onPosIntegrationConnected(PosIntegrationConnectedEvent event) {
        syncQuietly(new PosIntegrationRef(event.storeId(), event.integrationId()));
    }

    /**
     * 카탈로그 웹훅 (#353): 다시 불러오기를 요청만 하고 바로 돌아온다 (#425 리뷰: 상품을 한꺼번에 고쳐 이벤트가 몰려도
     * 이벤트마다 POS 메뉴 전체를 부르지 않게). 같은 연동의 요청은 하나로 합쳐지고, PosMenuSyncJob 이 1분마다 {@link #syncRequested} 로 불러온다
     */
    public void requestSync(Long storeId, Long integrationId) {
        redis.opsForSet().add(SYNC_REQUESTS_KEY, storeId + ":" + integrationId);
    }

    /**
     * 남은 다시 불러오기 요청을 맡아 연동마다 한 번씩 불러온다. 한 번에 한 서버만 부른다 (PosMenuSyncJob 의 잠금).
     * 요청 전체를 처리 중 집합으로 옮긴 뒤 불러오고, 끝나면 처리 중 집합을 지운다 (#425 리뷰: 꺼낸 뒤 오류 · 서버 종료로 요청이 사라지지 않게,
     * 남은 처리 중 요청은 다음 회차가 되돌려 다시 부른다). 불러오는 동안 새 요청이 오면 요청 집합에 남아 다음 회차에 또 불러온다.
     * 불러오기 실패는 로그만 남긴다 (매일 정기 불러오기가 다시 불러온다)
     */
    public SyncAllResult syncRequested() {
        Long taken = redis.execute(TAKE_REQUESTS, List.of(SYNC_REQUESTS_KEY, SYNC_PROCESSING_KEY));
        if (taken == null || taken == 0) return new SyncAllResult(0, 0, 0);
        List<PosIntegrationRef> targets = new ArrayList<>();
        for (String value : redis.opsForSet().members(SYNC_PROCESSING_KEY)) {
            String[] ids = value.split(":");
            try {
                targets.add(new PosIntegrationRef(Long.valueOf(ids[0]), Long.valueOf(ids[1])));
            } catch (RuntimeException e) {
                log.warn("POS 메뉴 다시 불러오기 요청 모양이 틀려 건너뜀");
            }
        }
        SyncAllResult result = syncEach(targets);
        redis.delete(SYNC_PROCESSING_KEY);
        return result;
    }

    /** 정기 작업(PosMenuSyncJob) 한 회차: 해제하지 않은 모든 POS 연동을 불러온다 */
    public SyncAllResult syncAll() {
        return syncEach(integrationService.getPosIntegrationsToSync());
    }

    /** 연동마다 따로 불러온다. 한 연동이 실패해도 다음 연동은 계속한다 (실패는 로그만, 그 연동은 아무것도 저장하지 않는다) */
    public SyncAllResult syncEach(List<PosIntegrationRef> targets) {
        int failed = 0;
        for (PosIntegrationRef target : targets) {
            if (!syncQuietly(target)) {
                failed++;
            }
        }
        return new SyncAllResult(targets.size(), targets.size() - failed, failed);
    }

    /** 정기 작업 한 회차 결과: 대상 연동 수 · 성공 · 실패 */
    public record SyncAllResult(int integrations, int synced, int failed) {}

    private boolean syncQuietly(PosIntegrationRef target) {
        try {
            syncWithoutOwnerCheck(target.storeId(), target.integrationId());
            return true;
        } catch (ResponseStatusException e) {
            log.warn("POS 메뉴 자동 불러오기 실패: storeId={}, integrationId={}, status={}, 이유={}",
                    target.storeId(), target.integrationId(), e.getStatusCode().value(), e.getReason());
            return false;
        } catch (RuntimeException e) {
            log.warn("POS 메뉴 자동 불러오기 실패: storeId={}, integrationId={}", target.storeId(), target.integrationId(), e);
            return false;
        }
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
     * 정렬은 POS 메뉴 코드 순으로 고정한다 (요청의 sort 는 쓰지 않는다). 한 페이지는 최대 MAX_PAGE_SIZE 행이다.
     */
    @Transactional(readOnly = true)
    public PosMenuMappingListResponse list(Long memberId, Long storeId, Long integrationId, PosMappingStatus status, Pageable pageable) {
        storeService.checkOwner(memberId, storeId);
        integrationService.checkPosIntegration(storeId, integrationId);

        PageRequest page = PageRequest.of(pageable.getPageNumber(), Math.min(pageable.getPageSize(), MAX_PAGE_SIZE), ORDER);
        Page<PosMenuMapping> rows = status == null
                ? mappingRepository.findByIntegrationId(integrationId, page)
                : mappingRepository.findByIntegrationIdAndStatus(integrationId, status, page);

        Map<String, PosMenuMapping> baseByCode = baseRows(integrationId, rows.getContent());
        Map<Long, MenuPosTarget> targets = menuService.findPosTargets(storeId,
                rows.stream().map(PosMenuMapping::getMenuId).filter(Objects::nonNull).collect(Collectors.toSet()));

        Map<Long, List<MenuPosCandidate>> candidates = candidates(storeId, rows.getContent(), baseByCode);

        Page<PosMenuMappingResponse> mappings = rows.map(m -> toResponse(m, baseByCode.get(m.getPosMenuCode()), targets,
                candidates.getOrDefault(m.getId(), List.of())));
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
        List<Long> reset = mapping.isOption() ? List.of() : resetOptions(storeId, mapping);

        Map<Long, MenuPosTarget> targets = mapping.getMenuId() == null ? Map.of() : menuService.findPosTargets(storeId, Set.of(mapping.getMenuId()));
        Map<String, PosMenuMapping> baseByCode = base == null ? Map.of() : Map.of(base.getPosMenuCode(), base);
        List<MenuPosCandidate> candidates = candidates(storeId, List.of(mapping), baseByCode).getOrDefault(mapping.getId(), List.of());
        return new PosMenuMappingUpdateResponse(toResponse(mapping, base, targets, candidates), reset);
    }

    /**
     * 판매 저장(SalesService.saveOrders)이 부른다: 연결 행이 없는 POS 코드를 미연결로 추가한다 (PR #95 리뷰).
     * POS 메뉴 목록(GET /menus)에 없고 판매에만 나온 코드도 화면에서 연결할 수 있게 한다.
     * - 이미 있으면 아무것도 하지 않는다 (이름도 그대로. POS 이름은 불러오기가 맞춘다). 동시에 불러도 행은 하나다
     * - 코드가 100자를 넘으면 표에 넣을 수 없어 건너뛴다 (판매 저장을 실패시키지 않는다)
     * - 이름이 비었거나 100자를 넘으면 코드를 이름으로 쓴다
     * 서버 안에서 부르는 함수라 checkOwner 를 하지 않는다. 부르는 쪽(주문 1건) 트랜잭션에 같이 묶인다.
     *
     * @param posOptionCode 기본 메뉴면 빈 문자열
     */
    @Transactional
    public void addUnmappedIfAbsent(Long storeId, Long integrationId, String posMenuCode, String posOptionCode, String posName) {
        if (posMenuCode.length() > PosMenuClient.MAX_LENGTH || posOptionCode.length() > PosMenuClient.MAX_LENGTH) {
            log.warn("POS 코드가 {}자를 넘어 연결 행을 만들지 않음: integrationId={}, posMenuCode 길이={}, posOptionCode 길이={}",
                    PosMenuClient.MAX_LENGTH, integrationId, posMenuCode.length(), posOptionCode.length());
            return;
        }
        String name = posName == null || posName.isBlank() || posName.strip().length() > PosMenuClient.MAX_LENGTH
                ? (posOptionCode.isEmpty() ? posMenuCode : posOptionCode)
                : posName.strip();
        mappingRepository.insertIfAbsent(storeId, integrationId, posMenuCode, posOptionCode, name);
    }

    // ---- 내부 도우미 ----

    /** 기본 메뉴 행에는 앱 기본 메뉴만, 옵션 행에는 그 POS 메뉴가 연결된 앱 메뉴의 옵션만 */
    private void checkTarget(Long storeId, PosMenuMapping mapping, PosMenuMapping base, Long menuId) {
        MenuPosTarget target = menuService.findPosTargets(storeId, Set.of(menuId)).get(menuId);
        if (target == null) {
            throw badRequest("이 매장의 메뉴가 아닙니다: " + menuId);
        }
        if (target.deleted()) {
            throw badRequest("삭제된 메뉴에는 연결할 수 없어요. 메뉴 기록에서 먼저 복구해 주세요");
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
     *
     * @return 되돌린 옵션 연결 행 번호 (화면이 바로 옵션 연결로 이어 줄 때 쓴다)
     */
    private List<Long> resetOptions(Long storeId, PosMenuMapping base) {
        List<PosMenuMapping> options = mappingRepository
                .findByIntegrationIdAndPosMenuCodeAndPosOptionCodeNot(base.getIntegrationId(), base.getPosMenuCode(), "").stream()
                .filter(o -> o.getStatus() == PosMappingStatus.MAPPED)
                .toList();
        if (options.isEmpty()) {
            return List.of();
        }
        Long baseMenuId = base.getStatus() == PosMappingStatus.MAPPED ? base.getMenuId() : null;
        Map<Long, MenuPosTarget> targets = menuService.findPosTargets(storeId,
                options.stream().map(PosMenuMapping::getMenuId).collect(Collectors.toSet()));
        List<Long> reset = new ArrayList<>();
        for (PosMenuMapping option : options) {
            MenuPosTarget target = targets.get(option.getMenuId());
            if (baseMenuId == null || target == null || !baseMenuId.equals(target.parentMenuId())) {
                option.unmap();
                reset.add(option.getId());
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

    private PosMenuMappingResponse toResponse(PosMenuMapping m, PosMenuMapping base, Map<Long, MenuPosTarget> targets,
                                              List<MenuPosCandidate> candidates) {
        MenuPosTarget target = m.getStatus() == PosMappingStatus.MAPPED ? targets.get(m.getMenuId()) : null;
        String posMenuName = !m.isOption() ? m.getPosName() : base == null ? null : base.getPosName();
        Boolean recipeReady = target != null && !m.isOption() ? target.hasRecipe() : null;
        return new PosMenuMappingResponse(m.getId(), m.getPosMenuCode(), m.getPosOptionCode(), m.getPosName(), posMenuName,
                m.getStatus(), m.getStatus() == PosMappingStatus.MAPPED ? m.getMenuId() : null,
                target == null ? null : target.name(), recipeReady, candidates);
    }

    /**
     * 미연결 행의 후보를 쿼리 한 번으로 찾는다 (행마다 쿼리를 보내지 않는다, PR #95 리뷰).
     * 기본 메뉴 행은 기본 메뉴 중에서, 옵션 행은 그 POS 메뉴가 연결된 앱 메뉴의 옵션 중에서. POS 메뉴가 연결 전이면 옵션 후보는 없다
     *
     * @return 행 번호 → 후보 (후보를 찾지 않은 행은 없다)
     */
    private Map<Long, List<MenuPosCandidate>> candidates(Long storeId, List<PosMenuMapping> rows, Map<String, PosMenuMapping> baseByCode) {
        List<Long> rowIds = new ArrayList<>();
        List<MenuSimilarQuery> queries = new ArrayList<>();
        for (PosMenuMapping m : rows) {
            if (m.getStatus() != PosMappingStatus.UNMAPPED) {
                continue;
            }
            Long parentMenuId = null;
            if (m.isOption()) {
                PosMenuMapping base = baseByCode.get(m.getPosMenuCode());
                if (base == null || base.getStatus() != PosMappingStatus.MAPPED) {
                    continue;
                }
                parentMenuId = base.getMenuId();
            }
            rowIds.add(m.getId());
            queries.add(new MenuSimilarQuery(parentMenuId, m.getPosName()));
        }
        if (queries.isEmpty()) {
            return Map.of();
        }
        List<List<MenuPosCandidate>> found = menuService.findSimilarMenus(storeId, queries, CANDIDATE_LIMIT);
        Map<Long, List<MenuPosCandidate>> byRow = new HashMap<>();
        for (int i = 0; i < rowIds.size(); i++) {
            byRow.put(rowIds.get(i), found.get(i));
        }
        return byRow;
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
