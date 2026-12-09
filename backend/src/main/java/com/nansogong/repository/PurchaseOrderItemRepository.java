package com.nansogong.repository;

import com.nansogong.model.PurchaseOrderItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PurchaseOrderItemRepository extends JpaRepository<PurchaseOrderItem, Long> {

    /** 발주의 줄 전체 (번호 순) */
    List<PurchaseOrderItem> findByPurchaseOrderIdOrderById(Long purchaseOrderId);

    /** 여러 발주의 줄 (발주 · 번호 순, 쇼핑몰 주문 대기 목록용) */
    List<PurchaseOrderItem> findByPurchaseOrderIdInOrderByPurchaseOrderIdAscIdAsc(Collection<Long> purchaseOrderIds);

    /** 그 승인으로 만든 주문 대기 줄 (#464, 승인 하나에 줄 하나). 없으면 빈 값 */
    Optional<PurchaseOrderItem> findByStoreIdAndApprovalId(Long storeId, Long approvalId);

    /** 매장 발주 줄 전체의 마지막 변경 시각. 줄이 없으면 null */
    @Query("select max(i.updatedAt) from PurchaseOrderItem i where i.storeId = :storeId")
    Instant findLastChangedAt(@Param("storeId") Long storeId);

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

    /**
     * 같은 거래처에서 품목마다 가장 최근 발주 줄의 관리 단위당 단가 (unit_price ÷ units_per_order, 반올림은 부르는 쪽).
     * 취소한 발주는 뺀다. 최근 = 주문 시각(없으면 만든 시각) → 줄 번호 순. 그 거래처 발주가 없는 품목은 빠진다 (#305 가격 상승률 기준)
     * 실제로 사지 않은 줄도 뺀다 (#423): 결과 입력 전 단골 가게 주문 대기 줄 · 단가 없는 줄 · "주문 안 함"으로 끝난 줄
     */
    @Query(value = """
            select distinct on (l.item_id) l.item_id as itemId, l.unit_price / l.units_per_order as unitPrice
            from purchase_order_item l
            join purchase_order o on o.purchase_order_id = l.purchase_order_id and o.store_id = l.store_id
            where l.store_id = :storeId
              and o.supplier_id = :supplierId
              and l.item_id in (:itemIds)
              and o.status <> 'CANCELED'
              and l.unit_price is not null
              and not (o.order_method = 'MANUAL' and o.status = 'READY_TO_SEND')
              and not (l.line_status = 'CLOSED_REMAINING' and l.close_reason = '주문 안 함')
            order by l.item_id, coalesce(o.ordered_at, o.created_at) desc, l.purchase_order_item_id desc
            """, nativeQuery = true)
    List<ItemUnitPrice> findLastUnitPrices(@Param("storeId") Long storeId, @Param("supplierId") Long supplierId,
                                           @Param("itemIds") Collection<Long> itemIds);

    interface ItemUnitPrice {
        Long getItemId();
        BigDecimal getUnitPrice();
    }

    interface ItemIncomingQty {
        Long getItemId();
        BigDecimal getQty();
        BigDecimal getOverdueQty();
    }
}
