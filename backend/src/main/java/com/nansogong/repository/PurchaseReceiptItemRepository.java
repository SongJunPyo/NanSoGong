package com.nansogong.repository;

import com.nansogong.model.PurchaseReceiptItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

public interface PurchaseReceiptItemRepository extends JpaRepository<PurchaseReceiptItem, Long> {

    /** 같은 확정 요청으로 이미 저장한 입고 확인 (재요청이면 이 행들로 처음 결과를 만든다) */
    List<PurchaseReceiptItem> findByIdempotencyKeyIn(Collection<String> idempotencyKeys);

    /** 발주 줄마다 지금까지 입고 확인 합계 (구매 단위). 입고가 없는 줄은 빠진다 */
    @Query("""
            select r.purchaseOrderItemId as purchaseOrderItemId, sum(r.arrivedQty) as arrivedQty,
                   sum(r.normalQty) as normalQty, sum(r.damagedQty) as damagedQty, sum(r.wrongQty) as wrongQty
            from PurchaseReceiptItem r
            where r.purchaseOrderItemId in :purchaseOrderItemIds
            group by r.purchaseOrderItemId
            """)
    List<LineReceiptSum> sumByPurchaseOrderItemIds(@Param("purchaseOrderItemIds") Collection<Long> purchaseOrderItemIds);

    interface LineReceiptSum {
        Long getPurchaseOrderItemId();
        BigDecimal getArrivedQty();
        BigDecimal getNormalQty();
        BigDecimal getDamagedQty();
        BigDecimal getWrongQty();
    }
}
