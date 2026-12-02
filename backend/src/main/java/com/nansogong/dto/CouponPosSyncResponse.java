package com.nansogong.dto;

import com.nansogong.model.CouponPosSyncStatus;
import com.nansogong.model.ExecutionStatus;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 승인한 쿠폰의 POS 반영 결과 (GET /api/stores/{storeId}/coupons/{couponId}/pos-sync, #227 · UF-07 7 · UF-20).
 *
 * @param posSyncStatus   PENDING 반영 대기 · SYNCED 완료 · FAILED 실패(재시도 가능) · CHECKING 결과 확인 중 · UNSUPPORTED POS 미지원
 * @param executionStatus 실행 단계 (PENDING · RUNNING · SUCCEEDED · FAILED · CHECKING). 실행이 없으면 null
 * @param message         실패 · 확인 필요 사유 (사장님에게 보여 줄 문장). 없으면 null
 * @param checkCount      결과를 모를 때 POS 에 조회한 횟수
 * @param manualCheckNeeded 조회를 여러 번 해도 결과를 모름 → POS 에서 직접 확인해야 한다 (자동 확인을 멈췄다)
 * @param retryable       재시도(POST …/sync-retries) 할 수 있는지 = 다시 보내 볼 만한 FAILED (기간 만료 · 조건 변경 · POS 미지원은 아님)
 * @param recheckable     다시 확인(POST …/sync-checks) 할 수 있는지 = 결과 확인 중(CHECKING)
 */
public record CouponPosSyncResponse(
        Long couponId,
        String name,
        LocalDate validFrom,
        LocalDate validTo,
        CouponPosSyncStatus posSyncStatus,
        String posCouponCode,
        Instant posSyncedAt,
        ExecutionStatus executionStatus,
        String message,
        int checkCount,
        boolean manualCheckNeeded,
        Instant executedAt,
        Instant lastCheckedAt,
        boolean retryable,
        boolean recheckable
) {}
