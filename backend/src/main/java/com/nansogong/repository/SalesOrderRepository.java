package com.nansogong.repository;

import com.nansogong.model.SalesOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface SalesOrderRepository extends JpaRepository<SalesOrder, Long> {

    /** 같은 POS 연동에서 같은 주문번호로 이미 저장한 주문 (재수신 확인용) */
    Optional<SalesOrder> findByIntegrationIdAndExternalOrderId(Long integrationId, String externalOrderId);
}
