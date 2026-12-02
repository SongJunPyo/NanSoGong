package com.nansogong.exception;

import org.springframework.http.HttpStatus;

public class SalesFinanceGuidanceException extends BusinessException {
    public SalesFinanceGuidanceException() {
        super(HttpStatus.BAD_REQUEST, "SALES_FINANCE_INVALID_REQUEST", "기간은 7일·30일, 용도와 시연 조건은 화면의 선택 항목을 사용해 주세요");
    }
}
