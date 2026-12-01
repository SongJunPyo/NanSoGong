package com.nansogong.model;

/** coupon.pos_sync_status — PENDING 반영대기 / SYNCED 반영완료 / FAILED 실패 / CHECKING 결과확인중 / UNSUPPORTED 미지원 */
public enum CouponPosSyncStatus {
    PENDING, SYNCED, FAILED, CHECKING, UNSUPPORTED;

    /** 실제로 운영 중이거나 운영될 쿠폰 (기간 충돌 · 예산 사용액에 센다). 실패 · 미지원은 POS 에서 돌지 않는다 */
    public boolean isLive() {
        return this == PENDING || this == SYNCED || this == CHECKING;
    }
}
