package com.nansogong.dto;

import com.nansogong.model.Coupon;
import com.nansogong.model.CouponPosSyncStatus;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 승인한 쿠폰과 POS 반영 상태. PENDING = 반영 대기 (승인만으로 발행 완료가 아니다)
 */
public record CouponResponse(Long couponId, String name, LocalDate validFrom, LocalDate validTo, Integer issueQty, Integer usageLimitQty,
                             CouponPosSyncStatus posSyncStatus, String posCouponCode, Instant posSyncedAt, String workflowKey, String creationSource, String managementStatus, Long parentCouponId, int revision, Instant stoppedAt) {
    public static CouponResponse from(Coupon c) {
        return new CouponResponse(c.getId(), c.getName(), c.getValidFrom(), c.getValidTo(), c.getIssueQty(), c.getUsageLimitQty(),
                c.getPosSyncStatus(), c.getPosCouponCode(), c.getPosSyncedAt(), c.getWorkflowKey(), c.getCreationSource(), c.getManagementStatus(), c.getParentCouponId(), c.getRevision(), c.getStoppedAt());
    }
}
