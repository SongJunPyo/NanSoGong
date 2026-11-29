package com.nansogong.repository;

import com.nansogong.model.PurchaseOrderItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PurchaseOrderItemRepository extends JpaRepository<PurchaseOrderItem, Long> {

    /** 발주의 줄 전체 (번호 순) */
    List<PurchaseOrderItem> findByPurchaseOrderIdOrderById(Long purchaseOrderId);
}
