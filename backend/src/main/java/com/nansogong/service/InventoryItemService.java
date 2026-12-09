package com.nansogong.service;

import com.nansogong.dto.InventoryItemCreateRequest;
import com.nansogong.dto.InventoryItemResponse;
import com.nansogong.dto.InventoryItemUpdateRequest;
import com.nansogong.dto.InventoryPurchaseSettingRequest;
import com.nansogong.dto.InventoryPurchaseSettingResponse;
import com.nansogong.dto.PurchaseSupplierResponse;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryPurchaseConfig;
import com.nansogong.repository.InventoryItemRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 재고 품목 등록 · 수정 · 조회 · 사용 중지 (구현-3-1, UF-09).
 * 화면용 메서드는 맨 앞에서 StoreService.checkOwner 로 내 매장인지 확인한다 (남의 매장이면 403, docs/rules/db.md 매장 분리).
 * 구매 단가(packPrice)를 받으면 관리 단위 단가로 바꿔 단가 이력(메뉴 쪽 MenuCostService.recordManualCost)에 남기고 item.unit_cost 사본을 갱신한다 (#91).
 * 품목 구매 설정(주 거래처 · 구매 설정, #189)의 거래처는 발주 쪽 계약(PurchaseSupplierService.getSuppliersByIds)으로만 확인한다.
 *
 * TODO(예외): 공용 BusinessException · GlobalExceptionHandler 가 생기면 ResponseStatusException 을
 *   InventoryItemNotFoundException · InventoryItemDuplicateNameException 같은 업무 예외로 바꾼다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryItemService {

    private final StoreService storeService;
    private final InventoryItemRepository inventoryItemRepository;
    /**
     * 단가 이력 저장 (메뉴 쪽). MenuCostService 가 이 서비스(validateSameStore)를 부르므로 생성자에서 바로 받으면 서로를 기다려
     * 서버가 뜨지 않는다. 쓸 때 꺼낸다.
     */
    private final ObjectProvider<MenuCostService> menuCostService;
    /** 주 거래처 확인 · 이름 (발주 쪽 계약). 발주 쪽은 이 서비스를 부르지만 거래처 서비스는 부르지 않아 순환하지 않는다 */
    private final PurchaseSupplierService purchaseSupplierService;
    /**
     * 재고 운영 기준 다시 계산 (#118 보완). 기준 산정이 레시피(메뉴) 쪽을 부르고 레시피가 이 서비스를 불러서 쓸 때 꺼낸다.
     * 새 품목 · 주 거래처가 바뀌면 커밋 뒤 그 매장 기준을 바로 다시 계산한다 (다음 날 04:30 까지 '산정 전'으로 두지 않게)
     */
    private final ObjectProvider<InventoryPolicyService> inventoryPolicyService;

    /** 관리 단위 단가 칸 DECIMAL(19,4) */
    private static final int UNIT_COST_SCALE = 4;

    /** 품목 등록. 같은 매장에 같은 이름의 사용 중 품목이 있으면 409. 구매 단가를 보내면 단가 이력도 남긴다 */
    @Transactional
    public InventoryItemResponse create(Long memberId, Long storeId, InventoryItemCreateRequest request) {
        storeService.checkOwner(memberId, storeId);
        requirePackSizeForPrice(request.packPrice(), request.packSize());
        String name = request.name().strip();
        if (inventoryItemRepository.existsByStoreIdAndNameAndActiveTrue(storeId, name)) {
            throw duplicateName(name);
        }
        InventoryItem item = InventoryItem.create(storeId, name, request.itemType(), request.category(), request.unit(),
                request.purchaseUnit(), request.packSize());
        inventoryItemRepository.saveAndFlush(item);   // 응답에 생성 시각을 채우려고 바로 저장한다 (단가 이력에도 품목 번호가 필요)
        applyPackPrice(item, request.packPrice());
        inventoryPolicyService.getObject().refreshAfterCommit(storeId);
        log.info("품목 등록 storeId={} itemId={}", storeId, item.getId());
        return InventoryItemResponse.from(item);
    }

    /** 품목 목록. name 은 부분 검색 (없으면 전체), active 가 없으면 사용 여부와 관계없이 전체 */
    @Transactional(readOnly = true)
    public Page<InventoryItemResponse> getItems(Long memberId, Long storeId, String name, Boolean active, Pageable pageable) {
        storeService.checkOwner(memberId, storeId);
        String keyword = name == null ? "" : name.strip();
        Page<InventoryItem> items = active == null
                ? inventoryItemRepository.findByStoreIdAndNameContainingIgnoreCase(storeId, keyword, pageable)
                : inventoryItemRepository.findByStoreIdAndActiveAndNameContainingIgnoreCase(storeId, active, keyword, pageable);
        return items.map(InventoryItemResponse::from);
    }

    /** 품목 하나. 없거나 다른 매장 품목이면 404 */
    @Transactional(readOnly = true)
    public InventoryItemResponse getItem(Long memberId, Long storeId, Long itemId) {
        storeService.checkOwner(memberId, storeId);
        return InventoryItemResponse.from(find(storeId, itemId));
    }

    /**
     * 품목 수정. 관리 단위는 바꾸지 않는다. 사용 중 품목끼리 이름이 겹치면 409.
     * 구매 단가를 안 보내면 단가는 그대로 (포장 규격을 바꾸거나 지워도). 보내면 새 포장 규격으로 계산해 바뀌었을 때만 이력을 남긴다
     */
    @Transactional
    public InventoryItemResponse update(Long memberId, Long storeId, Long itemId, InventoryItemUpdateRequest request) {
        storeService.checkOwner(memberId, storeId);
        requirePackSizeForPrice(request.packPrice(), request.packSize());
        InventoryItem item = find(storeId, itemId);
        String name = request.name().strip();
        if (item.isActive() && inventoryItemRepository.existsByStoreIdAndNameAndActiveTrueAndIdNot(storeId, name, itemId)) {
            throw duplicateName(name);
        }
        item.update(name, request.itemType(), request.category(), request.purchaseUnit(), request.packSize());
        applyPackPrice(item, request.packPrice());
        inventoryItemRepository.flush();   // 응답에 수정 시각을 채우려고 바로 반영한다
        log.info("품목 수정 storeId={} itemId={}", storeId, itemId);
        return InventoryItemResponse.from(item);
    }

    /** 사용 중지. 지우지 않는다 (장부 · 레시피가 참조한다). 이미 중지된 품목이면 그대로 둔다 */
    @Transactional
    public void deactivate(Long memberId, Long storeId, Long itemId) {
        storeService.checkOwner(memberId, storeId);
        InventoryItem item = find(storeId, itemId);
        item.deactivate();
        log.info("품목 사용 중지 storeId={} itemId={}", storeId, itemId);
    }

    /**
     * 다시 사용. 그사이 같은 이름의 사용 중 품목을 새로 만들었으면 409. 이미 사용 중인 품목이면 그대로 둔다.
     * 중지한 동안 운영 기준은 중지 당시 값 그대로라 커밋 뒤 매장 기준을 다시 계산한다 (10분 회차는 기준이 있는 품목을 건너뛴다)
     */
    @Transactional
    public void reactivate(Long memberId, Long storeId, Long itemId) {
        storeService.checkOwner(memberId, storeId);
        InventoryItem item = find(storeId, itemId);
        if (item.isActive()) {
            return;
        }
        if (inventoryItemRepository.existsByStoreIdAndNameAndActiveTrueAndIdNot(storeId, item.getName(), itemId)) {
            throw duplicateName(item.getName());
        }
        item.reactivate();
        inventoryPolicyService.getObject().refreshAfterCommit(storeId);
        log.info("품목 다시 사용 storeId={} itemId={}", storeId, itemId);
    }

    /** 품목 구매 설정 (주 거래처 + 구매 설정). 없거나 다른 매장 품목이면 404 */
    @Transactional(readOnly = true)
    public InventoryPurchaseSettingResponse getPurchaseSetting(Long memberId, Long storeId, Long itemId) {
        storeService.checkOwner(memberId, storeId);
        InventoryItem item = find(storeId, itemId);
        Long supplierId = item.getDefaultSupplierId();
        PurchaseSupplierResponse supplier = supplierId == null ? null
                : purchaseSupplierService.getSuppliersByIds(storeId, List.of(supplierId)).get(supplierId);
        return InventoryPurchaseSettingResponse.of(item, supplier);
    }

    /**
     * 품목 구매 설정 저장 (통째로, 비운 칸은 지운다). 주 거래처는 필수이고(비우면 400, #615) 이 매장 거래처여야 한다 (아니면 400).
     * 사용 중지 품목도 저장할 수 있다.
     */
    @Transactional
    public InventoryPurchaseSettingResponse updatePurchaseSetting(Long memberId, Long storeId, Long itemId,
                                                                  InventoryPurchaseSettingRequest request) {
        storeService.checkOwner(memberId, storeId);
        InventoryItem item = find(storeId, itemId);
        Long supplierId = request.defaultSupplierId();
        InventoryPurchaseConfig config = request.purchaseConfig() == null ? null : request.purchaseConfig().toModel();
        if (supplierId == null) {
            // 주요 거래처는 필수다 (#615): 모든 품목이 주 거래처 기준으로 발주 추천을 받는다
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "주요 거래처를 하나 골라 주세요");
        }
        PurchaseSupplierResponse supplier = purchaseSupplierService.getSuppliersByIds(storeId, List.of(supplierId)).get(supplierId);
        if (supplier == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 매장의 거래처가 아닙니다: " + supplierId);
        }
        boolean supplierChanged = !java.util.Objects.equals(item.getDefaultSupplierId(), supplierId);
        item.changePurchaseSetting(supplierId, config);
        inventoryItemRepository.flush();
        if (supplierChanged) {
            inventoryPolicyService.getObject().refreshAfterCommit(storeId);
        }
        log.info("품목 구매 설정 storeId={} itemId={} supplierId={}", storeId, itemId, supplierId);
        return InventoryPurchaseSettingResponse.of(item, supplier);
    }

    // ─── 다른 도메인이 부르는 메서드 (docs/rules/domain.md 도메인 사이 메서드 계약) ───
    // 부르는 쪽이 이미 checkOwner 로 매장 권한을 확인했다고 보고, 여기서는 품목이 그 매장 것인지만 본다.

    /**
     * 품목들이 모두 이 매장 것인지 한 번에 확인한다 (레시피 저장 등). 하나라도 없거나 다른 매장 것이면 400.
     * 같은 id 가 여러 번 와도 한 번으로 센다. 비어 있으면 확인할 것이 없으므로 통과한다.
     * 사용 중지 여부는 보지 않는다.
     */
    @Transactional(readOnly = true)
    public void validateSameStore(Long storeId, Collection<Long> itemIds) {
        Set<Long> ids = distinctIds(itemIds);
        if (ids.isEmpty()) {
            return;
        }
        Set<Long> found = inventoryItemRepository.findByStoreIdAndIdIn(storeId, ids).stream()
                .map(InventoryItem::getId)
                .collect(Collectors.toSet());
        if (!found.containsAll(ids)) {
            Set<Long> missing = new HashSet<>(ids);
            missing.removeAll(found);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 매장의 품목이 아닙니다: " + missing);
        }
    }

    /**
     * 품목 여러 개를 id 로 가져온다 (화면에 이름 · 단위를 보여 줄 때). itemId → 품목.
     * 없거나 다른 매장 품목은 결과에서 빠진다 (예외 없음). 모두 있어야 하면 validateSameStore 를 먼저 부른다.
     */
    @Transactional(readOnly = true)
    public Map<Long, InventoryItemResponse> getItemsByIds(Long storeId, Collection<Long> itemIds) {
        Set<Long> ids = distinctIds(itemIds);
        if (ids.isEmpty()) {
            return Map.of();
        }
        return inventoryItemRepository.findByStoreIdAndIdIn(storeId, ids).stream()
                .collect(Collectors.toMap(InventoryItem::getId, InventoryItemResponse::from));
    }

    /**
     * 품목들의 주 거래처 번호 (발주 필요량이 부른다, #222). itemId → supplierId.
     * 주 거래처가 없는 품목 · 없거나 다른 매장 품목은 빠진다 (예외 없음)
     */
    @Transactional(readOnly = true)
    public Map<Long, Long> defaultSupplierIdsOf(Long storeId, Collection<Long> itemIds) {
        Set<Long> ids = distinctIds(itemIds);
        if (ids.isEmpty()) {
            return Map.of();
        }
        return inventoryItemRepository.findByStoreIdAndIdIn(storeId, ids).stream()
                .filter(item -> item.getDefaultSupplierId() != null)
                .collect(Collectors.toMap(InventoryItem::getId, InventoryItem::getDefaultSupplierId));
    }

    /**
     * 그 거래처를 주 거래처로 둔 품목 수 (거래처 삭제가 부른다, #567). 사용 중지 품목도 센다 (supplier_id 를 참조하므로).
     * 매장 권한은 부르는 쪽이 확인한다
     */
    @Transactional(readOnly = true)
    public long countByDefaultSupplier(Long storeId, Long supplierId) {
        return inventoryItemRepository.countByStoreIdAndDefaultSupplierId(storeId, supplierId);
    }

    /**
     * 품목들의 구매 설정 (발주 제안 맥락 · 검증이 부른다, #305). itemId → purchase_config.
     * 설정이 없는 품목 · 없거나 다른 매장 품목은 빠진다 (예외 없음). 매장 권한은 부르는 쪽이 확인한다
     */
    @Transactional(readOnly = true)
    public Map<Long, InventoryPurchaseConfig> purchaseConfigsOf(Long storeId, Collection<Long> itemIds) {
        Set<Long> ids = distinctIds(itemIds);
        if (ids.isEmpty()) {
            return Map.of();
        }
        return inventoryItemRepository.findByStoreIdAndIdIn(storeId, ids).stream()
                .filter(item -> item.getPurchaseConfig() != null)
                .collect(Collectors.toMap(InventoryItem::getId, InventoryItem::getPurchaseConfig));
    }

    /**
     * validateSameStore 와 같지만 품목 행을 트랜잭션 끝까지 잠근다 (id 순, #314).
     * 단가 이력을 남기고 사본을 맞추는 동안 다른 단가 저장이 사본을 끼어들어 바꾸지 못하게 한다. checkOwner 를 하지 않는다.
     *
     * @throws ResponseStatusException 400: 하나라도 없거나 다른 매장 품목일 때
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockSameStore(Long storeId, Collection<Long> itemIds) {
        Set<Long> ids = distinctIds(itemIds);
        if (ids.isEmpty()) {
            return;
        }
        Set<Long> found = inventoryItemRepository.findByStoreIdAndIdInForUpdate(storeId, ids).stream()
                .map(InventoryItem::getId)
                .collect(Collectors.toSet());
        if (!found.containsAll(ids)) {
            Set<Long> missing = new HashSet<>(ids);
            missing.removeAll(found);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "이 매장의 품목이 아닙니다: " + missing);
        }
    }

    /**
     * 단가 이력의 최신값으로 같은 트랜잭션에서 현재 단가 사본(item.unit_cost)을 맞춘다
     * (#314, MenuCostService.recordReceiptCosts 가 lockSameStore 로 잠근 뒤 부른다). 이 매장 품목만 바꾼다. checkOwner 를 하지 않는다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void changeUnitCosts(Long storeId, Map<Long, BigDecimal> unitCosts) {
        if (unitCosts.isEmpty()) {
            return;
        }
        inventoryItemRepository.findByStoreIdAndIdIn(storeId, unitCosts.keySet())
                .forEach(item -> item.changeUnitCost(unitCosts.get(item.getId())));
    }

    /** 구매 단가는 포장 규격이 있어야 관리 단위 단가로 바꿀 수 있다. 없으면 400 */
    private void requirePackSizeForPrice(BigDecimal packPrice, BigDecimal packSize) {
        if (packPrice != null && packSize == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "포장 규격을 먼저 넣어 주세요");
        }
    }

    /**
     * 구매 단가 → 관리 단위 단가 = packPrice ÷ packSize (소수 넷째 자리 반올림). 지금 단가와 다를 때만
     * 같은 트랜잭션에서 단가 이력(MANUAL, 적용 시작 = 지금)을 남기고 사본을 갱신한다. packPrice 가 없으면 아무것도 하지 않는다.
     */
    private void applyPackPrice(InventoryItem item, BigDecimal packPrice) {
        if (packPrice == null) {
            return;
        }
        BigDecimal unitCost = packPrice.divide(item.getPackSize(), UNIT_COST_SCALE, RoundingMode.HALF_UP);
        if (item.getUnitCost() != null && item.getUnitCost().compareTo(unitCost) == 0) {
            return;
        }
        menuCostService.getObject().recordManualCost(item.getStoreId(), item.getId(), unitCost, Instant.now());
        item.changeUnitCost(unitCost);
        log.info("품목 단가 변경 storeId={} itemId={} unitCost={}", item.getStoreId(), item.getId(), unitCost.toPlainString());
    }

    private Set<Long> distinctIds(Collection<Long> itemIds) {
        if (itemIds == null) {
            return Set.of();
        }
        Set<Long> ids = new HashSet<>(itemIds);
        ids.remove(null);
        return ids;
    }

    private InventoryItem find(Long storeId, Long itemId) {
        return inventoryItemRepository.findByIdAndStoreId(itemId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "품목을 찾을 수 없습니다: " + itemId));
    }

    private ResponseStatusException duplicateName(String name) {
        return new ResponseStatusException(HttpStatus.CONFLICT, "같은 이름의 사용 중인 품목이 있습니다: " + name);
    }
}
