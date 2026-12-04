package com.nansogong.service;

import com.nansogong.dto.CouponRedemptionRecord;
import com.nansogong.model.Coupon;
import com.nansogong.model.CouponPosSyncStatus;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class CouponUsageCalculatorTest {
    private final CouponUsageCalculator calculator = new CouponUsageCalculator();
    private Coupon coupon() {
        Coupon c = mock(Coupon.class);
        when(c.getId()).thenReturn(1L); when(c.getIntegrationId()).thenReturn(2L);
        when(c.getPosCouponCode()).thenReturn("coupon-code"); when(c.getPosSyncStatus()).thenReturn(CouponPosSyncStatus.SYNCED);
        return c;
    }
    private CouponRedemptionRecord event(long id, Long order, String type, String discount, String amount, Long original) {
        return new CouponRedemptionRecord(id,1L,2L,"coupon-code",order,type,new BigDecimal(discount),
                amount == null ? null : new BigDecimal(amount),Instant.parse("2026-10-01T00:00:00Z"),Instant.parse("2026-10-02T00:00:00Z"),original,false);
    }
    @Test void noRecordsIsUnknownNotZero() {
        var result = calculator.calculate(coupon(),List.of());
        assertThat(result.status()).isEqualTo("NO_RECORDS"); assertThat(result.useCount()).isNull();
        assertThat(result.discountAmount()).isNull(); assertThat(result.appliedSales()).isNull();
        assertThat(result.recordedUseEvents()).isZero(); assertThat(result.complete()).isFalse(); assertThat(result.realPosVerified()).isFalse();
    }
    @Test void distinctUsesForSameOrderRemainUnknownEvenWhenAmountsMatch() {
        var result = calculator.calculate(coupon(),List.of(event(1,10L,"USE","1000.25","5000.25",null),event(2,10L,"USE","1000.250","5000.250",null)));
        assertThat(result.status()).isEqualTo("INCONSISTENT"); assertThat(result.recordedUseEvents()).isEqualTo(2);
        assertThat(result.useCount()).isNull(); assertThat(result.discountAmount()).isNull(); assertThat(result.appliedSales()).isNull();
        assertThat(result.missingReasons()).contains("MULTIPLE_USES_PER_ORDER_UNCONFIRMED");
    }
    @Test void cancelingOneOfMultipleUsesDoesNotResolveAmbiguousOrder() {
        var result = calculator.calculate(coupon(),List.of(event(1,10L,"USE","1000","5000",null),
                event(2,10L,"USE","1000","5000",null),event(3,10L,"CANCEL","-1000","5000",1L)));
        assertThat(result.status()).isEqualTo("INCONSISTENT"); assertThat(result.useCount()).isNull();
        assertThat(result.discountAmount()).isNull(); assertThat(result.appliedSales()).isNull();
        assertThat(result.missingReasons()).contains("MULTIPLE_USES_PER_ORDER_UNCONFIRMED");
    }
    @Test void cancellationReplayDoesNotSubtractTwice() {
        var result = calculator.calculate(coupon(),List.of(event(1,10L,"USE","1000","5000",null),event(2,10L,"CANCEL","-1000","5000",1L),event(3,10L,"CANCEL","-1000","5000",1L)));
        assertThat(result.useCount()).isZero(); assertThat(result.discountAmount()).isZero(); assertThat(result.appliedSales()).isZero();
        assertThat(result.status()).isEqualTo("RECORDED_ONLY"); assertThat(result.complete()).isFalse();
    }
    @Test void refundDiscountUsesRecordedSignButUnknownUsageAndOrderSemanticsRemainNull() {
        var result = calculator.calculate(coupon(),List.of(event(1,10L,"USE","1000","5000",null),event(2,10L,"REFUND","-400","2000",1L)));
        assertThat(result.discountAmount()).isEqualByComparingTo("600"); assertThat(result.useCount()).isNull(); assertThat(result.appliedSales()).isNull();
        assertThat(result.missingReasons()).contains("REFUND_SEMANTICS_UNCONFIRMED");
    }
    @Test void refundExceedingOriginalIsNotTurnedIntoNegativePerformance() {
        var result = calculator.calculate(coupon(),List.of(event(1,10L,"USE","1","5",null),event(2,10L,"REFUND","-2",null,1L)));
        assertThat(result.status()).isEqualTo("INCONSISTENT"); assertThat(result.discountAmount()).isNull();
    }
    @Test void missingOriginalDoesNotFabricateNegativeUsage() {
        var result = calculator.calculate(coupon(),List.of(event(2,10L,"CANCEL","-1000",null,999L)));
        assertThat(result.useCount()).isNull(); assertThat(result.missingReasons()).contains("ORIGINAL_USE_MISSING");
    }
    @Test void missingOrderLinkDoesNotClaimOrderDeduplication() {
        var result = calculator.calculate(coupon(),List.of(event(1,null,"USE","1000","5000",null)));
        assertThat(result.useCount()).isNull(); assertThat(result.missingReasons()).contains("ORDER_LINK_MISSING");
    }
    @Test void pluginOrderUsesCountWithoutSalesOrderLink() {
        // POS 플러그인 사용(#393): 토스 주문마다 한 번만 남아 판매 주문 연결 전에도 센다
        var plugin = new CouponRedemptionRecord(1L,1L,2L,"coupon-code",null,"USE",new BigDecimal("500"),new BigDecimal("4000"),
                Instant.parse("2026-10-01T00:00:00Z"),Instant.parse("2026-10-02T00:00:00Z"),null,true);
        var other = new CouponRedemptionRecord(2L,1L,2L,"coupon-code",null,"USE",new BigDecimal("700"),new BigDecimal("3000"),
                Instant.parse("2026-10-01T00:00:00Z"),Instant.parse("2026-10-02T00:00:00Z"),null,true);
        var result = calculator.calculate(coupon(),List.of(plugin, other));
        assertThat(result.status()).isEqualTo("RECORDED_ONLY");
        assertThat(result.useCount()).isEqualTo(2L);
        assertThat(result.discountAmount()).isEqualByComparingTo("1200");
        assertThat(result.appliedSales()).isEqualByComparingTo("7000");
        assertThat(result.missingReasons()).doesNotContain("ORDER_LINK_MISSING");
    }
    @Test void differentAmountsOnSameOrderRequireReview() {
        var result = calculator.calculate(coupon(),List.of(event(1,10L,"USE","1000","5000",null),event(2,10L,"USE","500","5000",null)));
        assertThat(result.discountAmount()).isNull(); assertThat(result.missingReasons()).contains("CONFLICTING_DUPLICATE_USE");
    }
    @Test void foreignIntegrationRecordIsNotAdded() {
        var use = event(1,10L,"USE","1000","5000",null);
        var wrong = new CouponRedemptionRecord(use.redemptionId(),1L,99L,"coupon-code",10L,"USE",use.discountAmount(),use.orderAmount(),use.occurredAt(),use.receivedAt(),null,false);
        var result = calculator.calculate(coupon(),List.of(wrong));
        assertThat(result.discountAmount()).isNull(); assertThat(result.missingReasons()).contains("EVENT_SOURCE_MISMATCH");
    }
    @Test void decimalAndLargeAmountsRemainExact() {
        var result = calculator.calculate(coupon(),List.of(event(1,10L,"USE","99999999999999999.99","99999999999999999.99",null),event(2,11L,"USE","0.01","0.01",null)));
        assertThat(result.discountAmount()).isEqualByComparingTo("100000000000000000.00"); assertThat(result.useCount()).isEqualTo(2);
        assertThat(result.issuedCount()).isNull(); assertThat(result.usageRate()).isNull(); assertThat(result.conversionRate()).isNull();
    }
    @Test void missingOrderAmountDoesNotEraseKnownCountAndDiscount() {
        var result = calculator.calculate(coupon(),List.of(event(1,10L,"USE","1000",null,null)));
        assertThat(result.useCount()).isEqualTo(1); assertThat(result.discountAmount()).isEqualByComparingTo("1000"); assertThat(result.appliedSales()).isNull();
    }
    @Test void partialCancellationIsNotAssumedToBeFullCancellation() {
        var result = calculator.calculate(coupon(),List.of(event(1,10L,"USE","1000","5000",null),event(2,10L,"CANCEL","-500",null,1L)));
        assertThat(result.useCount()).isNull(); assertThat(result.missingReasons()).contains("CANCEL_SEMANTICS_UNCONFIRMED");
    }
}
