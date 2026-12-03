package com.nansogong.repository;

import com.nansogong.model.ItemCost;
import com.nansogong.model.ItemCostSource;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ItemCostRepository extends JpaRepository<ItemCost, Long> {

    /** at 시각에 적용되는 단가 (그 시각 이전 것 중 가장 최근) */
    Optional<ItemCost> findFirstByItemIdAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(Long itemId, Instant at);

    /** 매장 품목별로 at 시각에 적용되는 단가 하나씩 (품목 수만큼 조회하지 않게 한 번에). 단가 기록이 없는 품목은 빠진다 */
    @Query(value = """
            SELECT DISTINCT ON (item_id) *
            FROM item_cost
            WHERE store_id = :storeId AND effective_from <= :at
            ORDER BY item_id, effective_from DESC, item_cost_id DESC
            """, nativeQuery = true)
    List<ItemCost> findLatestByStoreId(@Param("storeId") Long storeId, @Param("at") Instant at);

    /** 위와 같지만 지정한 품목만 (MenuCostService.unitCostsAt). 단가 기록이 없거나 다른 매장 품목은 빠진다 */
    @Query(value = """
            SELECT DISTINCT ON (item_id) *
            FROM item_cost
            WHERE store_id = :storeId AND item_id IN (:itemIds) AND effective_from <= :at
            ORDER BY item_id, effective_from DESC, item_cost_id DESC
            """, nativeQuery = true)
    List<ItemCost> findLatestByStoreIdAndItemIds(@Param("storeId") Long storeId, @Param("itemIds") Collection<Long> itemIds,
                                                 @Param("at") Instant at);

    /**
     * 지정한 품목별 가장 최근 단가 (적용 시작이 가장 늦은 것, 시각 조건 없음). 현재 단가 사본(item.unit_cost)을 맞출 때 쓴다.
     * 서버마다 시계가 조금 달라도 방금 남긴 직접 입력 단가를 빼먹지 않게 "지금 이하" 조건을 두지 않는다
     */
    @Query(value = """
            SELECT DISTINCT ON (item_id) *
            FROM item_cost
            WHERE store_id = :storeId AND item_id IN (:itemIds)
            ORDER BY item_id, effective_from DESC, item_cost_id DESC
            """, nativeQuery = true)
    List<ItemCost> findNewestByStoreIdAndItemIds(@Param("storeId") Long storeId, @Param("itemIds") Collection<Long> itemIds);

    /** 같은 품목에 같은 적용 시각 단가가 있는지 (UNIQUE (item_id, effective_from)) */
    boolean existsByItemIdAndEffectiveFrom(Long itemId, Instant effectiveFrom);

    /** 이미 기록한 근거 레코드 (입고 단가면 입고 품목 번호). 같은 입고를 두 번 기록하지 않게 한다 */
    @Query("SELECT c.refId FROM ItemCost c WHERE c.source = :source AND c.refId IN :refIds")
    List<Long> findRefIds(@Param("source") ItemCostSource source, @Param("refIds") Collection<Long> refIds);
}
