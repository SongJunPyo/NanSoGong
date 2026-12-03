package com.nansogong.exception;

import org.springframework.http.HttpStatus;

public class SalesFinanceGuidanceException extends BusinessException {
    public SalesFinanceGuidanceException() {
        this(HttpStatus.BAD_REQUEST, "SALES_FINANCE_INVALID_REQUEST", "기간은 7일·30일, 용도와 시연 조건은 화면의 선택 항목을 사용해 주세요");
    }

    private SalesFinanceGuidanceException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public static SalesFinanceGuidanceException forbidden() {
        return new SalesFinanceGuidanceException(HttpStatus.FORBIDDEN, "FORBIDDEN", "내 매장만 조회할 수 있어요");
    }

    public static SalesFinanceGuidanceException unavailable() {
        return new SalesFinanceGuidanceException(HttpStatus.SERVICE_UNAVAILABLE, "UNAVAILABLE", "금융 안내를 조회하지 못했어요. 잠시 후 다시 시도해 주세요");
    }
}
