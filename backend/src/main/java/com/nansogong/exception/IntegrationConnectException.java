package com.nansogong.exception;

import org.springframework.http.HttpStatus;

/** 토스 POS 연결 · 해제 실패 (#351). 문구는 화면에 그대로 보여 준다. 토스 응답 원문 · 키는 넣지 않는다 */
public class IntegrationConnectException extends BusinessException {

    public IntegrationConnectException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    /** 토스 앱 키가 설정되지 않음 */
    public static IntegrationConnectException notConfigured() {
        return new IntegrationConnectException(HttpStatus.SERVICE_UNAVAILABLE, "INTEGRATION_TOSS_NOT_CONFIGURED",
                "토스 POS 연결을 아직 쓸 수 없어요. 잠시 후 다시 시도해 주세요");
    }

    /** 토스 403: 가맹점이 토스에서 우리 앱을 '사용'으로 켜지 않음 */
    public static IntegrationConnectException appNotEnabled() {
        return new IntegrationConnectException(HttpStatus.FORBIDDEN, "INTEGRATION_TOSS_APP_NOT_ENABLED",
                "토스 POS 에서 난소공 앱 사용을 켜 주세요");
    }

    /** 토스 404 · 400: 없는 가맹점 ID */
    public static IntegrationConnectException merchantNotFound() {
        return new IntegrationConnectException(HttpStatus.NOT_FOUND, "INTEGRATION_TOSS_MERCHANT_NOT_FOUND",
                "가맹점 ID 를 확인해 주세요");
    }

    /** 토스에 연결하지 못함 · 5xx · 인증 실패 · 호출 제한 · 응답 모양이 틀림 */
    public static IntegrationConnectException unavailable() {
        return new IntegrationConnectException(HttpStatus.SERVICE_UNAVAILABLE, "INTEGRATION_TOSS_UNAVAILABLE",
                "토스 POS 에 연결하지 못했어요. 잠시 후 다시 시도해 주세요");
    }

    /** 토스 가맹점의 사업자번호가 이 매장과 다르다 (#353: 남의 가맹점을 먼저 연결하는 것 막기) */
    public static IntegrationConnectException notOwner() {
        return new IntegrationConnectException(HttpStatus.FORBIDDEN, "INTEGRATION_TOSS_NOT_OWNER",
                "이 매장과 사업자번호가 같은 토스 가맹점만 연결할 수 있어요");
    }

    /** 해제하지 않은 같은 가맹점 연동이 이미 있음 (이 매장 · 다른 매장 모두), 또는 다른 매장이 해제한 가맹점 */
    public static IntegrationConnectException alreadyConnected() {
        return new IntegrationConnectException(HttpStatus.CONFLICT, "INTEGRATION_TOSS_ALREADY_CONNECTED",
                "이미 연결된 토스 가맹점이에요");
    }

    public static IntegrationConnectException notFound() {
        return new IntegrationConnectException(HttpStatus.NOT_FOUND, "INTEGRATION_NOT_FOUND", "연동을 찾을 수 없어요");
    }

    public static IntegrationConnectException notTossPlace() {
        return new IntegrationConnectException(HttpStatus.BAD_REQUEST, "INTEGRATION_NOT_TOSS_PLACE", "토스 POS · 쇼핑몰 연결만 해제할 수 있어요");
    }

    /** 해제 · 오류 상태의 연동에는 플러그인 키를 발급하지 않는다 (#393) */
    public static IntegrationConnectException notConnected() {
        return new IntegrationConnectException(HttpStatus.CONFLICT, "INTEGRATION_NOT_CONNECTED", "연결된 토스 POS 에만 플러그인 키를 발급할 수 있어요");
    }
}
