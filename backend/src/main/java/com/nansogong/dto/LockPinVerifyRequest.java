package com.nansogong.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 잠근 화면에 들어갈 때 잠금 비밀번호 확인 */
public record LockPinVerifyRequest(
        @NotBlank(message = "잠금 비밀번호를 입력해 주세요")
        @Pattern(regexp = "[0-9]{6}", message = "잠금 비밀번호는 숫자 6자리예요") String pin
) {}
