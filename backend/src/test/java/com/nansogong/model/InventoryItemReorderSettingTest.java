package com.nansogong.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 품목의 부족 기준 설정 (#327): 최종 기준(reorder_point) = 직접 지정이면 그 수량, 자동이면 근거의 자동 기준.
 * 매일 산정(applyPolicy)은 직접 지정값을 덮어쓰지 않는다.
 */
class InventoryItemReorderSettingTest {

    InventoryItem item() {
        return InventoryItem.create(1L, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, "팩", new BigDecimal("1000"));
    }

    @Test
    void 새_품목은_자동_여유_1일이다() {
        InventoryItem item = item();

        assertThat(item.getReorderMode()).isEqualTo(InventoryReorderMode.AUTO);
        assertThat(item.getReorderBufferDays()).isEqualTo(1);
        assertThat(item.getManualReorderPoint()).isNull();
    }

    @Test
    void 자동이면_매일_산정한_자동_기준이_최종_기준이다() {
        InventoryItem item = item();

        item.applyPolicy(new BigDecimal("8000"), new BigDecimal("20000"), Map.of("autoReorderPoint", new BigDecimal("8000")));

        assertThat(item.getReorderPoint()).isEqualByComparingTo("8000");
        assertThat(item.getTargetQty()).isEqualByComparingTo("20000");
    }

    @Test
    void 직접_지정이면_매일_산정이_최종_기준을_바꾸지_않는다() {
        InventoryItem item = item();
        item.changeReorderSetting(InventoryReorderMode.MANUAL, 1, new BigDecimal("5000"));

        item.applyPolicy(new BigDecimal("8000"), new BigDecimal("20000"), Map.of("autoReorderPoint", new BigDecimal("8000")));

        assertThat(item.getReorderPoint()).isEqualByComparingTo("5000");
        assertThat(item.getManualReorderPoint()).isEqualByComparingTo("5000");
        assertThat(item.getPolicyBasis()).containsEntry("autoReorderPoint", new BigDecimal("8000"));   // 근거는 갱신
    }

    @Test
    void 자동으로_돌아가면_근거의_최신_자동_기준을_쓰고_직접_지정값을_지운다() {
        InventoryItem item = item();
        item.changeReorderSetting(InventoryReorderMode.MANUAL, 1, new BigDecimal("5000"));
        item.applyPolicy(new BigDecimal("8000"), null, Map.of("autoReorderPoint", 8000.5));   // DB JSON 이라 숫자 타입이 섞인다

        item.changeReorderSetting(InventoryReorderMode.AUTO, 2, null);

        assertThat(item.getReorderPoint()).isEqualByComparingTo("8000.5");
        assertThat(item.getManualReorderPoint()).isNull();
        assertThat(item.getReorderBufferDays()).isEqualTo(2);
    }

    @Test
    void 자동_기준이_없는데_자동으로_돌아가면_최종_기준이_비어_있다() {
        InventoryItem item = item();
        item.changeReorderSetting(InventoryReorderMode.MANUAL, 1, new BigDecimal("5000"));

        item.changeReorderSetting(InventoryReorderMode.AUTO, 1, null);

        assertThat(item.getReorderPoint()).isNull();
    }
}
