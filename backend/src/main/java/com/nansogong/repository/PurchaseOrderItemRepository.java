package com.nansogong.repository;

import com.nansogong.model.PurchaseOrderItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

public interface PurchaseOrderItemRepository extends JpaRepository<PurchaseOrderItem, Long> {

    /** 발주의 줄 전체 (번호 순) */
    List<PurchaseOrderItem> findByPurchaseOrderIdOrderById(Long purchaseOrderId);

    /**
     * 품목별 입고 예정 (관리 단위): 열린 발주 줄의 (주문 − 도착 합) × units_per_order 를 더한다.
     * 더 받지 않는 줄 · 발주 상태(finishedLineStatuses · finishedOrderStatuses)는 뺀다. 도착 합에는 파손 · 오배송도 들어 있다.
     * 줄마다 남은 수량이 0 아래면(더 많이 도착) 0 으로 본다. 입고 예정이 없는 품목 · 다른 매장 줄은 빠진다.
     * overdueQty = 그 가운데 발주의 도착 예정일(expected_arrival)이 today 보다 앞인 양 (도착 예정일이 없으면 넣지 않는다)
     */
    @Query(value = """
            select l.item_id as itemId,
                   sum(greatest(l.quantity - coalesce(r.arrived, 0), 0) * l.units_per_order) as qty,
                   sum(case when o.expected_arrival < :today
                            then greatest(l.quantity - coalesce(r.arrived, 0), 0) * l.units_per_order else 0 end) as overdueQty
            from purchase_order_item l
            join purchase_order o on o.purchase_order_id = l.purchase_order_id and o.store_id = l.store_id
            left join (select purchase_order_item_id, sum(arrived_qty) as arrived
                       from receipt_item where store_id = :storeId
                       group by purchase_order_item_id) r on r.purchase_order_item_id = l.purchase_order_item_id
            where l.store_id = :storeId
              and l.item_id in (:itemIds)
              and l.line_status not in (:finishedLineStatuses)
              and o.status not in (:finishedOrderStatuses)
            group by l.item_id
            having sum(greatest(l.quantity - coalesce(r.arrived, 0), 0) * l.units_per_order) > 0
            """, nativeQuery = true)
    List<ItemIncomingQty> sumIncomingByItemIds(@Param("storeId") Long storeId, @Param("itemIds") Collection<Long> itemIds,
                                               @Param("finishedLineStatuses") Collection<String> finishedLineStatuses,
                                               @Param("finishedOrderStatuses") Collection<String> finishedOrderStatuses,
                                               @Param("today") LocalDate today);

    interface ItemIncomingQty {
        Long getItemId();
        BigDecimal getQty();
        BigDecimal getOverdueQty();
    }
}
