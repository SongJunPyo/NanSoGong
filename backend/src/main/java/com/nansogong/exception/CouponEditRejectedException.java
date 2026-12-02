package com.nansogong.exception;

import com.nansogong.dto.CouponValidateResponse;
import org.springframework.http.HttpStatus;

/** 고친 조건이 재검증을 통과하지 못함 → 저장하지 않고 422 + 검증 결과 (#194). 화면이 issues 로 무엇을 고칠지 보여 준다 */
public class CouponEditRejectedException extends CouponException {
    private final transient CouponValidateResponse validation;

    public CouponEditRejectedException(CouponValidateResponse validation) {
        this(validation, "고친 조건이 검증을 통과하지 못했어요. 표시된 항목을 고쳐 주세요");
    }

    /** 승인하려는 조건의 재검증 실패도 같은 모양으로 준다 (#226) */
    public CouponEditRejectedException(CouponValidateResponse validation, String message) {
        super(HttpStatus.UNPROCESSABLE_CONTENT, "COUPON_CONDITION_INVALID", message);
        this.validation = validation;
    }

    public CouponValidateResponse getValidation() {
        return validation;
    }
}
