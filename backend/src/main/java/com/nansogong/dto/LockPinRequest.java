package com.nansogong.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 잠금 비밀번호 설정 · 변경. 휴대폰을 잠깐 빌린 사람이 바꾸지 못하게 계정 비밀번호를 함께 받는다 */
public record LockPinRequest(
        @NotBlank(message = "계정 비밀번호를 입력해 주세요") String password,
        @NotBlank(message = "잠금 비밀번호를 입력해 주세요")
        @Pattern(regexp = "[0-9]{6}", message = "잠금 비밀번호는 숫자 6자리예요") String pin
) {}
