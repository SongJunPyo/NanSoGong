package com.nansogong.dto;

import com.nansogong.model.CouponPosSyncStatus;
import com.nansogong.model.ExecutionStatus;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 승인한 쿠폰의 POS 반영 결과 (GET /api/stores/{storeId}/coupons/{couponId}/pos-sync, #227 · #393 · UF-07 7 · UF-20).
 * POS 반영 = 우리 POS 플러그인이 쿠폰을 받아 감 (#393). 받아 가기 전에는 쿠폰 PENDING · 실행 CHECKING(플러그인 대기).
 *
 * @param posSyncStatus   PENDING 반영 대기 · SYNCED 완료(플러그인이 받아 감) · FAILED 실패(재시도 가능). CHECKING · UNSUPPORTED 는 예전 POS 등록 방식에서 남은 값
 * @param posCouponCode   플러그인 · 사용 기록에 쓰는 쿠폰 식별자 (NSG-{couponId}). 반영 전이면 null
 * @param executionStatus 실행 단계 (PENDING 확인 전 · RUNNING 확인 중 · CHECKING 플러그인 대기 · SUCCEEDED · FAILED). 실행이 없으면 null
 * @param message         실패 사유 · 플러그인 대기 안내 (사장님에게 보여 줄 문장). 없으면 null
 * @param retryable       재시도(POST …/sync-retries) 할 수 있는지 = 다시 보내 볼 만한 FAILED (기간 만료 · 조건 변경은 아님)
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
        Instant executedAt,
        boolean retryable
) {}
