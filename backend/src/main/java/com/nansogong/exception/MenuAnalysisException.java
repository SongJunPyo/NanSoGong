package com.nansogong.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 메뉴 분석(#116) 업무 오류. 화면이 이유별로 안내할 수 있게 code 를 함께 준다.
 * 공용 BusinessException 구현 전까지 날씨(WeatherLookupException)와 같은 ResponseStatusException 기반을 쓴다. 생기면 그 계약으로 옮긴다.
 */
public class MenuAnalysisException extends ResponseStatusException {
    private final String code;

    public MenuAnalysisException(HttpStatus status, String code, String message) {
        super(status, message);
        this.code = code;
    }

    public String getCode() { return code; }
}
