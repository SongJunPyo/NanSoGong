package com.nansogong.exception;

import org.springframework.http.HttpStatus;

/** 토스플레이스 웹훅 수신 오류 (#353). 토스는 2xx 가 아니면 실패로 보고 다시 보낼 수 있다 */
public class IntegrationWebhookException extends BusinessException {

    private IntegrationWebhookException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    /** 서명 · 시각 확인 실패. 다시 보내도 같으니 401 */
    public static IntegrationWebhookException invalidSignature() {
        return new IntegrationWebhookException(HttpStatus.UNAUTHORIZED, "INTEGRATION_WEBHOOK_INVALID_SIGNATURE", "웹훅 서명을 확인할 수 없습니다");
    }

    /** 서명은 맞지만 본문 모양이 다르다 */
    public static IntegrationWebhookException invalidPayload(String message) {
        return new IntegrationWebhookException(HttpStatus.BAD_REQUEST, "INTEGRATION_WEBHOOK_INVALID_PAYLOAD", message);
    }

    /** 본문이 상한보다 크다. 서명을 확인하기 전에 막는다 */
    public static IntegrationWebhookException tooLarge() {
        return new IntegrationWebhookException(HttpStatus.valueOf(413), "INTEGRATION_WEBHOOK_TOO_LARGE", "웹훅 본문이 너무 큽니다");
    }

    /** 같은 이벤트를 다른 요청이 처리하고 있다. 2xx 가 아니라서 토스가 나중에 다시 보낸다 */
    public static IntegrationWebhookException inProgress() {
        return new IntegrationWebhookException(HttpStatus.CONFLICT, "INTEGRATION_WEBHOOK_IN_PROGRESS", "같은 웹훅을 처리하고 있습니다");
    }

    /** 이벤트 처리(연결 · 메뉴 · 판매)에 실패했다. 중복 표시를 지웠으니 토스가 다시 보내면 다시 처리한다 */
    public static IntegrationWebhookException processingFailed() {
        return new IntegrationWebhookException(HttpStatus.SERVICE_UNAVAILABLE, "INTEGRATION_WEBHOOK_PROCESSING_FAILED", "웹훅을 처리하지 못했습니다");
    }

    /** 서명 secret 이 설정되지 않았다. 503 이면 토스가 나중에 다시 보낼 수 있다 */
    public static IntegrationWebhookException notConfigured() {
        return new IntegrationWebhookException(HttpStatus.SERVICE_UNAVAILABLE, "INTEGRATION_WEBHOOK_NOT_CONFIGURED", "웹훅 수신이 설정되지 않았습니다");
    }
}
