package com.nansogong.exception;

import org.springframework.http.HttpStatus;

public class SalesFundsPlanException extends BusinessException {
    public SalesFundsPlanException(String message) {
        super(HttpStatus.BAD_REQUEST, "SALES_FUNDS_INVALID_REQUEST", message);
    }
}
