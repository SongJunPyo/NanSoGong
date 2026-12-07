package com.nansogong.repository;

import com.nansogong.model.Execution;
import com.nansogong.model.ExecutionOperation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface ExecutionRepository extends JpaRepository<Execution, Long> {

    Optional<Execution> findByIdempotencyKey(String idempotencyKey);

    /** 이 쿠폰의 가장 최근 실행 (쿠폰 하나에 COUPON_CREATE 하나, 재시도는 같은 행) */
    Optional<Execution> findFirstByStoreIdAndCouponIdAndOperationOrderByIdDesc(Long storeId, Long couponId, ExecutionOperation operation);

    /**
     * 보낼 쿠폰 POS 등록 (PENDING, 오래된 것부터 limit 개)을 잠근다 (#227). 다른 서버 · 다른 회차가 잡고 있으면 건너뛴다 (SKIP LOCKED).
     * 부르는 쪽 트랜잭션 안에서 RUNNING 으로 바꾸고 커밋해야 다음 회차가 다시 집지 않는다.
     */
    @Query(value = """
            SELECT * FROM execution
            WHERE operation = 'COUPON_CREATE' AND exec_status = 'PENDING'
            ORDER BY execution_id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Execution> lockPendingCouponCreates(@Param("limit") int limit);

    /** 보내기 직전 확인 중 서버가 멈춰 RUNNING 인 채로 startedBefore 보다 오래된 쿠폰 POS 반영을 잠근다 */
    @Query(value = """
            SELECT * FROM execution
            WHERE operation = 'COUPON_CREATE' AND exec_status = 'RUNNING' AND executed_at < :startedBefore
            ORDER BY execution_id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Execution> lockStuckCouponCreates(@Param("startedBefore") Instant startedBefore, @Param("limit") int limit);

    /** 플러그인을 기다리는(CHECKING) 쿠폰 POS 반영 중 쿠폰 운영 기간이 today 전에 끝난 것을 잠근다 (#393) */
    @Query(value = """
            SELECT e.* FROM execution e JOIN coupon c ON c.coupon_id = e.coupon_id
            WHERE e.operation = 'COUPON_CREATE' AND e.exec_status = 'CHECKING' AND c.valid_to < :today
            ORDER BY e.execution_id
            LIMIT :limit
            FOR UPDATE OF e SKIP LOCKED
            """, nativeQuery = true)
    List<Execution> lockExpiredCouponCreateWaits(@Param("today") LocalDate today, @Param("limit") int limit);

    // ---- 발주 전송 (PURCHASE_ORDER_SEND, #408) ----
    // 주문 방식은 request_body.orderMethod 로 거른다 (발주 표를 직접 읽지 않는다: 도메인 경계, #411 리뷰)

    /** 이 발주의 가장 최근 전송 실행 (발주 하나에 하나, 재시도는 같은 행). 잠그지 않는다 (화면 조회용) */
    Optional<Execution> findFirstByStoreIdAndPurchaseOrderIdAndOperationOrderByIdDesc(Long storeId, Long purchaseOrderId, ExecutionOperation operation);

    /**
     * 이 발주의 가장 최근 전송 실행을 <b>처음부터 잠그며</b> 읽는다 (#411 리뷰 1). 상태를 보고 바꾸는 호출은 이것으로 읽어야 한다:
     * 잠그지 않고 먼저 읽어 둔 객체가 영속성 컨텍스트에 있으면 나중에 잠가도 잠그기 전 값을 보게 된다
     */
    @Query(value = """
            SELECT * FROM execution
            WHERE store_id = :storeId AND purchase_order_id = :purchaseOrderId AND operation = 'PURCHASE_ORDER_SEND'
            ORDER BY execution_id DESC
            LIMIT 1
            FOR UPDATE
            """, nativeQuery = true)
    Optional<Execution> lockLatestPurchaseOrderSend(@Param("storeId") Long storeId, @Param("purchaseOrderId") Long purchaseOrderId);

    /** 보낼 발주 전송(PENDING, 주문 방식이 orderMethod) 가운데 가장 오래된 limit 개를 잠근다 (SKIP LOCKED) */
    @Query(value = """
            SELECT * FROM execution
            WHERE operation = 'PURCHASE_ORDER_SEND' AND exec_status = 'PENDING' AND request_body ->> 'orderMethod' = :orderMethod
            ORDER BY execution_id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Execution> lockPendingPurchaseOrderSends(@Param("orderMethod") String orderMethod, @Param("limit") int limit);

    /** 보내는 중 서버가 멈춰 RUNNING 인 채로 startedBefore 보다 오래된 발주 전송 (주문이 나갔을 수 있다 → 확인으로 돌린다) */
    @Query(value = """
            SELECT * FROM execution
            WHERE operation = 'PURCHASE_ORDER_SEND' AND exec_status = 'RUNNING' AND executed_at < :startedBefore
              AND request_body ->> 'orderMethod' = :orderMethod
            ORDER BY execution_id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Execution> lockStuckPurchaseOrderSends(@Param("orderMethod") String orderMethod, @Param("startedBefore") Instant startedBefore,
                                                @Param("limit") int limit);

    /** 결과를 확인할 발주 전송: CHECKING 이고, 조회한 적이 없거나 checkedBefore 전에 조회했고, 조회 횟수가 maxChecks 미만 */
    @Query(value = """
            SELECT * FROM execution
            WHERE operation = 'PURCHASE_ORDER_SEND' AND exec_status = 'CHECKING' AND request_body ->> 'orderMethod' = :orderMethod
              AND (last_checked_at IS NULL OR last_checked_at < :checkedBefore)
              AND COALESCE((runtime_context ->> 'checkCount')::int, 0) < :maxChecks
            ORDER BY execution_id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Execution> lockPurchaseOrderSendsToCheck(@Param("orderMethod") String orderMethod, @Param("checkedBefore") Instant checkedBefore,
                                                  @Param("maxChecks") int maxChecks, @Param("limit") int limit);

    long countByStoreIdAndPurchaseOrderIdAndOperation(Long storeId, Long purchaseOrderId, ExecutionOperation operation);

    /** 주문서 번호로 그 매장의 주문서 실행 (#408). 같은 번호면 가장 최근 것 */
    @Query(value = """
            SELECT * FROM execution
            WHERE store_id = :storeId AND operation = 'PURCHASE_CHECKOUT' AND result_summary ->> 'checkoutId' = :checkoutId
            ORDER BY execution_id DESC LIMIT 1
            """, nativeQuery = true)
    Optional<Execution> findPurchaseCheckoutByCheckoutId(@Param("storeId") Long storeId, @Param("checkoutId") String checkoutId);

    /** 그 매장의 결제 기다리는 주문서 실행 (#408, SUCCEEDED + payment.state = AWAITING), 최근 것부터 */
    @Query(value = """
            SELECT * FROM execution
            WHERE store_id = :storeId AND operation = 'PURCHASE_CHECKOUT' AND exec_status = 'SUCCEEDED'
              AND runtime_context -> 'payment' ->> 'state' = 'AWAITING'
            ORDER BY execution_id DESC
            """, nativeQuery = true)
    List<Execution> findAwaitingPurchaseCheckouts(@Param("storeId") Long storeId);

    /** 30초 작업이 볼 주문서 실행 (#408): 만드는 중(RUNNING) · 결제 기다림(SUCCEEDED + payment.state = AWAITING) */
    @Query(value = """
            SELECT execution_id FROM execution
            WHERE operation = 'PURCHASE_CHECKOUT'
              AND (exec_status = 'RUNNING' OR (exec_status = 'SUCCEEDED' AND runtime_context -> 'payment' ->> 'state' = 'AWAITING'))
            ORDER BY execution_id LIMIT :limit
            """, nativeQuery = true)
    List<Long> findPurchaseCheckoutsNeedingWork(@Param("limit") int limit);

    @Query(value = "SELECT * FROM execution WHERE execution_id = :id FOR UPDATE", nativeQuery = true)
    Optional<Execution> findByIdForUpdate(@Param("id") Long id);
}
