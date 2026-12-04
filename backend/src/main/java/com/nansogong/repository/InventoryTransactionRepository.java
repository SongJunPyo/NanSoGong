package com.nansogong.repository;

import com.nansogong.model.InventoryTransaction;
import com.nansogong.model.InventoryTransactionType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface InventoryTransactionRepository extends JpaRepository<InventoryTransaction, Long> {

    /**
     * 기준 시각 초과 ~ upTo 이하에 발생한 변동량 합. 변동이 없으면 null.
     * 기준 시각 이전 · 같은 시각의 변동은 기준 수량에 이미 포함된 것으로 보고 더하지 않는다 (늦게 들어온 것도 마찬가지).
     */
    @Query("""
            select sum(t.qtyDelta) from InventoryTransaction t
            where t.itemId = :itemId and t.occurredAt > :after and t.occurredAt <= :upTo
            """)
    BigDecimal sumQtyDeltaBetween(@Param("itemId") Long itemId, @Param("after") Instant after, @Param("upTo") Instant upTo);

    /** 같은 중복 방지 키로 이미 기록한 변동 (재요청이면 이 행을 돌려준다) */
    Optional<InventoryTransaction> findByIdempotencyKeyAndItemId(String idempotencyKey, Long itemId);

    /**
     * 재고 현황용: 매장 품목마다 (asOf 이하 가장 최근 기준 시각 초과 ~ asOf 이하) 변동량 합.
     * sumQtyDeltaBetween 을 품목 수만큼 부르지 않으려고 한 번에 계산한다. 변동이 없는 품목은 빠진다.
     */
    @Query("""
            select t.itemId as itemId, sum(t.qtyDelta) as qty
            from InventoryTransaction t, InventoryStockCount c
            where c.storeId = :storeId and t.itemId = c.itemId
              and c.countedAt = (select max(c2.countedAt) from InventoryStockCount c2
                                 where c2.itemId = c.itemId and c2.countedAt <= :asOf)
              and t.occurredAt > c.countedAt and t.occurredAt <= :asOf
            group by t.itemId
            """)
    List<ItemQtySum> sumChangeSinceLatestBaseByStoreId(@Param("storeId") Long storeId, @Param("asOf") Instant asOf);

    /**
     * 재고 현황용: 매장 품목마다 asOf 이하 마지막 변동 발생 시각. 변동이 없는 품목은 빠진다.
     * 품목마다 (item_id, occurred_at) 인덱스에서 마지막 한 줄만 읽는다 (#443). 매장 장부 전체를 group by 하지 않는다
     */
    @Query("""
            select i.id as itemId,
                   (select max(t.occurredAt) from InventoryTransaction t
                    where t.itemId = i.id and t.occurredAt <= :asOf) as lastAt
            from InventoryItem i
            where i.storeId = :storeId
              and exists (select 1 from InventoryTransaction t2 where t2.itemId = i.id and t2.occurredAt <= :asOf)
            """)
    List<ItemLastChange> findLastChangeByStoreId(@Param("storeId") Long storeId, @Param("asOf") Instant asOf);

    /** 판매 항목 하나가 만든 장부 행 (판매 차감 · 취소 환원). id 순 */
    List<InventoryTransaction> findBySalesOrderItemIdAndTxnTypeOrderById(Long salesOrderItemId, InventoryTransactionType txnType);

    /** 매장의 판매 항목 여러 개가 만든 장부 행 (InventoryCostService.saleCosts). 다른 매장 행은 빠진다 */
    List<InventoryTransaction> findByStoreIdAndSalesOrderItemIdInAndTxnTypeIn(
            Long storeId, Collection<Long> salesOrderItemIds, Collection<InventoryTransactionType> txnTypes);

    /** 판매 항목들의 원가 장부 마지막 생성 시각. 발생 시각이 과거인 지연 차감 · 환원도 새 변경으로 잡는다 */
    @Query("""
            select max(t.createdAt) from InventoryTransaction t
            where t.storeId = :storeId and t.salesOrderItemId in :salesOrderItemIds
              and t.txnType in :txnTypes
            """)
    Instant findLastCostChangedAt(@Param("storeId") Long storeId,
                                  @Param("salesOrderItemIds") Collection<Long> salesOrderItemIds,
                                  @Param("txnTypes") Collection<InventoryTransactionType> txnTypes);

    /** keys 중 이미 장부에 있는 키 (품목 무관, 중복 가능). 취소 환원을 이미 반영했는지 잠그기 전에 한 번에 확인한다 */
    @Query("select t.idempotencyKey from InventoryTransaction t where t.idempotencyKey in :keys")
    List<String> findIdempotencyKeysIn(@Param("keys") Collection<String> keys);

    /** 품목의 장부 기록. 정렬은 Pageable 로 (기본: 발생 시각 최신순) */
    Page<InventoryTransaction> findByItemId(Long itemId, Pageable pageable);

    /**
     * 부족 기준 오차 표본용 (#327): 매장 품목의 한국 날짜별 판매 소모량 (판매 차감 − 취소 환원, 양수가 소모).
     * from 이상 to 미만 발생분. 행 = [item_id(Long), 날짜(LocalDate), 소모량(BigDecimal)]. 소모가 없는 날은 빠진다
     */
    @Query(value = """
            select t.item_id, cast(t.occurred_at at time zone 'Asia/Seoul' as date) as day, -sum(t.qty_delta) as qty
            from inventory_transaction t
            where t.store_id = :storeId and t.txn_type in ('SALE', 'CANCEL')
              and t.occurred_at >= :from and t.occurred_at < :to
            group by t.item_id, day
            """, nativeQuery = true)
    List<Object[]> sumDailyUseByStore(@Param("storeId") Long storeId, @Param("from") Instant from, @Param("to") Instant to);

    /**
     * 매장 품목마다 첫 판매 차감 발생 시각 (#327: 그 전 날은 소모 0 이 아니라 기록이 없는 날).
     * 전체 기간에서 찾는다: 창 앞 하루만 보면 띄엄띄엄 팔리는 품목(그날 판매 없음)을 창 안에서 처음 팔린 품목으로 잘못 본다
     */
    @Query("""
            select t.itemId as itemId, min(t.occurredAt) as firstAt
            from InventoryTransaction t
            where t.storeId = :storeId and t.txnType = com.nansogong.model.InventoryTransactionType.SALE
            group by t.itemId
            """)
    List<ItemFirstSale> findFirstSaleByStoreId(@Param("storeId") Long storeId);

    interface ItemQtySum {
        Long getItemId();
        BigDecimal getQty();
    }

    interface ItemLastChange {
        Long getItemId();
        Instant getLastAt();
    }

    interface ItemFirstSale {
        Long getItemId();
        Instant getFirstAt();
    }
}
