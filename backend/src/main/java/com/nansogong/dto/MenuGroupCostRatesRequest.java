package com.nansogong.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;

import java.math.BigDecimal;

/**
 * 그룹별 목표 원가율 저장 (#185). 각 % (0 초과 100 이하, 소수 둘째 자리까지). null 이면 그 그룹은 기본 목표 원가율을 쓴다.
 * 세 칸을 한 번에 바꾼다 (보내지 않은 칸은 비운다).
 */
public record MenuGroupCostRatesRequest(
        @DecimalMin(value = "0", inclusive = false) @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal drinkCostRate,
        @DecimalMin(value = "0", inclusive = false) @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal milkDrinkCostRate,
        @DecimalMin(value = "0", inclusive = false) @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal dessertCostRate
) {}
