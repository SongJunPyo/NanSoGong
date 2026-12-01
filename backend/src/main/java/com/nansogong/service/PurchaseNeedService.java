package com.nansogong.service;

import com.nansogong.dto.InventoryStockSummaryResponse;
import com.nansogong.dto.PurchaseNeedResponse;
import com.nansogong.dto.PurchaseSupplierResponse;
import com.nansogong.model.InventoryStockStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 발주 필요 품목 · 수량 (구현-3-3 발주 수량, UF-12 1단계, #222). 계산은 {@link PurchaseNeedCalculator}, 저장하지 않는다.
 * 재고(추정 재고 · 입고 예정 · 상태 · 기준)는 재고 쪽 계약 activeStockSummaries, 주 거래처 번호는 defaultSupplierIdsOf,
 * 거래처 정보는 getSuppliersByIds, 도착 예정일이 지난 입고 예정은 overdueIncomingQtyOf 로 읽는다.
 * REPEATABLE_READ 한 트랜잭션: 재고 · 입고 예정 · 거래처를 같은 시점으로 본다 (입고 확정 직후 같은 양을 두 번 세지 않게).
 * "언제까지 발주"(소진 예상일 − 배송 기간)는 #118 2단계 뒤에 더한다. 지금은 SHORTAGE = 지금 발주.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class PurchaseNeedService {

    /** 목록에 넣는 상태: 부족 + 먼저 할 일(초기 재고 · 실사)이 있는 품목. 기준 산정 전 · 여유는 넣지 않는다 */
    private static final Set<InventoryStockStatus> LISTED =
            EnumSet.of(InventoryStockStatus.SHORTAGE, InventoryStockStatus.NOT_INITIALIZED, InventoryStockStatus.CHECK_NEEDED);

    private final StoreService storeService;
    private final InventoryStockService inventoryStockService;
    private final InventoryItemService inventoryItemService;
    private final PurchaseSupplierService purchaseSupplierService;
    private final PurchaseOrderService purchaseOrderService;

    /**
     * 화면용 발주 필요 목록 (사용 중 품목). 필요량을 계산한 품목이 먼저, 그다음 사유가 있는 품목, 같은 무리 안에서는 이름 순.
     * 남의 매장이면 403
     */
    public List<PurchaseNeedResponse> getNeeds(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        List<InventoryStockSummaryResponse> listed = inventoryStockService.activeStockSummaries(storeId).stream()
                .filter(stock -> LISTED.contains(stock.status()))
                .toList();
        return build(storeId, listed).stream()
                .sorted(Comparator.comparing(need -> need.needQty() == null))   // 정렬이 안정적이라 이름 순은 유지된다
                .toList();
    }

    /**
     * 계약 (발주 제안 맥락 P3): 고른 품목의 필요량. 상태와 관계없이 계산한다 (여유면 필요량 0).
     * 사용 중지 · 없거나 다른 매장 품목은 빠진다. 이름 순. 매장 권한은 부르는 쪽이 확인한다
     */
    public List<PurchaseNeedResponse> needsOf(Long storeId, Collection<Long> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            return List.of();
        }
        Set<Long> ids = Set.copyOf(itemIds.stream().filter(Objects::nonNull).toList());
        return build(storeId, inventoryStockService.activeStockSummaries(storeId).stream()
                .filter(stock -> ids.contains(stock.itemId()))
                .toList());
    }

    private List<PurchaseNeedResponse> build(Long storeId, List<InventoryStockSummaryResponse> stocks) {
        if (stocks.isEmpty()) {
            return List.of();
        }
        Map<Long, Long> supplierIdByItem = inventoryItemService.defaultSupplierIdsOf(storeId,
                stocks.stream().map(InventoryStockSummaryResponse::itemId).toList());
        Map<Long, PurchaseSupplierResponse> suppliers = purchaseSupplierService.getSuppliersByIds(storeId, supplierIdByItem.values());
        Map<Long, BigDecimal> overdueByItem = purchaseOrderService.overdueIncomingQtyOf(storeId,
                stocks.stream().map(InventoryStockSummaryResponse::itemId).toList());
        return stocks.stream().map(stock -> {
            PurchaseSupplierResponse supplier = suppliers.get(supplierIdByItem.get(stock.itemId()));
            BigDecimal overdue = overdueByItem.getOrDefault(stock.itemId(), BigDecimal.ZERO);
            return PurchaseNeedResponse.of(stock, overdue, supplier, PurchaseNeedCalculator.calculate(stock.status(),
                    stock.estimatedQty(), stock.incomingQty(), overdue, stock.targetQty(), stock.packSize(), supplier != null));
        }).toList();
    }
}
