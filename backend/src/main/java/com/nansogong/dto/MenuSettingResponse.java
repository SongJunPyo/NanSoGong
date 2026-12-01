package com.nansogong.dto;

import com.nansogong.model.MenuCostGroup;

import java.math.BigDecimal;

/**
 * 메뉴 설정 (#133 · #185). 목표 원가율 %.
 * targetCostRate · isDefault: 매장 기본 목표 원가율 (정하지 않았으면 서버 기본값과 isDefault = true).
 * drinkCostRate · milkDrinkCostRate · dessertCostRate: 그룹별 목표 원가율. 정하지 않았으면 null (기본 목표 원가율을 쓴다)
 */
public record MenuSettingResponse(BigDecimal targetCostRate, boolean isDefault,
                                  BigDecimal drinkCostRate, BigDecimal milkDrinkCostRate, BigDecimal dessertCostRate) {

    /** 그룹에 적용하는 목표 원가율. 그룹 값이 없거나 그룹을 모르면(null) 기본 목표 원가율 */
    public BigDecimal rateOf(MenuCostGroup group) {
        BigDecimal groupRate = groupRate(group);
        return groupRate != null ? groupRate : targetCostRate;
    }

    /** 그룹에 적용하는 값이 서버 기본값인지 (그룹 값도 매장 기본값도 정하지 않음) */
    public boolean isDefaultFor(MenuCostGroup group) {
        return isDefault && groupRate(group) == null;
    }

    private BigDecimal groupRate(MenuCostGroup group) {
        return group == null ? null : switch (group) {
            case DRINK -> drinkCostRate;
            case MILK_DRINK -> milkDrinkCostRate;
            case DESSERT -> dessertCostRate;
        };
    }
}
