package com.nansogong.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 판매 항목 금액 계산 (DB 없이). amount = (unit_price + option_price) × quantity − discount_amount,
 * option_price = Σ(옵션 가격 × 옵션 qty). 경계값: 옵션 없음 · 할인 0 · 옵션 qty 2 · 소수 금액
 */
class SalesOrderItemAmountTest {

    private SalesOrderItem item(int quantity, String unitPrice, String discount, SalesOrderItemOption... options) {
        return SalesOrderItem.create(1L, 1L, 1, "M001", null, "아메리카노", quantity, 0,
                new BigDecimal(unitPrice), discount == null ? null : new BigDecimal(discount), List.of(options));
    }

    private SalesOrderItemOption option(int qty, String price) {
        return new SalesOrderItemOption("O001", "샷 추가", qty, new BigDecimal(price), null);
    }

    @Test
    void 옵션_없고_할인_없으면_단가_곱하기_수량() {
        SalesOrderItem item = item(2, "4500", null);

        assertThat(item.getOptionPrice()).isEqualByComparingTo("0");
        assertThat(item.getDiscountAmount()).isEqualByComparingTo("0");
        assertThat(item.getAmount()).isEqualByComparingTo("9000");
    }

    @Test
    void 옵션은_잔당_가격으로_더하고_할인을_뺀다() {
        // 아메리카노 4500 × 2잔 + 샷 500 (잔당 1개), 할인 1000 → (4500 + 500) × 2 − 1000
        SalesOrderItem item = item(2, "4500", "1000", option(1, "500"));

        assertThat(item.getOptionPrice()).isEqualByComparingTo("500");
        assertThat(item.getAmount()).isEqualByComparingTo("9000");
    }

    @Test
    void 옵션_qty가_2면_옵션_가격도_두_배() {
        // 샷 잔당 2개 → 옵션 가격 1000, 3잔 → (4500 + 1000) × 3
        SalesOrderItem item = item(3, "4500", "0", option(2, "500"));

        assertThat(item.getOptionPrice()).isEqualByComparingTo("1000");
        assertThat(item.getAmount()).isEqualByComparingTo("16500");
    }

    @Test
    void 소수_금액도_그대로_계산한다() {
        SalesOrderItem item = item(3, "1234.50", "0.50", option(1, "100.25"));

        assertThat(item.getAmount()).isEqualByComparingTo("4003.75");   // (1234.50 + 100.25) × 3 − 0.50
    }

    @Test
    void 새_항목은_차감_전_상태로_시작한다() {
        SalesOrderItem item = item(1, "4500", null);

        assertThat(item.getDeductStatus()).isEqualTo(SalesDeductStatus.PENDING);
        assertThat(item.getCanceledQuantity()).isZero();
        assertThat(item.getRefundedAmount()).isEqualByComparingTo("0");
    }

    @Test
    void 같은_옵션이_가격별로_따로_있으면_각각의_가격으로_더한다() {
        // 샷 500 + 무료 샷 0 → 옵션 가격 500 (샷 2개 × 500 = 1000 이 아님), 2잔 → (4500 + 500) × 2
        SalesOrderItem item = item(2, "4500", "0", option(1, "500"), option(1, "0"));

        assertThat(item.getOptionPrice()).isEqualByComparingTo("500");
        assertThat(item.getAmount()).isEqualByComparingTo("10000");
    }
}
