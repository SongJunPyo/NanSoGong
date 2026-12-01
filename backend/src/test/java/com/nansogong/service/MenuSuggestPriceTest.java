package com.nansogong.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** 신메뉴 추천 계산 (#133): 추천 판매가 반올림 · 트렌드 기간 (DB 없이) */
class MenuSuggestPriceTest {

    @Test
    void 추천_판매가는_원가를_목표_원가율로_나눠_100원_단위로_반올림하고_최소_100원() {
        assertThat(MenuSuggestService.suggestedPrice(new BigDecimal("1050"), new BigDecimal("30"))).isEqualByComparingTo("3500");
        assertThat(MenuSuggestService.suggestedPrice(new BigDecimal("1049"), new BigDecimal("35"))).isEqualByComparingTo("3000");   // 2997.1
        assertThat(MenuSuggestService.suggestedPrice(new BigDecimal("1066"), new BigDecimal("35"))).isEqualByComparingTo("3000");   // 3045.7
        assertThat(MenuSuggestService.suggestedPrice(new BigDecimal("1068"), new BigDecimal("35"))).isEqualByComparingTo("3100");   // 3051.4
        assertThat(MenuSuggestService.suggestedPrice(new BigDecimal("5"), new BigDecimal("30"))).isEqualByComparingTo("100");
    }

    @Test
    void 트렌드_기간은_어제_이전_일요일에_끝나고_12주_전_월요일에_시작한다() {
        LocalDate[] tuesday = MenuSuggestService.trendPeriod(LocalDate.of(2026, 12, 1));    // 어제는 월요일
        assertThat(tuesday[1]).isEqualTo(LocalDate.of(2026, 11, 29));
        assertThat(tuesday[0]).isEqualTo(LocalDate.of(2026, 9, 7));
        assertThat(tuesday[0].getDayOfWeek()).isEqualTo(DayOfWeek.MONDAY);

        LocalDate[] monday = MenuSuggestService.trendPeriod(LocalDate.of(2026, 11, 30));    // 어제가 일요일이면 어제까지
        assertThat(monday[1]).isEqualTo(LocalDate.of(2026, 11, 29));

        LocalDate[] sunday = MenuSuggestService.trendPeriod(LocalDate.of(2026, 11, 29));    // 오늘이 일요일이면 지난주 일요일까지
        assertThat(sunday[1]).isEqualTo(LocalDate.of(2026, 11, 22));
        assertThat(sunday[0].plusWeeks(12).minusDays(1)).isEqualTo(sunday[1]);              // 딱 12주
    }
}
