package com.nansogong.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 간편 로그인: 등록한 기기의 키 + 잠금 비밀번호 */
public record PinLoginRequest(
        @NotBlank(message = "등록된 기기 정보가 없어요. 아이디로 로그인해 주세요") String deviceKey,
        @NotBlank(message = "잠금 비밀번호를 입력해 주세요")
        @Pattern(regexp = "[0-9]{6}", message = "잠금 비밀번호는 숫자 6자리예요") String pin,
        Boolean rememberMe
) {
    public PinLoginRequest { rememberMe = Boolean.TRUE.equals(rememberMe); }
    @Override public String toString() { return "PinLoginRequest[redacted]"; }
}
