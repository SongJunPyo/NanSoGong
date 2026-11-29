package com.nansogong.repository;

import com.nansogong.model.SalesOrderItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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
}
