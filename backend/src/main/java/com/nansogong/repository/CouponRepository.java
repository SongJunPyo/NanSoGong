package com.nansogong.repository;

import com.nansogong.model.Coupon;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface CouponRepository extends JpaRepository<Coupon, Long> {

    /** 아직 끝나지 않은 쿠폰 (진행 중 · 예정) */
    List<Coupon> findByStoreIdAndValidToGreaterThanEqualOrderByValidFromAscIdAsc(Long storeId, LocalDate today);

    Optional<Coupon> findByWorkflowKey(String workflowKey);

    /** 운영 시작일이 이 기간에 있는 쿠폰 (월 예산 사용액) */
    List<Coupon> findByStoreIdAndValidFromBetween(Long storeId, LocalDate from, LocalDate to);
}
