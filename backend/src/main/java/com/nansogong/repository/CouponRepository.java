package com.nansogong.repository;

import com.nansogong.model.Coupon;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface CouponRepository extends JpaRepository<Coupon, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Coupon c where c.id=:id and c.storeId=:storeId")
    Optional<Coupon> lockOwned(@Param("id") Long id, @Param("storeId") Long storeId);

    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended('COUPON_OWNER:' || CAST(:storeId AS text) || ':' || :key, 0))) AS l", nativeQuery = true)
    Integer lockOwnerRequest(@Param("storeId") Long storeId, @Param("key") String key);

    @Query(value = """
        WITH RECURSIVE versions AS (
          SELECT * FROM coupon WHERE coupon_id=:id AND store_id=:storeId
          UNION ALL
          SELECT p.* FROM coupon p JOIN versions c ON c.parent_coupon_id=p.coupon_id WHERE p.store_id=:storeId
        ) SELECT * FROM versions ORDER BY revision DESC
        """, nativeQuery = true)
    List<Coupon> history(@Param("id") Long id, @Param("storeId") Long storeId);

    Optional<Coupon> findByIdAndStoreId(Long id, Long storeId);

    @Query("""
        SELECT c FROM Coupon c WHERE c.storeId=:storeId AND c.validFrom<=:to AND c.validTo>=:from
        AND (:status='ALL' OR (:status='UPCOMING' AND c.managementStatus='ACTIVE' AND c.validFrom>:today)
             OR (:status='RUNNING' AND c.managementStatus='ACTIVE' AND c.validFrom<=:today AND c.validTo>=:today)
             OR (:status='ENDED' AND c.managementStatus='ACTIVE' AND c.validTo<:today)
             OR (:status='STOPPED' AND c.managementStatus='STOPPED')
             OR (:status='REPLACED' AND c.managementStatus='REPLACED'))
        """)
    Page<Coupon> findForPerformance(@Param("storeId") Long storeId, @Param("from") LocalDate from,
                                    @Param("to") LocalDate to, @Param("today") LocalDate today,
                                    @Param("status") String status, Pageable pageable);

    /** 아직 끝나지 않은 쿠폰 (진행 중 · 예정) */
    List<Coupon> findByStoreIdAndValidToGreaterThanEqualOrderByValidFromAscIdAsc(Long storeId, LocalDate today);

    Optional<Coupon> findByWorkflowKey(String workflowKey);

    /** 운영 시작일이 이 기간에 있는 쿠폰 (월 예산 사용액) */
    List<Coupon> findByStoreIdAndValidFromBetween(Long storeId, LocalDate from, LocalDate to);
}
