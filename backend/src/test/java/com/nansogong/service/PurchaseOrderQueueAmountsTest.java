package com.nansogong.service;

import com.nansogong.model.PurchaseOrderItem;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 쇼핑몰 주문 대기 금액 계산 (#464): 상품 금액 = Σ 줄 금액, 배송비 = Σ 줄 단독 배송비, 끝난 줄은 뺀다 */
class PurchaseOrderQueueAmountsTest {

    @Test
    void 줄_금액과_단독_배송비를_더한다() {
        var amounts = PurchaseOrderService.queueAmounts(List.of(line(9, "25000", "3000"), line(10, "20000", "3000")));

        assertThat(amounts.subtotal()).isEqualByComparingTo("425000");
        assertThat(amounts.shippingFee()).isEqualByComparingTo("6000");
    }

    @Test
    void 배송비가_0이거나_없으면_0으로_더한다() {
        var amounts = PurchaseOrderService.queueAmounts(List.of(line(2, "12000", "0"), line(1, "5000", null)));

        assertThat(amounts.subtotal()).isEqualByComparingTo("29000");
        assertThat(amounts.shippingFee()).isEqualByComparingTo("0");
    }

    @Test
    void 단가에_원_아래_자리가_있으면_줄마다_둘째_자리로_반올림해_더한다() {
        // 3 × 2,333.335 = 7,000.005 → 7,000.01 / 1 × 0.004 = 0.004 → 0.00
        var amounts = PurchaseOrderService.queueAmounts(List.of(line(3, "2333.335", "2500.50"), line(1, "0.004", "0")));

        assertThat(amounts.subtotal()).isEqualByComparingTo("7000.01");
        assertThat(amounts.shippingFee()).isEqualByComparingTo("2500.50");
    }

    @Test
    void 뺀_줄은_넣지_않고_다_빼면_0이다() {
        PurchaseOrderItem removed = line(9, "25000", "3000");
        removed.closeRemaining(PurchaseOrderService.QUEUE_REMOVE_REASON, Instant.now());

        var one = PurchaseOrderService.queueAmounts(List.of(removed, line(10, "20000", "3000")));
        assertThat(one.subtotal()).isEqualByComparingTo("200000");
        assertThat(one.shippingFee()).isEqualByComparingTo("3000");

        var none = PurchaseOrderService.queueAmounts(List.of(removed));
        assertThat(none.subtotal()).isEqualByComparingTo("0");
        assertThat(none.shippingFee()).isEqualByComparingTo("0");
    }

    private static PurchaseOrderItem line(int qty, String unitPrice, String shippingFee) {
        return PurchaseOrderItem.queued(1L, 1L, 1L, BigDecimal.valueOf(qty), new BigDecimal("1000"), new BigDecimal(unitPrice), "상품", "P-1",
                null, null, "팩", 1L, shippingFee == null ? null : new BigDecimal(shippingFee));
    }
}
