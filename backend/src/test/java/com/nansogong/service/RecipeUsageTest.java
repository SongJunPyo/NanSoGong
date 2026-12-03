package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.dto.OptionQty;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.RecipeItem;
import com.nansogong.model.RecipeSource;
import com.nansogong.model.SalesOrderType;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.RecipeItemRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RecipeService.usageOf 흐름: 메뉴 1개 + 옵션 → 품목별 사용량.
 * 품목 엔티티(준표)가 아직 없어서 item 행은 SQL 로 직접 넣는다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class RecipeUsageTest {

    @Autowired RecipeService recipeService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired RecipeItemRepository recipeItemRepository;
    @Autowired JdbcTemplate jdbc;

    static final Instant START = Instant.parse("2025-01-01T00:00:00Z");
    final Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    Long storeId, americanoId, shotId, decafId;
    Long beanId, decafBeanId, cupId;

    @BeforeEach
    void setUp() {
        Member member = memberRepository.save(Member.create("usage-test", "hash", "테스트", "010-0000-0000"));
        storeId = storeRepository.save(Store.create(member.getId(), "1230000098", "테스트카페", "홍길동", LocalDate.of(2023, 1, 1))).getId();

        beanId = item("원두", "G");
        decafBeanId = item("디카페인 원두", "G");
        cupId = item("ICE컵", "EA");

        americanoId = menuRepository.save(Menu.create(storeId, "아이스 아메리카노", "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
        shotId = menuRepository.save(Menu.createOption(storeId, americanoId, "샷 추가", new BigDecimal("500"), MenuSource.POS)).getId();
        decafId = menuRepository.save(Menu.createOption(storeId, americanoId, "디카페인 변경", new BigDecimal("500"), MenuSource.POS)).getId();

        recipe(americanoId, beanId, "18", RecipeAppliesTo.ALL, START);
        recipe(americanoId, cupId, "1", RecipeAppliesTo.TAKEOUT_DELIVERY, START);   // 포장 때만 → 주문 유형 없는 usageOf 에서는 빠진다
        recipe(shotId, beanId, "9", RecipeAppliesTo.ALL, START);
        recipe(decafId, beanId, "-18", RecipeAppliesTo.ALL, START);
        recipe(decafId, decafBeanId, "18", RecipeAppliesTo.ALL, START);
    }

    @Test
    void 기본_메뉴만() {
        Map<Long, BigDecimal> usage = recipeService.usageOf(americanoId, List.of(), now);

        assertThat(usage).containsOnlyKeys(beanId);
        assertThat(usage.get(beanId)).isEqualByComparingTo("18");
    }

    @Test
    void 샷_추가_1개면_원두_27g() {
        Map<Long, BigDecimal> usage = recipeService.usageOf(americanoId, List.of(new OptionQty(shotId, 1)), now);

        assertThat(usage.get(beanId)).isEqualByComparingTo("27");
    }

    @Test
    void 샷_추가_2개면_원두_36g() {
        Map<Long, BigDecimal> usage = recipeService.usageOf(americanoId, List.of(new OptionQty(shotId, 2)), now);

        assertThat(usage.get(beanId)).isEqualByComparingTo("36");
    }

    @Test
    void 디카페인_변경은_원두_대신_디카페인_원두() {
        Map<Long, BigDecimal> usage = recipeService.usageOf(americanoId, List.of(new OptionQty(decafId, 1)), now);

        assertThat(usage).containsOnlyKeys(decafBeanId);   // 원두 18 - 18 = 0 → 빠짐
        assertThat(usage.get(decafBeanId)).isEqualByComparingTo("18");
    }

    @Test
    void 제외된_옵션은_사용량_0() {
        Map<Long, BigDecimal> usage = recipeService.usageOf(americanoId, List.of(new OptionQty(null, 1)), now);

        assertThat(usage.get(beanId)).isEqualByComparingTo("18");
    }

    @Test
    void 레시피가_바뀌면_판매_시각의_레시피로_계산() {
        Instant changedAt = Instant.parse("2026-01-01T00:00:00Z");
        RecipeItem old = recipeItemRepository.findByMenuIdAndValidToIsNull(americanoId).stream()
                .filter(r -> r.getItemId().equals(beanId)).findFirst().orElseThrow();
        old.close(changedAt);                                    // 기존 18g 은 2026-01-01 부로 끝
        recipe(americanoId, beanId, "20", RecipeAppliesTo.ALL, changedAt);   // 새 레시피 20g

        assertThat(recipeService.usageOf(americanoId, List.of(), Instant.parse("2025-06-01T00:00:00Z")).get(beanId))
                .isEqualByComparingTo("18");
        assertThat(recipeService.usageOf(americanoId, List.of(), now).get(beanId))
                .isEqualByComparingTo("20");
    }

    @Test
    void 레시피가_없으면_빈_결과() {
        Long noRecipe = menuRepository.save(Menu.create(storeId, "신메뉴", "커피", new BigDecimal("5000"), MenuSource.MANUAL)).getId();

        assertThat(recipeService.usageOf(noRecipe, List.of(), now)).isEmpty();
    }

    // ---- 주문 유형 (#357) ----

    @Test
    void 포장_배달_주문이면_포장_전용_줄도_더한다() {
        for (SalesOrderType type : List.of(SalesOrderType.TAKEOUT, SalesOrderType.DELIVERY)) {
            Map<Long, BigDecimal> usage = recipeService.usageOf(americanoId, List.of(), type, now);

            assertThat(usage).containsOnlyKeys(beanId, cupId);
            assertThat(usage.get(cupId)).isEqualByComparingTo("1");
        }
    }

    @Test
    void 매장_주문이면_매장_전용_줄만_더하고_포장_줄은_뺀다() {
        Long mugWashId = item("머그 세척제", "ML");
        recipe(americanoId, mugWashId, "2", RecipeAppliesTo.DINE_IN, START);

        Map<Long, BigDecimal> usage = recipeService.usageOf(americanoId, List.of(), SalesOrderType.DINE_IN, now);

        assertThat(usage).containsOnlyKeys(beanId, mugWashId);
    }

    @Test
    void 주문_유형을_모르면_ALL_줄만_주문_유형_없는_usageOf_와_같다() {
        Map<Long, BigDecimal> plain = recipeService.usageOf(americanoId, List.of(new OptionQty(shotId, 1)), now);

        assertThat(recipeService.usageOf(americanoId, List.of(new OptionQty(shotId, 1)), SalesOrderType.UNKNOWN, now)).isEqualTo(plain);
        assertThat(recipeService.usageOf(americanoId, List.of(new OptionQty(shotId, 1)), (SalesOrderType) null, now)).isEqualTo(plain);
        assertThat(plain).containsOnlyKeys(beanId);
    }

    @Test
    void 옵션의_포장_전용_줄도_같은_규칙() {
        Long sleeveId = item("슬리브", "EA");
        recipe(shotId, sleeveId, "1", RecipeAppliesTo.TAKEOUT_DELIVERY, START);

        assertThat(recipeService.usageOf(americanoId, List.of(new OptionQty(shotId, 2)), SalesOrderType.TAKEOUT, now).get(sleeveId))
                .isEqualByComparingTo("2");
        assertThat(recipeService.usageOf(americanoId, List.of(new OptionQty(shotId, 2)), SalesOrderType.DINE_IN, now))
                .doesNotContainKey(sleeveId);
    }

    @Test
    void 주문_유형_없는_기본_사용량은_ALL_줄만() {
        assertThat(recipeService.baseUsageOf(List.of(americanoId), now).get(americanoId)).containsOnlyKeys(beanId);
    }

    @Test
    void 매장_포장_기본_사용량을_한_번에_읽는다() {
        Long mugWashId = item("머그 세척제", "ML");
        recipe(americanoId, mugWashId, "2", RecipeAppliesTo.DINE_IN, START);
        Long noRecipe = menuRepository.save(Menu.create(storeId, "신메뉴", "커피", new BigDecimal("5000"), MenuSource.MANUAL)).getId();

        RecipeService.BaseUsageByOrderType both = recipeService.baseUsageByOrderType(List.of(americanoId, shotId, noRecipe), now);

        assertThat(both.dineIn()).containsOnlyKeys(americanoId, shotId);   // 레시피 없는 메뉴는 빠진다
        assertThat(both.dineIn().get(americanoId)).containsOnlyKeys(beanId, mugWashId);
        assertThat(both.dineIn().get(americanoId).get(beanId)).isEqualByComparingTo("18");
        assertThat(both.dineIn().get(americanoId).get(mugWashId)).isEqualByComparingTo("2");
        assertThat(both.takeout()).containsOnlyKeys(americanoId, shotId);
        assertThat(both.takeout().get(americanoId)).containsOnlyKeys(beanId, cupId);
        assertThat(both.takeout().get(americanoId).get(beanId)).isEqualByComparingTo("18");
        assertThat(both.takeout().get(americanoId).get(cupId)).isEqualByComparingTo("1");
        assertThat(both.dineIn().get(shotId).get(beanId)).isEqualByComparingTo("9");
        assertThat(both.takeout().get(shotId).get(beanId)).isEqualByComparingTo("9");
        assertThat(recipeService.baseUsageByOrderType(List.of(), now)).isEqualTo(new RecipeService.BaseUsageByOrderType(Map.of(), Map.of()));
    }

    @Test
    void 판매_주문_유형을_레시피_주문_유형으로() {
        assertThat(RecipeService.recipeTypeOf(SalesOrderType.DINE_IN)).isEqualTo(RecipeAppliesTo.DINE_IN);
        assertThat(RecipeService.recipeTypeOf(SalesOrderType.TAKEOUT)).isEqualTo(RecipeAppliesTo.TAKEOUT_DELIVERY);
        assertThat(RecipeService.recipeTypeOf(SalesOrderType.DELIVERY)).isEqualTo(RecipeAppliesTo.TAKEOUT_DELIVERY);
        assertThat(RecipeService.recipeTypeOf(SalesOrderType.UNKNOWN)).isNull();
        assertThat(RecipeService.recipeTypeOf(null)).isNull();
    }

    // ---- 도우미 ----

    private Long item(String name, String unit) {
        return jdbc.queryForObject(
                "INSERT INTO item (store_id, name, item_type, unit) VALUES (?, ?, 'INGREDIENT', ?) RETURNING item_id",
                Long.class, storeId, name, unit);
    }

    private void recipe(Long menuId, Long itemId, String qty, RecipeAppliesTo appliesTo, Instant from) {
        recipeItemRepository.saveAndFlush(RecipeItem.create(storeId, menuId, itemId, new BigDecimal(qty), appliesTo, RecipeSource.OWNER, from));
    }
}
