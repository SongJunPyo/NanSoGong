package com.nansogong.repository;

import com.nansogong.dto.SalesCanceledItem;
import com.nansogong.model.SalesDeductStatus;
import com.nansogong.model.SalesOrderItem;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface SalesOrderItemRepository extends JpaRepository<SalesOrderItem, Long> {

    /** 주문의 항목들 (줄 번호 순) */
    List<SalesOrderItem> findBySalesOrderIdOrderByLineNo(Long salesOrderId);

    /**
     * 항목이 속한 주문 번호만 조회한다 (항목 엔티티를 불러오지 않는다).
     * 재고 차감이 주문 행을 잠그기 전에 쓴다: 잠그기 전에 엔티티를 불러오면 옛 취소 수량이 남는다 (SalesService.getItemForDeduct).
     */
    @Query("select i.salesOrderId from SalesOrderItem i where i.id = :id")
    Optional<Long> findSalesOrderIdById(@Param("id") Long id);

    /** 차감 상태가 status 이고 번호가 afterId 보다 큰 항목 번호 (재고 차감 작업이 번호 순으로 넘겨 가며 처리). 정렬 · 개수는 Pageable 로 */
    @Query("select i.id from SalesOrderItem i where i.deductStatus = :status and i.id > :afterId")
    List<Long> findIdsByDeductStatus(@Param("status") SalesDeductStatus status, @Param("afterId") Long afterId,
                                     Pageable pageable);

    /**
     * 차감이 끝났고(DONE) 취소가 있으며 since 이후에 바뀐 항목 중 번호가 afterId 보다 큰 것. 취소 환원 작업이 번호 순으로 넘겨 가며 쓴다.
     * 정렬(번호 순) · 개수는 Pageable 로
     */
    @Query("""
            select new com.nansogong.dto.SalesCanceledItem(i.id, i.canceledQuantity) from SalesOrderItem i
            where i.deductStatus = com.nansogong.model.SalesDeductStatus.DONE
              and i.canceledQuantity > 0 and i.updatedAt >= :since and i.id > :afterId
            """)
    List<SalesCanceledItem> findDoneWithCancelSince(@Param("since") Instant since, @Param("afterId") Long afterId,
                                                    Pageable pageable);
}
