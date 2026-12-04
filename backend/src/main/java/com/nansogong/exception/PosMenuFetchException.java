package com.nansogong.exception;

import org.springframework.http.HttpStatus;

/** POS 메뉴 불러오기(#344)에서 토스 카탈로그를 받지 못함. 문구는 화면에 그대로 보여 준다. 토스 응답 원문 · 주소 · 키는 넣지 않는다 */
public class PosMenuFetchException extends BusinessException {

    public PosMenuFetchException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    /** 앱 키 미설정 · 토스에 연결하지 못함 · 오류 응답(401 · 429 · 5xx 등) */
    public static PosMenuFetchException unavailable() {
        return new PosMenuFetchException(HttpStatus.SERVICE_UNAVAILABLE, "POS_MENU_UNAVAILABLE",
                "POS 메뉴를 불러오지 못했어요. 잠시 후 다시 시도해 주세요");
    }

    /** 토스 403: 가맹점이 토스에서 우리 앱 사용을 끔 */
    public static PosMenuFetchException appNotEnabled() {
        return new PosMenuFetchException(HttpStatus.SERVICE_UNAVAILABLE, "POS_MENU_TOSS_APP_NOT_ENABLED",
                "토스 POS 에서 난소공 앱 사용이 꺼져 있어 메뉴를 불러오지 못했어요");
    }

    /** 응답 모양이 틀림 (SUCCESS 아님, 이름 · 선택지 누락, 100자 초과, 페이지가 끝나지 않음) */
    public static PosMenuFetchException invalid() {
        return new PosMenuFetchException(HttpStatus.BAD_GATEWAY, "POS_MENU_INVALID_RESPONSE",
                "POS 메뉴 응답을 확인할 수 없어요. 잠시 후 다시 시도해 주세요");
    }
}
