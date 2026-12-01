package com.nansogong.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/** 메뉴 설정 저장 (#133). targetCostRate: 목표 원가율 % (0 초과 100 이하, 소수 둘째 자리까지) */
public record MenuSettingRequest(
        @NotNull @DecimalMin(value = "0", inclusive = false) @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal targetCostRate
) {}
