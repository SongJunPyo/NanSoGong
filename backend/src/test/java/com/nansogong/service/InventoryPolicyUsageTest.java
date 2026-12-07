package com.nansogong.service;

import com.nansogong.service.SalesSummaryService.OrderTypeCounts;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class InventoryPolicyUsageTest {

    @Test
    void 메뉴마다_포장_비율이_다르면_매장_데이터로_섞는_비중을_정한다() {
        // 전체 포장 비율 0.5, 메뉴 사이 실제 차이 τ² = (100·0.09 + 100·0.09 − 0.25) / (200 − 20000/200) = 0.1775
        Double k = InventoryPolicyService.estimateMixWeight(List.of(new OrderTypeCounts(20, 80, 0), new OrderTypeCounts(80, 20, 0)));

        assertThat(k).isCloseTo(0.25 / 0.1775 - 1, within(1e-9));
    }

    @Test
    void 추정한_비중이_하한보다_작으면_하한을_써서_판매가_적은_메뉴를_매장_비율_쪽으로_당긴다() {
        // 라떼 매장 50잔, 신메뉴 포장 1잔: 추정값은 음수 → 하한 5. 신메뉴 포장 몫이 100% 가 되지 않는다
        var menus = List.of(new OrderTypeCounts(50, 0, 0), new OrderTypeCounts(0, 1, 0));
        assertThat(InventoryPolicyService.estimateMixWeight(menus)).isNegative();
        assertThat(InventoryPolicyService.mixWeight(menus)).isEqualTo(InventoryPolicyService.MIN_MIX_WEIGHT);

        var recipes = new RecipeService.BaseUsageByOrderType(Map.of(), Map.of(2L, Map.of(20L, BigDecimal.ONE)));
        var mix = new SalesSummaryService.MenuOrderTypeMix(Map.of(1L, menus.get(0), 2L, menus.get(1)), new OrderTypeCounts(50, 1, 0));

        var usage = InventoryPolicyService.combineUsage(List.of(1L, 2L), recipes, Map.of(), mix);

        assertThat(usage.source()).isEqualTo(InventoryPolicyService.MixSource.MENU);
        assertThat(usage.byItem().get(20L).get(2L).doubleValue()).isCloseTo((1 + 5 * 1.0 / 51) / (1 + 5), within(1e-7));
    }

    @Test
    void 메뉴_사이_차이가_우연_수준이거나_메뉴가_하나면_매장_비율만_쓴다() {
        assertThat(InventoryPolicyService.mixWeight(List.of(new OrderTypeCounts(25, 25, 0), new OrderTypeCounts(25, 25, 0)))).isNull();
        assertThat(InventoryPolicyService.mixWeight(List.of(new OrderTypeCounts(20, 80, 0)))).isNull();
        assertThat(InventoryPolicyService.mixWeight(List.of(new OrderTypeCounts(0, 10, 0), new OrderTypeCounts(0, 3, 0)))).isNull();
    }

    @Test
    void 판매가_많은_메뉴는_메뉴_비율에_가깝고_판매가_없는_메뉴는_매장_비율을_쓴다() {
        // 메뉴 1 · 2 모두 포장 전용 품목 20 을 1개씩 쓴다. 메뉴 3 은 판매가 없다
        var recipes = new RecipeService.BaseUsageByOrderType(
                Map.of(1L, Map.of(10L, new BigDecimal("2"))),
                Map.of(1L, Map.of(10L, new BigDecimal("2"), 20L, BigDecimal.ONE),
                        2L, Map.of(20L, BigDecimal.ONE),
                        3L, Map.of(20L, BigDecimal.ONE)));
        var all = Map.of(1L, Map.of(10L, new BigDecimal("2")));
        var mix = new SalesSummaryService.MenuOrderTypeMix(
                Map.of(1L, new OrderTypeCounts(20, 80, 0), 2L, new OrderTypeCounts(80, 20, 0)),
                new OrderTypeCounts(100, 100, 0));

        var usage = InventoryPolicyService.combineUsage(List.of(1L, 2L, 3L), recipes, all, mix);

        double k = usage.weight();
        assertThat(usage.source()).isEqualTo(InventoryPolicyService.MixSource.MENU);
        assertThat(usage.byItem().get(10L).get(1L)).isEqualByComparingTo("2");   // 모든 유형에 2 라 비율과 무관
        assertThat(usage.byItem().get(20L).get(1L).doubleValue()).isCloseTo((80 + k * 0.5) / (100 + k), within(1e-7));
        assertThat(usage.byItem().get(20L).get(2L).doubleValue()).isCloseTo((20 + k * 0.5) / (100 + k), within(1e-7));
        assertThat(usage.byItem().get(20L).get(3L)).isEqualByComparingTo("0.5");
    }

    @Test
    void 유형_미상_판매는_ALL_줄만_쓴다() {
        // 메뉴 1 · 2 만 팔려 차이가 우연 수준 → 매장 비율 (매장 1 : 포장 1 : 미상 2)
        var recipes = new RecipeService.BaseUsageByOrderType(
                Map.of(1L, Map.of(10L, BigDecimal.ONE)),
                Map.of(1L, Map.of(10L, BigDecimal.ONE, 20L, BigDecimal.ONE)));
        var mix = new SalesSummaryService.MenuOrderTypeMix(
                Map.of(1L, new OrderTypeCounts(5, 5, 10), 2L, new OrderTypeCounts(5, 5, 10)),
                new OrderTypeCounts(10, 10, 20));

        var usage = InventoryPolicyService.combineUsage(List.of(1L), recipes, Map.of(1L, Map.of(10L, BigDecimal.ONE)), mix);

        assertThat(usage.weight()).isNull();
        assertThat(usage.source()).isEqualTo(InventoryPolicyService.MixSource.STORE);
        assertThat(usage.byItem().get(10L).get(1L)).isEqualByComparingTo("1");
        assertThat(usage.byItem().get(20L).get(1L)).isEqualByComparingTo("0.25");
    }

    @Test
    void 판매_이력이_없으면_매장_사용량만_쓴다() {
        var recipes = new RecipeService.BaseUsageByOrderType(
                Map.of(1L, Map.of(10L, BigDecimal.ONE)),
                Map.of(1L, Map.of(10L, BigDecimal.ONE, 20L, BigDecimal.ONE)));
        var mix = new SalesSummaryService.MenuOrderTypeMix(Map.of(), OrderTypeCounts.EMPTY);

        var usage = InventoryPolicyService.combineUsage(List.of(1L), recipes,
                Map.of(1L, Map.of(10L, BigDecimal.ONE)), mix);

        assertThat(usage.weight()).isNull();
        assertThat(usage.source()).isEqualTo(InventoryPolicyService.MixSource.NO_SALES);
        assertThat(usage.byItem()).containsKey(10L).doesNotContainKey(20L);
    }
}
