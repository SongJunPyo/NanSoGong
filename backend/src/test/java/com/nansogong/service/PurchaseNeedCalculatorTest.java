package com.nansogong.service;

import com.nansogong.model.InventoryStockStatus;
import com.nansogong.model.PurchaseNeedReason;
import com.nansogong.service.PurchaseNeedCalculator.Result;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static com.nansogong.model.InventoryStockStatus.CHECK_NEEDED;
import static com.nansogong.model.InventoryStockStatus.ENOUGH;
import static com.nansogong.model.InventoryStockStatus.NOT_INITIALIZED;
import static com.nansogong.model.InventoryStockStatus.SHORTAGE;
import static org.assertj.core.api.Assertions.assertThat;

/** 발주 필요량 계산 (#222): 필요량 = 목표 − 추정 재고 − 입고 예정, 구매 수량 = ⌈필요량 ÷ 포장 규격⌉ */
class PurchaseNeedCalculatorTest {

    private static final BigDecimal PACK_1L = new BigDecimal("1000");

    private static Result calc(InventoryStockStatus status, String estimated, String incoming, String target, BigDecimal packSize,
                               boolean hasSupplier) {
        return PurchaseNeedCalculator.calculate(status, estimated == null ? null : new BigDecimal(estimated),
                incoming == null ? null : new BigDecimal(incoming), null, target == null ? null : new BigDecimal(target), packSize, hasSupplier);
    }

    @Test
    void 우유_예시_필요량과_구매_수량() {
        Result r = calc(SHORTAGE, "20000", "12000", "116000", PACK_1L, true);
        assertThat(r.needQty()).isEqualByComparingTo("84000");
        assertThat(r.orderQty()).isEqualByComparingTo("84");
        assertThat(r.reasons()).isEmpty();
    }

    @Test
    void 구매_수량은_올림하고_나눠떨어지면_그대로() {
        assertThat(calc(SHORTAGE, "20500", "0", "116000", PACK_1L, true).orderQty()).isEqualByComparingTo("96");     // 95.5 → 96
        assertThat(calc(SHORTAGE, "20000.001", "0", "116000", PACK_1L, true).orderQty()).isEqualByComparingTo("96"); // 95.999999 → 96
        assertThat(calc(SHORTAGE, "16000", "0", "116000", PACK_1L, true).orderQty()).isEqualByComparingTo("100");    // 정확히 100
        assertThat(calc(SHORTAGE, "0", "0", "7.5", new BigDecimal("2.5"), true).orderQty()).isEqualByComparingTo("3"); // 소수 포장 규격
        assertThat(calc(SHORTAGE, "0.5", null, "3", BigDecimal.ONE, true).needQty()).isEqualByComparingTo("2.5");   // 입고 예정 없음 = 0
    }

    @Test
    void 입고_예정으로_채워지면_필요량_0_사유_COVERED_BY_INCOMING() {
        Result covered = calc(SHORTAGE, "2000", "10000", "10000", PACK_1L, true);
        assertThat(covered.needQty()).isEqualByComparingTo("0");
        assertThat(covered.orderQty()).isEqualByComparingTo("0");
        assertThat(covered.reasons()).containsExactly(PurchaseNeedReason.COVERED_BY_INCOMING);

        // 입고 예정 없이도 목표 이상이면 필요 없음 (사유 없음)
        Result enough = calc(ENOUGH, "12000", "0", "10000", PACK_1L, true);
        assertThat(enough.needQty()).isEqualByComparingTo("0");
        assertThat(enough.reasons()).isEmpty();
    }

    @Test
    void 도착_예정일이_지난_입고_예정은_계산에_넣고_사유로_알린다() {
        // 우유: 12팩 주문했는데 도착 예정일이 지났다 → 그래도 들어올 양으로 세고(필요량 0), 확인하라고 알린다
        Result overdue = PurchaseNeedCalculator.calculate(SHORTAGE, new BigDecimal("20000"), new BigDecimal("100000"),
                new BigDecimal("12000"), new BigDecimal("116000"), PACK_1L, true);
        assertThat(overdue.needQty()).isEqualByComparingTo("0");
        assertThat(overdue.reasons()).containsExactly(PurchaseNeedReason.COVERED_BY_INCOMING, PurchaseNeedReason.INCOMING_OVERDUE);

        // 지난 양이 0 이면 사유 없음
        assertThat(PurchaseNeedCalculator.calculate(SHORTAGE, new BigDecimal("20000"), new BigDecimal("12000"), BigDecimal.ZERO,
                new BigDecimal("116000"), PACK_1L, true).reasons()).isEmpty();
        // 계산할 수 없는 품목에도 함께 알린다
        assertThat(PurchaseNeedCalculator.calculate(NOT_INITIALIZED, null, new BigDecimal("1000"), new BigDecimal("1000"),
                new BigDecimal("5000"), PACK_1L, false).reasons())
                .containsExactly(PurchaseNeedReason.NOT_INITIALIZED, PurchaseNeedReason.INCOMING_OVERDUE, PurchaseNeedReason.NO_SUPPLIER);
    }

    @Test
    void 계산할_수_없으면_0이_아니라_null과_사유() {
        Result none = calc(NOT_INITIALIZED, null, "1000", "10000", PACK_1L, true);
        assertThat(none.needQty()).isNull();
        assertThat(none.orderQty()).isNull();
        assertThat(none.reasons()).containsExactly(PurchaseNeedReason.NOT_INITIALIZED);

        assertThat(calc(CHECK_NEEDED, "-400", "0", "10000", PACK_1L, true).reasons()).containsExactly(PurchaseNeedReason.CHECK_NEEDED);
        Result noTarget = calc(SHORTAGE, "0", "0", null, PACK_1L, true);
        assertThat(noTarget.needQty()).isNull();
        assertThat(noTarget.reasons()).containsExactly(PurchaseNeedReason.NO_TARGET);
    }

    @Test
    void 포장_규격_없음_거래처_없음은_필요량은_계산하고_사유를_함께() {
        Result noPack = calc(SHORTAGE, "1000", "0", "5000", null, false);
        assertThat(noPack.needQty()).isEqualByComparingTo("4000");
        assertThat(noPack.orderQty()).isNull();
        assertThat(noPack.reasons()).containsExactly(PurchaseNeedReason.NO_PACK_SIZE, PurchaseNeedReason.NO_SUPPLIER);

        Result noSupplier = calc(SHORTAGE, "1000", "0", "5000", PACK_1L, false);
        assertThat(noSupplier.orderQty()).isEqualByComparingTo("4");
        assertThat(noSupplier.reasons()).containsExactly(PurchaseNeedReason.NO_SUPPLIER);

        // 초기 재고도 거래처도 없으면 둘 다
        assertThat(calc(NOT_INITIALIZED, null, "0", null, PACK_1L, false).reasons())
                .containsExactly(PurchaseNeedReason.NOT_INITIALIZED, PurchaseNeedReason.NO_SUPPLIER);
    }
}
