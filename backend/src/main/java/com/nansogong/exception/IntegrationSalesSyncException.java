package com.nansogong.exception;

import org.springframework.http.HttpStatus;

/** 서버 내부 판매 수집 완료 기록의 잘못된 연동 · 날짜 */
public class IntegrationSalesSyncException extends BusinessException {

    public IntegrationSalesSyncException(String code, String message) {
        super(HttpStatus.BAD_REQUEST, code, message);
    }
}
