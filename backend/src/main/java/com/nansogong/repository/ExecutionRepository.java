package com.nansogong.repository;

import com.nansogong.model.Execution;
import com.nansogong.model.ExecutionOperation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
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

    /**
     * 결과를 확인할 쿠폰 POS 등록을 잠근다:
     * CHECKING 이고 확인 횟수가 maxChecks 미만이며 마지막 확인(없으면 보낸 시각)이 checkedBefore 보다 이른 것, 또는 RUNNING 인 채로 startedBefore 보다 오래된 것
     * (POS 호출 중 서버가 멈춤 → 보냈는지 모른다). 방금 결과를 모르게 된 실행은 같은 회차에 바로 조회하지 않고 확인 간격을 둔다
     */
    @Query(value = """
            SELECT * FROM execution
            WHERE operation = 'COUPON_CREATE'
              AND ((exec_status = 'CHECKING'
                    AND COALESCE((runtime_context ->> 'checkCount')::int, 0) < :maxChecks
                    AND COALESCE(last_checked_at, executed_at, created_at) < :checkedBefore)
                OR (exec_status = 'RUNNING' AND executed_at < :startedBefore))
            ORDER BY execution_id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Execution> lockCouponCreatesToCheck(@Param("checkedBefore") Instant checkedBefore, @Param("startedBefore") Instant startedBefore,
                                             @Param("maxChecks") int maxChecks, @Param("limit") int limit);

    @Query(value = "SELECT * FROM execution WHERE execution_id = :id FOR UPDATE", nativeQuery = true)
    Optional<Execution> findByIdForUpdate(@Param("id") Long id);
}
