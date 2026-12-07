package com.nansogong.exception;

import org.springframework.http.HttpStatus;

/** 실행기 주소(EXECUTOR_BASE_URL)가 없어 주문서를 만들 수 없다 (#408). 발주 · 실행은 바꾸지 않는다 */
public class PurchaseExecutorNotConfiguredException extends BusinessException {
    public PurchaseExecutorNotConfiguredException() {
        super(HttpStatus.SERVICE_UNAVAILABLE, "EXECUTOR_NOT_CONFIGURED", "주문서 만들기를 아직 쓸 수 없어요. 잠시 뒤 다시 시도해 주세요");
    }
}
