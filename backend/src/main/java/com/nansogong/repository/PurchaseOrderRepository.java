package com.nansogong.repository;

import com.nansogong.model.PurchaseOrder;
import com.nansogong.model.PurchaseOrderStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.Optional;

public interface PurchaseOrderRepository extends JpaRepository<PurchaseOrder, Long> {

    /** 매장의 발주 하나. 다른 매장 발주면 비어 있다 */
    Optional<PurchaseOrder> findByIdAndStoreId(Long purchaseOrderId, Long storeId);

    /**
     * 입고 확정용: 발주 행을 잠그고 읽는다 (SELECT … FOR UPDATE). 같은 발주의 입고 확정이 동시에 와도 차례로 처리해서
     * 남은 수량 검사가 어긋나지 않고 (둘 다 남은 10팩을 보고 10팩씩 받는 일), 같은 키의 재요청은 앞 요청의 결과를 본다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from PurchaseOrder o where o.id = :id and o.storeId = :storeId")
    Optional<PurchaseOrder> findByIdAndStoreIdForUpdate(@Param("id") Long purchaseOrderId, @Param("storeId") Long storeId);

    /** 직접 발주 재요청 확인 (같은 Idempotency-Key) */
    Optional<PurchaseOrder> findByWorkflowKey(String workflowKey);

    Page<PurchaseOrder> findByStoreId(Long storeId, Pageable pageable);

    Page<PurchaseOrder> findByStoreIdAndStatusIn(Long storeId, Collection<PurchaseOrderStatus> statuses, Pageable pageable);

    /**
     * 같은 매장의 직접 발주 등록 · 거래처 등록 · 수정을 한 번에 하나씩 하도록 잠근다 (트랜잭션이 끝나면 저절로 풀림).
     * 같은 키로 동시에 두 번 와도 둘 다 "없음"을 보고 저장하다 UNIQUE 에 걸리지 않게, 같은 이름의 거래처가 둘 생기지 않게 한다
     * (supplier 표에 매장 · 이름 UNIQUE 가 없어서 이 잠금으로 막는다).
     * 잠글 행이 아직 없어서 advisory lock 을 쓴다. pg_advisory_xact_lock 은 void 를 돌려줘서 바깥에서 1 을 고른다.
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended('PURCHASE_MANUAL:' || CAST(:storeId AS text), 0))) AS l",
            nativeQuery = true)
    Integer lockManualOrder(@Param("storeId") Long storeId);
}
