package com.nansogong.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** 메뉴 개선 후보 경계값 (#188 리뷰 1): 반올림한 표시 값이 아니라 반올림 전 값으로 판단한다 */
class MenuImproveBoundaryTest {

    @Test
    void 원가율은_반올림하지_않고_목표와_비교한다() {
        assertThat(MenuImproveTargetService.overTarget(new BigDecimal("1201"), new BigDecimal("4000"), new BigDecimal("30"))).isTrue();   // 30.025% (표시는 30.0%)
        assertThat(MenuImproveTargetService.overTarget(new BigDecimal("1200"), new BigDecimal("4000"), new BigDecimal("30"))).isFalse();  // 딱 30%
        assertThat(MenuImproveTargetService.overTarget(new BigDecimal("1199.99"), new BigDecimal("4000"), new BigDecimal("30"))).isFalse();
    }

    @Test
    void 이익_감소는_반올림하지_않고_10퍼센트와_비교한다() {
        assertThat(MenuImproveTargetService.profitDropped(new BigDecimal("2000"), new BigDecimal("1801"))).isFalse();  // -9.95% (표시는 -10.0%)
        assertThat(MenuImproveTargetService.profitDropped(new BigDecimal("2000"), new BigDecimal("1800"))).isTrue();   // 딱 -10%
        assertThat(MenuImproveTargetService.profitDropped(new BigDecimal("0"), new BigDecimal("-500"))).isFalse();     // 비교 시점 이익 0 이하면 판단하지 않음
    }
}
