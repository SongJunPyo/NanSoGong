package com.nansogong.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 쇼핑몰 연결 콜백 (#465). 쇼핑몰이 콜백 화면 주소에 붙여 준 state · code 를 그대로 보낸다 */
public record IntegrationMallConnectRequest(
        @NotBlank @Size(max = 200) String state,
        @NotBlank @Size(max = 4000) String code
) {
    @Override
    public String toString() {
        return "IntegrationMallConnectRequest[redacted]";
    }
}
