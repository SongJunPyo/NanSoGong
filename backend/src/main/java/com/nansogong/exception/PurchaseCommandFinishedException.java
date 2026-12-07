package com.nansogong.exception;

import org.springframework.http.HttpStatus;

/** 이 명령은 Spring 이 이미 실행기 결과를 받았다 (#408). 실행기는 명령 받기에서 202 로 답하고 아무것도 하지 않는다 (contracts/executor 주고받기 4) */
public class PurchaseCommandFinishedException extends BusinessException {

    public PurchaseCommandFinishedException() {
        super(HttpStatus.CONFLICT, "COMMAND_FINISHED", "이미 결과를 받은 명령입니다");
    }
}
