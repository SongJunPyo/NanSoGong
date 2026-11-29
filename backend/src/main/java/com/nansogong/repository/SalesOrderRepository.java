package com.nansogong.repository;

import com.nansogong.model.SalesOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface SalesOrderRepository extends JpaRepository<SalesOrder, Long> {

    /** 같은 POS 연동에서 같은 주문번호로 이미 저장한 주문 (재수신 확인용) */
    Optional<SalesOrder> findByIntegrationIdAndExternalOrderId(Long integrationId, String externalOrderId);

    /**
     * 재수신 반영용: 주문 행을 잠그고 읽는다. 같은 주문의 취소가 동시에 두 번 와도 차례로 반영해서
     * 늦게 끝난 쪽이 더 작은 취소 수량으로 덮어쓰지 않게 한다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from SalesOrder o where o.integrationId = :integrationId and o.externalOrderId = :externalOrderId")
    Optional<SalesOrder> findForUpdate(@Param("integrationId") Long integrationId, @Param("externalOrderId") String externalOrderId);

    /**
     * 재고 차감용: 주문 행을 잠그고 읽는다. 재수신(취소 반영)도 같은 행을 잠그므로,
     * 차감하는 동안 취소 수량이 바뀌어 차감 수량과 환원 기준이 어긋나지 않는다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from SalesOrder o where o.id = :id")
    Optional<SalesOrder> findByIdForUpdate(@Param("id") Long id);
}
