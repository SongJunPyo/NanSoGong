package com.nansogong.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 취소 재수신 규칙 (DB 없이). 취소 수량은 늘어나기만 하고, 오래된 재수신은 거른다 */
class SalesOrderCancelTest {

    private static final Instant T1 = Instant.parse("2026-11-27T01:00:00Z");
    private static final Instant T2 = Instant.parse("2026-11-27T02:00:00Z");

    private SalesOrderItem item(int quantity, int canceled) {
        return SalesOrderItem.create(1L, 1L, 1, "M001", null, "아메리카노", quantity, canceled,
                new BigDecimal("4500"), null, List.of());
    }

    private SalesOrder order(Instant sourceUpdatedAt) {
        return SalesOrder.receive(1L, 1L, "O-1", T1, null, new BigDecimal("9000"), null,
                SalesOrderStatus.COMPLETED, null, sourceUpdatedAt, Map.of());
    }

    @Test
    void 취소_수량은_늘어날_때만_바뀐다() {
        SalesOrderItem item = item(3, 0);

        item.increaseCanceledQuantity(1);
        item.increaseCanceledQuantity(3);   // 경계: 판매 수량과 같음 = 전체 취소

        assertThat(item.getCanceledQuantity()).isEqualTo(3);
    }

    @Test
    void 같거나_줄어든_값_판매_수량을_넘는_값은_막는다() {
        SalesOrderItem item = item(3, 1);

        assertThatThrownBy(() -> item.increaseCanceledQuantity(1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> item.increaseCanceledQuantity(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> item.increaseCanceledQuantity(4)).isInstanceOf(IllegalArgumentException.class);
        assertThat(item.getCanceledQuantity()).isEqualTo(1);
    }

    @Test
    void 수정_시각이_저장된_것보다_오래됐거나_같으면_오래된_데이터() {
        SalesOrder order = order(T2);

        assertThat(order.isStale(T1)).isTrue();
        assertThat(order.isStale(T2)).isTrue();    // 같은 시점 = 이미 반영한 데이터
        assertThat(order.isStale(T2.plusSeconds(1))).isFalse();
    }

    @Test
    void 수정_시각이_어느_한쪽이라도_없으면_오래됐다고_보지_않는다() {
        assertThat(order(null).isStale(T1)).isFalse();
        assertThat(order(T2).isStale(null)).isFalse();
    }

    @Test
    void 취소_반영은_비어_있는_값으로_기존_값을_지우지_않는다() {
        SalesOrder order = order(T1);

        order.applyCancel(SalesOrderStatus.CANCELED, T2, null);

        assertThat(order.getStatus()).isEqualTo(SalesOrderStatus.CANCELED);
        assertThat(order.getCanceledAt()).isEqualTo(T2);
        assertThat(order.getSourceUpdatedAt()).isEqualTo(T1);
    }
}
