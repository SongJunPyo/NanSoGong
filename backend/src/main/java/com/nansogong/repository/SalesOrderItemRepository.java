package com.nansogong.repository;

import com.nansogong.model.SalesOrderItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SalesOrderItemRepository extends JpaRepository<SalesOrderItem, Long> {

    /** 주문의 항목들 (줄 번호 순) */
    List<SalesOrderItem> findBySalesOrderIdOrderByLineNo(Long salesOrderId);
}
