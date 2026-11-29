package com.nansogong.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 판매 항목의 재고 차감 상태 전이 (DB 없이). domain.md 판매 → 재고 차감 10 */
class SalesOrderItemDeductStatusTest {

    private SalesOrderItem pending() {
        return SalesOrderItem.create(1L, 1L, 1, "M001", null, "아메리카노", 2, 0, new BigDecimal("4500"), null, List.of());
    }

    @Test
    void 차감_전에서_완료_보완_필요_제외로_바뀐다() {
        SalesOrderItem done = pending();
        done.markDeductStatus(SalesDeductStatus.DONE, null);
        assertThat(done.getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);

        SalesOrderItem skipped = pending();
        skipped.markDeductStatus(SalesDeductStatus.SKIPPED, null);
        assertThat(skipped.getDeductStatus()).isEqualTo(SalesDeductStatus.SKIPPED);

        SalesOrderItem needsFix = pending();
        needsFix.markDeductStatus(SalesDeductStatus.NEEDS_FIX, "메뉴 미연결: M001");
        assertThat(needsFix.getDeductStatus()).isEqualTo(SalesDeductStatus.NEEDS_FIX);
        assertThat(needsFix.getProcessingError()).isEqualTo("메뉴 미연결: M001");
    }

    @Test
    void 보완한_뒤_다시_처리하면_완료가_되고_사유를_지운다() {
        SalesOrderItem item = pending();
        item.markDeductStatus(SalesDeductStatus.NEEDS_FIX, "레시피 없음");

        item.markDeductStatus(SalesDeductStatus.DONE, null);

        assertThat(item.getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
        assertThat(item.getProcessingError()).isNull();
    }

    @Test
    void 완료를_다시_완료로_바꾸면_아무것도_하지_않고_다른_상태로는_막는다() {
        SalesOrderItem item = pending();
        item.markDeductStatus(SalesDeductStatus.DONE, null);

        item.markDeductStatus(SalesDeductStatus.DONE, null);   // 재처리 = 그대로
        assertThatThrownBy(() -> item.markDeductStatus(SalesDeductStatus.NEEDS_FIX, "사유"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> item.markDeductStatus(SalesDeductStatus.SKIPPED, null))
                .isInstanceOf(IllegalStateException.class);
        assertThat(item.getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
    }

    @Test
    void 차감_전으로_되돌리거나_사유_없이_보완_필요로_둘_수_없다() {
        SalesOrderItem item = pending();

        assertThatThrownBy(() -> item.markDeductStatus(SalesDeductStatus.PENDING, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> item.markDeductStatus(SalesDeductStatus.NEEDS_FIX, " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> item.markDeductStatus(SalesDeductStatus.NEEDS_FIX, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(item.getDeductStatus()).isEqualTo(SalesDeductStatus.PENDING);
    }

    @Test
    void 사유가_255자를_넘으면_자른다() {
        SalesOrderItem item = pending();

        item.markDeductStatus(SalesDeductStatus.NEEDS_FIX, "가".repeat(300));

        assertThat(item.getProcessingError()).hasSize(255);
    }
}
