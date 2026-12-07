package com.nansogong.exception;

import org.springframework.http.HttpStatus;

/** 쇼핑몰 연결 실패 (#465). 문구는 화면에 그대로 보여 준다. state · code · 토큰 · 쇼핑몰 응답 원문은 넣지 않는다 */
public class IntegrationMallException extends BusinessException {

    private IntegrationMallException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    /** 설정(app.purchase.partner-malls)에 없는 쇼핑몰 */
    public static IntegrationMallException notFound() {
        return new IntegrationMallException(HttpStatus.NOT_FOUND, "INTEGRATION_MALL_NOT_FOUND", "연결할 수 없는 쇼핑몰이에요");
    }

    /** 비밀값 · 돌아갈 주소 · 쇼핑몰 주소가 설정되지 않음 */
    public static IntegrationMallException notConfigured() {
        return new IntegrationMallException(HttpStatus.SERVICE_UNAVAILABLE, "INTEGRATION_MALL_NOT_CONFIGURED", "쇼핑몰 연결을 지금 쓸 수 없어요");
    }

    /** state 가 없음 · 만료 · 이미 씀 · 다른 회원 · 매장 · 쇼핑몰 */
    public static IntegrationMallException invalidState() {
        return new IntegrationMallException(HttpStatus.BAD_REQUEST, "INTEGRATION_MALL_INVALID_STATE", "연결 요청이 만료됐어요. 다시 연결해 주세요");
    }

    /** 쇼핑몰이 code 를 거절 (만료 · 틀림) */
    public static IntegrationMallException codeRejected() {
        return new IntegrationMallException(HttpStatus.BAD_REQUEST, "INTEGRATION_MALL_CODE_REJECTED", "쇼핑몰에서 연결을 확인하지 못했어요. 다시 연결해 주세요");
    }

    /** 쇼핑몰에 연결하지 못함 · 5xx · 비밀값 거절 · 응답 모양이 틀림 · 이미 지난 만료 · 토큰 보관 실패 */
    public static IntegrationMallException unavailable() {
        return new IntegrationMallException(HttpStatus.SERVICE_UNAVAILABLE, "INTEGRATION_MALL_UNAVAILABLE", "쇼핑몰에 연결할 수 없어요. 잠시 뒤 다시 시도해 주세요");
    }
}
