package com.nansogong.repository;

import com.nansogong.model.Coupon;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface CouponRepository extends JpaRepository<Coupon, Long> {

    Optional<Coupon> findByIdAndStoreId(Long id, Long storeId);

    @Query("""
        SELECT c FROM Coupon c WHERE c.storeId=:storeId AND c.validFrom<=:to AND c.validTo>=:from
        AND (:status='ALL' OR (:status='UPCOMING' AND c.validFrom>:today)
             OR (:status='RUNNING' AND c.validFrom<=:today AND c.validTo>=:today)
             OR (:status='ENDED' AND c.validTo<:today))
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
