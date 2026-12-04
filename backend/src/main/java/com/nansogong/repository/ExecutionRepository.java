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

    @Query(value = "SELECT * FROM execution WHERE execution_id = :id FOR UPDATE", nativeQuery = true)
    Optional<Execution> findByIdForUpdate(@Param("id") Long id);
}
