package com.nansogong.service;

import com.nansogong.dto.SalesGroupBy;
import com.nansogong.dto.SalesSummaryResponse;
import com.nansogong.model.Coupon;
import com.nansogong.repository.CouponRedemptionRepository;
import com.nansogong.repository.CouponRepository;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CouponPerformanceServiceTest {
    private final StoreService stores = mock(StoreService.class);
    private final CouponRepository coupons = mock(CouponRepository.class);
    private final CouponRedemptionRepository redemptions = mock(CouponRedemptionRepository.class);
    private final SalesSummaryService sales = mock(SalesSummaryService.class);
    private final LocalDate from = LocalDate.of(2026, 11, 29);
    private final LocalDate to = LocalDate.of(2026, 12, 3);

    @Test void justBeforeKoreanMidnightExcludesCurrentKoreanDay() {
        var result = service("2026-12-01T14:59:59Z").performance(1L, 2L, 3L, from, to);
        assertThat(result.comparison().during().to()).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(result.comparison().during().calendarDays()).isEqualTo(2);
        assertThat(result.comparison().before().from()).isEqualTo(LocalDate.of(2026, 11, 27));
        assertThat(result.comparison().before().to()).isEqualTo(from.minusDays(1));
        assertThat(result.comparison().comparable()).isTrue();
    }

    @Test void koreanMidnightIncludesYesterdayEvenWhileUtcDateHasNotChanged() {
        var result = service("2026-12-01T15:00:00Z").performance(1L, 2L, 3L, from, to);
        assertThat(result.comparison().during().to()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(result.comparison().during().calendarDays()).isEqualTo(3);
        assertThat(result.comparison().before().from()).isEqualTo(LocalDate.of(2026, 11, 26));
        assertThat(result.comparison().before().to()).isEqualTo(from.minusDays(1));
        assertThat(result.comparison().during().inProgress()).isFalse();
        assertThat(result.comparison().limitations()).contains("TODAY_AND_FUTURE_EXCLUDED");
    }

    private CouponPerformanceService service(String now) {
        Coupon coupon = mock(Coupon.class);
        when(coupon.getId()).thenReturn(3L);
        when(coupon.getValidFrom()).thenReturn(from);
        when(coupon.getValidTo()).thenReturn(to);
        when(coupon.getConditions()).thenReturn("{}");
        when(coupons.findByIdAndStoreId(3L, 2L)).thenReturn(Optional.of(coupon));
        when(redemptions.cohort(eq(2L), anyCollection(), any(), any(), any())).thenReturn(List.of());
        when(sales.getSummary(eq(1L), eq(2L), any(), any(), eq(SalesGroupBy.DAY), isNull(), isNull()))
                .thenAnswer(call -> {
                    LocalDate start = call.getArgument(2), end = call.getArgument(3);
                    var trend = start.datesUntil(end.plusDays(1))
                            .map(day -> new SalesSummaryResponse.Bucket(day, null, BigDecimal.TEN, 1L)).toList();
                    return new SalesSummaryResponse(start, end, SalesGroupBy.DAY,
                            new SalesSummaryResponse.Totals(BigDecimal.TEN.multiply(BigDecimal.valueOf(trend.size())),
                                    (long) trend.size(), BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.ZERO),
                            null, trend, start, Instant.parse(now), List.of());
                });
        return new CouponPerformanceService(stores, coupons, redemptions, new CouponUsageCalculator(), sales,
                mock(IntegrationCouponCollectionService.class), JsonMapper.builder().build(), Clock.fixed(Instant.parse(now), ZoneOffset.UTC));
    }
}
