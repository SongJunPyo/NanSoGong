package com.nansogong.exception;

import org.springframework.http.HttpStatus;

public class SalesBankAccountException extends BusinessException {
    public SalesBankAccountException(HttpStatus status, String code, String message) { super(status, code, message); }
}
