package com.nansogong.exception;

import org.springframework.http.HttpStatus;

/** 쿠폰 장부 수집 상태 조회의 잘못된 기간. */
public class CouponCollectionException extends BusinessException {
    public CouponCollectionException() {
        super(HttpStatus.BAD_REQUEST, "COUPON_COLLECTION_INVALID_PERIOD", "쿠폰 사용 조회 기간은 1일부터 최대 366일까지 지정해 주세요");
    }
}
