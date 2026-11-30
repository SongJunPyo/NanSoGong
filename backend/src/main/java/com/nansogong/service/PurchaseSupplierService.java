package com.nansogong.service;

import com.nansogong.model.PurchaseSupplier;
import com.nansogong.repository.PurchaseSupplierRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 거래처 계약 메서드 (다른 도메인이 부른다). 매장 권한(checkOwner)은 부르는 쪽이 확인한다.
 * 거래처 등록 · 수정 API 는 거래처 관리 기능에서 만든다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PurchaseSupplierService {

    private final PurchaseSupplierRepository purchaseSupplierRepository;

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
}
