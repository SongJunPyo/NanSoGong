package com.nansogong.service;

import com.nansogong.dto.InventorySaleCost;
import com.nansogong.dto.InventorySaleCostQuery;
import com.nansogong.model.InventorySaleCostStatus;
import com.nansogong.model.InventoryTransaction;
import com.nansogong.model.InventoryTransactionType;
import com.nansogong.repository.InventoryTransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 판매 항목별 재료 원가 (#146, 매출 쪽 원가율 · 예상 이익용). 재고 장부의 판매 차감 · 취소 환원 행만 읽는다.
 * 매장 권한은 부르는 쪽이 확인한다 (서버 안 계약, docs/rules/domain.md 도메인 사이 메서드 계약).
 */
@Service
@RequiredArgsConstructor
public class InventoryCostService {

    /** IN 목록 한 번에 넣는 판매 항목 수. 조회 기간이 최대 366일이라 한 번에 다 넣지 않는다 */
    static final int CHUNK_SIZE = 1000;

    private static final List<InventoryTransactionType> SALE_TYPES =
            List.of(InventoryTransactionType.SALE, InventoryTransactionType.CANCEL);

    private final InventoryTransactionRepository inventoryTransactionRepository;

    /**
     * 판매 항목들의 판매 차감 · 취소 환원 장부가 마지막으로 생긴 시각 (#289).
     * 발생 시각이 아니라 생성 시각(createdAt)을 쓴다. 빈 목록 · 이 매장의 해당 장부 없음은 null.
     * 개수 제한 없이 받고 CHUNK_SIZE 개씩 나눠 조회한다. 매장 권한은 부르는 쪽이 확인한다.
     */
    @Transactional(readOnly = true)
    public Instant lastCostChangedAt(Long storeId, Collection<Long> salesOrderItemIds) {
        List<Long> ids = salesOrderItemIds.stream().distinct().toList();
        Instant latest = null;
        for (int from = 0; from < ids.size(); from += CHUNK_SIZE) {
            List<Long> chunk = ids.subList(from, Math.min(from + CHUNK_SIZE, ids.size()));
            Instant changedAt = inventoryTransactionRepository.findLastCostChangedAt(storeId, chunk, SALE_TYPES);
            if (changedAt != null && (latest == null || changedAt.isAfter(latest))) {
                latest = changedAt;
            }
        }
        return latest;
    }

    /**
     * 판매 항목별 재료 원가 → Map&lt;salesOrderItemId, InventorySaleCost&gt;.
     * 다른 매장 · 없는 항목 · 장부가 없는데 전부 취소도 아닌 항목은 결과에서 빠진다 (부르는 쪽은 미확인으로 본다).
     * 개수 제한 없이 받고 CHUNK_SIZE 개씩 나눠 조회한다. 장부는 읽기만 한다.
     */
    @Transactional(readOnly = true)
    public Map<Long, InventorySaleCost> saleCosts(Long storeId, List<InventorySaleCostQuery> queries) {
        List<Long> ids = queries.stream().map(InventorySaleCostQuery::salesOrderItemId).distinct().toList();
        Map<Long, List<InventoryTransaction>> rowsByItem = new HashMap<>();
        for (int from = 0; from < ids.size(); from += CHUNK_SIZE) {
            List<Long> chunk = ids.subList(from, Math.min(from + CHUNK_SIZE, ids.size()));
            inventoryTransactionRepository.findByStoreIdAndSalesOrderItemIdInAndTxnTypeIn(storeId, chunk, SALE_TYPES)
                    .forEach(t -> rowsByItem.computeIfAbsent(t.getSalesOrderItemId(), k -> new ArrayList<>()).add(t));
        }

        Map<Long, InventorySaleCost> result = new HashMap<>();
        for (InventorySaleCostQuery query : queries) {
            judge(query, rowsByItem.getOrDefault(query.salesOrderItemId(), List.of()))
                    .ifPresent(cost -> result.put(query.salesOrderItemId(), cost));
        }
        return result;
    }

    /**
     * 판매 항목 1줄의 장부 행(판매 차감 · 취소 환원)으로 원가를 판정한다. 위에서부터 먼저 맞는 것.
     * 1. 판매 차감 행 없음: 전부 취소된 판매(차감 23)면 CONFIRMED 0, 아니면 빈 값 (다른 매장 · 없는 항목 · 자료 이상)
     * 2. 수량이 0 이 아닌 판매 차감 행에 단가가 없음 → NO_UNIT_COST
     * 3. 지금 누적 취소 > 장부에 환원한 누적 취소 (가장 큰 CANCEL:{id}:{n}, 없으면 0) → CANCEL_PENDING
     * 4. 그 밖 → CONFIRMED, −Σ(qty_delta × unit_cost). 장부 쪽 누적 취소가 더 크면(부르는 쪽이 읽은 뒤 바뀜) 장부 기준
     */
    static Optional<InventorySaleCost> judge(InventorySaleCostQuery query, List<InventoryTransaction> rows) {
        Map<InventoryTransactionType, List<InventoryTransaction>> byType =
                rows.stream().collect(Collectors.groupingBy(InventoryTransaction::getTxnType));
        List<InventoryTransaction> sales = byType.getOrDefault(InventoryTransactionType.SALE, List.of());
        List<InventoryTransaction> cancels = byType.getOrDefault(InventoryTransactionType.CANCEL, List.of());

        if (sales.isEmpty()) {
            return query.canceledQuantity() == query.quantity()
                    ? Optional.of(InventorySaleCost.confirmed(BigDecimal.ZERO))
                    : Optional.empty();
        }
        // 지금 판매 차감은 사용량 0 인 품목을 쓰지 않지만(usageOf), 데모 데이터처럼 0 행이 있어도 원가와 상관없으니 보지 않는다
        boolean missingCost = sales.stream().anyMatch(t -> t.getQtyDelta().signum() != 0 && t.getUnitCost() == null);
        if (missingCost) {
            return Optional.of(InventorySaleCost.unconfirmed(InventorySaleCostStatus.NO_UNIT_COST));
        }
        int applied = cancels.stream().mapToInt(InventoryTransaction::cumulativeCanceled).max().orElse(0);
        if (query.canceledQuantity() > applied) {
            return Optional.of(InventorySaleCost.unconfirmed(InventorySaleCostStatus.CANCEL_PENDING));
        }
        BigDecimal cost = rows.stream()
                .filter(t -> t.getUnitCost() != null)
                .map(t -> t.getQtyDelta().multiply(t.getUnitCost()))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .negate();
        return Optional.of(InventorySaleCost.confirmed(cost));
    }
}
