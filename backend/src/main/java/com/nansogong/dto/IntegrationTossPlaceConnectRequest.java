package com.nansogong.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 토스 POS 연결 (#351). merchantId 는 토스 매장 ID 숫자 (POS 로그인용 매장고유번호 10자리와 다른 값).
 * 앞뒤 공백은 화면이 지운다.
 */
public record IntegrationTossPlaceConnectRequest(
        @NotBlank @Pattern(regexp = "[1-9][0-9]{0,17}") String merchantId
) {}
