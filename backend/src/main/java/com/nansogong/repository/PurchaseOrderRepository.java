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

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PurchaseOrderRepository extends JpaRepository<PurchaseOrder, Long> {

    /** 그 거래처로 낸 발주가 하나라도 있는지 (상태 무관, 거래처 삭제 확인 #567) */
    boolean existsByStoreIdAndSupplierId(Long storeId, Long supplierId);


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

    /** 취소 · 완료 여부와 관계없이 매장 발주 전체의 마지막 변경 시각. 발주가 없으면 null */
    @Query("select max(o.updatedAt) from PurchaseOrder o where o.storeId = :storeId")
    Instant findLastChangedAt(@Param("storeId") Long storeId);

    /**
     * 같은 매장의 직접 발주 등록 · 거래처 등록 · 수정을 한 번에 하나씩 하도록 잠근다 (트랜잭션이 끝나면 저절로 풀림).
     * 같은 키로 동시에 두 번 와도 둘 다 "없음"을 보고 저장하다 UNIQUE 에 걸리지 않게, 같은 이름의 거래처가 둘 생기지 않게 한다
     * (supplier 표에 매장 · 이름 UNIQUE 가 없어서 이 잠금으로 막는다).
     * 잠글 행이 아직 없어서 advisory lock 을 쓴다. pg_advisory_xact_lock 은 void 를 돌려줘서 바깥에서 1 을 고른다.
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended('PURCHASE_MANUAL:' || CAST(:storeId AS text), 0))) AS l",
            nativeQuery = true)
    Integer lockManualOrder(@Param("storeId") Long storeId);

    /**
     * 같은 매장 · 같은 쇼핑몰 거래처의 주문 대기에 줄을 더하는 일을 한 번에 하나씩 하도록 잠근다 (#464, 트랜잭션이 끝나면 풀림).
     * 두 품목을 동시에 승인해도 둘 다 "주문 대기 없음"을 보고 하나씩 만들지 않게 한다 (부분 UNIQUE uq_purchase_order_open_queue 는 마지막 안전장치)
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended('PURCHASE_QUEUE:' || CAST(:storeId AS text) || ':' || CAST(:supplierId AS text), 0))) AS l",
            nativeQuery = true)
    Integer lockQueue(@Param("storeId") Long storeId, @Param("supplierId") Long supplierId);

    /**
     * 그 거래처의 열린 주문 대기를 잠그며 읽는다 (쇼핑몰 BROWSER · 단골 가게 MANUAL(#423), READY_TO_SEND · approval_id 없음, 매장 · 거래처마다 하나, #464 리뷰).
     * 처음부터 잠그며 읽어야 한다: 먼저 읽어 둔 뒤 잠그면, 기다리는 사이 다른 요청이 취소(발주 취소 · 마지막 품목 빼기)해도 메모리의 예전 상태로 줄을 붙이고
     * 저장 때 status 를 READY_TO_SEND 로 되돌린다. PostgreSQL 은 잠금을 기다린 뒤 조건을 새 값으로 다시 보므로, 그사이 취소됐으면 빈 값이다
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select o from PurchaseOrder o
            where o.storeId = :storeId and o.supplierId = :supplierId
              and o.orderMethod in (com.nansogong.model.PurchaseOrderChannel.BROWSER, com.nansogong.model.PurchaseOrderChannel.MANUAL)
              and o.status = com.nansogong.model.PurchaseOrderStatus.READY_TO_SEND and o.approvalId is null
            """)
    Optional<PurchaseOrder> findOpenQueue(@Param("storeId") Long storeId, @Param("supplierId") Long supplierId);

    /** 매장의 열린 주문 대기 전체 (쇼핑몰 · 단골 가게, 먼저 만든 순) */
    @Query("""
            select o from PurchaseOrder o
            where o.storeId = :storeId
              and o.orderMethod in (com.nansogong.model.PurchaseOrderChannel.BROWSER, com.nansogong.model.PurchaseOrderChannel.MANUAL)
              and o.status = com.nansogong.model.PurchaseOrderStatus.READY_TO_SEND and o.approvalId is null
            order by o.id
            """)
    List<PurchaseOrder> findOpenQueues(@Param("storeId") Long storeId);

    /**
     * 거래처별 최근 발주의 배송 일수 (#327 후속, 배송 기간 추정). 발주 하나 = 주문일 → 그 발주 첫 입고의 도착일 (둘 다 한국 날짜).
     * 주문 시각이 없거나 아직 입고가 없는 발주 · 도착이 주문보다 이른(잘못 넣은) 발주는 뺀다. 거래처마다 주문 시각이 늦은 순서로 limit 건까지.
     */
    @Query(value = """
            SELECT t.supplier_id AS supplierId, t.days AS days FROM (
                SELECT o.supplier_id,
                       CAST((r.first_arrived AT TIME ZONE 'Asia/Seoul') AS date) - CAST((o.ordered_at AT TIME ZONE 'Asia/Seoul') AS date) AS days,
                       row_number() OVER (PARTITION BY o.supplier_id ORDER BY o.ordered_at DESC, o.purchase_order_id DESC) AS rn
                FROM purchase_order o
                JOIN (SELECT oi.purchase_order_id, min(ri.arrived_at) AS first_arrived
                      FROM receipt_item ri
                      JOIN purchase_order_item oi ON oi.purchase_order_item_id = ri.purchase_order_item_id
                      WHERE ri.store_id = :storeId
                      GROUP BY oi.purchase_order_id) r ON r.purchase_order_id = o.purchase_order_id
                WHERE o.store_id = :storeId AND o.supplier_id IN (:supplierIds)
                  AND o.ordered_at IS NOT NULL AND r.first_arrived >= o.ordered_at
            ) t
            WHERE t.rn <= :limit
            """, nativeQuery = true)
    List<SupplierLeadDays> findRecentLeadDays(@Param("storeId") Long storeId, @Param("supplierIds") Collection<Long> supplierIds,
                                              @Param("limit") int limit);

    interface SupplierLeadDays {
        Long getSupplierId();

        Integer getDays();
    }
}
