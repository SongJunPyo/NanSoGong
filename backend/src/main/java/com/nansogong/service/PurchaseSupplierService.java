package com.nansogong.service;

import com.nansogong.dto.PurchaseSupplierCreateRequest;
import com.nansogong.dto.PurchaseSupplierResponse;
import com.nansogong.dto.PurchaseSupplierUpdateRequest;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.repository.PurchaseOrderRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 거래처 관리 (#189): 목록 · 상세 · 등록 · 수정, 그리고 다른 도메인이 부르는 계약 메서드.
 * 화면용 메서드는 맨 앞에서 StoreService.checkOwner 로 내 매장인지 확인한다 (남의 매장이면 403).
 * 삭제는 없다: 발주 · 품목(주 거래처)이 supplier_id 를 참조한다.
 *
 * TODO(예외): 공용 BusinessException · GlobalExceptionHandler 가 생기면 ResponseStatusException 을 업무 예외로 바꾼다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PurchaseSupplierService {

    private final StoreService storeService;
    private final PurchaseSupplierRepository purchaseSupplierRepository;
    /** 직접 발주 등록과 같은 매장 잠금(lockManualOrder)을 쓰려고 받는다: 이름으로 거래처를 만드는 두 경로가 겹치지 않게 */
    private final PurchaseOrderRepository purchaseOrderRepository;
    /**
     * 배송 기간을 바꾸면 재고 운영 기준을 다시 계산한다 (재고 쪽 계약, #118 보완). 기준 산정이 이 서비스(leadTimeDaysOf)를 불러서 쓸 때 꺼낸다
     */
    private final ObjectProvider<InventoryPolicyService> inventoryPolicyService;

    /** 거래처 목록. name 은 부분 검색 (없으면 전체) */
    public Page<PurchaseSupplierResponse> getSuppliers(Long memberId, Long storeId, String name, Pageable pageable) {
        storeService.checkOwner(memberId, storeId);
        String keyword = name == null ? "" : name.strip();
        return purchaseSupplierRepository.findByStoreIdAndNameContainingIgnoreCase(storeId, keyword, pageable)
                .map(PurchaseSupplierResponse::from);
    }

    /** 거래처 하나. 없거나 다른 매장 거래처면 404 */
    public PurchaseSupplierResponse getSupplier(Long memberId, Long storeId, Long supplierId) {
        storeService.checkOwner(memberId, storeId);
        return PurchaseSupplierResponse.from(find(storeId, supplierId));
    }

    /**
     * 거래처 등록 (REGISTERED). 앞뒤 공백을 지운 이름이 같은 매장에 이미 있으면 409.
     * 직접 발주 등록과 같은 매장 잠금 안에서 확인 · 저장해서, 동시에 두 번 눌러도 같은 이름이 둘 생기지 않는다.
     */
    @Transactional
    public PurchaseSupplierResponse create(Long memberId, Long storeId, PurchaseSupplierCreateRequest request) {
        storeService.checkOwner(memberId, storeId);
        String name = request.name().strip();
        purchaseOrderRepository.lockManualOrder(storeId);
        if (purchaseSupplierRepository.existsByStoreIdAndName(storeId, name)) {
            throw duplicateName(name);
        }
        PurchaseSupplier supplier = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.register(
                storeId, name, request.orderChannel(), blankToNull(request.contact()), request.leadTimeDays()));
        log.info("거래처 등록 storeId={} supplierId={}", storeId, supplier.getId());
        return PurchaseSupplierResponse.from(supplier);
    }

    /**
     * 거래처 수정 (보낸 값으로 통째로, 비운 칸은 지운다). 없거나 다른 매장 거래처면 404.
     * 이름을 다른 거래처와 같게 바꾸면 409. 이름을 그대로 두면 확인하지 않는다 (이미 같은 이름이 둘 있어도 다른 칸은 고칠 수 있게).
     */
    @Transactional
    public PurchaseSupplierResponse update(Long memberId, Long storeId, Long supplierId, PurchaseSupplierUpdateRequest request) {
        storeService.checkOwner(memberId, storeId);
        String name = request.name().strip();
        purchaseOrderRepository.lockManualOrder(storeId);
        PurchaseSupplier supplier = find(storeId, supplierId);
        if (!supplier.getName().equals(name) && purchaseSupplierRepository.existsByStoreIdAndNameAndIdNot(storeId, name, supplierId)) {
            throw duplicateName(name);
        }
        boolean leadTimeChanged = !Objects.equals(supplier.getLeadTimeDays(), request.leadTimeDays());
        supplier.update(name, request.orderChannel(), blankToNull(request.contact()), request.leadTimeDays());
        purchaseSupplierRepository.flush();   // 응답에 수정 시각을 채우려고 바로 반영한다
        if (leadTimeChanged) {
            inventoryPolicyService.getObject().refreshAfterCommit(storeId);
        }
        log.info("거래처 수정 storeId={} supplierId={}", storeId, supplierId);
        return PurchaseSupplierResponse.from(supplier);
    }

    // ─── 다른 도메인이 부르는 메서드 (docs/rules/domain.md 도메인 사이 메서드 계약) ───
    // 부르는 쪽이 이미 checkOwner 로 매장 권한을 확인했다고 보고, 여기서는 거래처가 그 매장 것인지만 본다.

    /**
     * 거래처 여러 개를 id 로 가져온다 (품목 구매 설정 · 발주 필요량 · 발주 제안이 이름 · 주문 방식 · 배송 기간을 읽을 때).
     * supplierId → 거래처. 없거나 다른 매장 거래처는 결과에서 빠진다 (예외 없음). null id 는 무시한다.
     */
    public Map<Long, PurchaseSupplierResponse> getSuppliersByIds(Long storeId, Collection<Long> supplierIds) {
        if (supplierIds == null) {
            return Map.of();
        }
        Set<Long> ids = new HashSet<>(supplierIds);
        ids.remove(null);
        if (ids.isEmpty()) {
            return Map.of();
        }
        return purchaseSupplierRepository.findByStoreIdAndIdIn(storeId, ids).stream()
                .collect(Collectors.toMap(PurchaseSupplier::getId, PurchaseSupplierResponse::from));
    }

    /**
     * 거래처별 배송 기간(주문부터 도착까지 기본 일수). 재고 운영 기준(#118)의 L.
     * 없거나 다른 매장 거래처 · 값이 비었거나 음수인 거래처는 빠진다 (모르는 값을 0일로 보지 않는다).
     */
    public Map<Long, Integer> leadTimeDaysOf(Long storeId, Collection<Long> supplierIds) {
        if (supplierIds.isEmpty()) {
            return Map.of();
        }
        return purchaseSupplierRepository.findByStoreIdAndIdIn(storeId, supplierIds).stream()
                .filter(supplier -> supplier.getLeadTimeDays() != null && supplier.getLeadTimeDays() >= 0)
                .collect(Collectors.toMap(PurchaseSupplier::getId, PurchaseSupplier::getLeadTimeDays));
    }

    private PurchaseSupplier find(Long storeId, Long supplierId) {
        return purchaseSupplierRepository.findByIdAndStoreId(supplierId, storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "거래처를 찾을 수 없습니다: " + supplierId));
    }

    private static ResponseStatusException duplicateName(String name) {
        return new ResponseStatusException(HttpStatus.CONFLICT, "같은 이름의 거래처가 이미 있습니다: " + name);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
