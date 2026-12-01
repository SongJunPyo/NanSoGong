package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuSource;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RecipeService.baseUsageByMenu (#129, 재고 운영 기준 #118 용): 매장 기본 메뉴별 1개당 품목 사용량을 한 번에.
 *
 * 라떼: 우유 200 · 원두 18 (ALL) + 컵 1 (포장만) / 샷 추가 옵션: 원두 9
 * 아메리카노: 원두 18 → 12-01 부터 20 으로 바뀜 (레시피 시점)
 * 품절 케이크: 케이크 1 (SOLD_OUT 은 들어간다) / 판매 중지 메뉴: 원두 18 (빠진다) / 레시피 없는 메뉴 (빠진다)
 * 삭제된 메뉴: 원두 18 (판매 중 그대로 deleted_at 만 기록, 빠진다)
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class RecipeBaseUsageTest {

    static final Instant START = Instant.parse("2025-01-01T00:00:00Z");
    static final Instant CHANGE = Instant.parse("2026-12-01T00:00:00Z");

    @Autowired RecipeService recipeService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired JdbcTemplate jdbc;

    Long storeId, otherStoreId, milkId, beanId, cupId, cakeId;
    Long latteId, shotId, americanoId, soldOutId, inactiveId, noRecipeId, deletedId, otherMenuId;

    @BeforeEach
    void setUp() {
        storeId = newStore();
        otherStoreId = newStore();
        milkId = item(storeId, "우유", "ML");
        beanId = item(storeId, "원두", "G");
        cupId = item(storeId, "컵", "EA");
        cakeId = item(storeId, "케이크", "EA");

        latteId = menu(storeId, "라떼");
        shotId = menuRepository.save(Menu.createOption(storeId, latteId, "샷 추가", new BigDecimal("500"), MenuSource.POS)).getId();
        americanoId = menu(storeId, "아메리카노");
        soldOutId = menu(storeId, "케이크");
        inactiveId = menu(storeId, "단종 메뉴");
        noRecipeId = menu(storeId, "레시피 없는 메뉴");
        deletedId = menu(storeId, "삭제한 메뉴");
        otherMenuId = menu(otherStoreId, "옆 가게 라떼");
        menuRepository.findById(soldOutId).orElseThrow().changeSaleStatus(MenuSaleStatus.SOLD_OUT);
        menuRepository.findById(inactiveId).orElseThrow().changeSaleStatus(MenuSaleStatus.INACTIVE);
        menuRepository.findById(deletedId).orElseThrow().delete(Instant.now());   // 판매 상태는 그대로 (ON_SALE)
        menuRepository.flush();

        recipe(latteId, milkId, "200", RecipeAppliesTo.ALL, START, null);
        recipe(latteId, beanId, "18", RecipeAppliesTo.ALL, START, null);
        recipe(latteId, cupId, "1", RecipeAppliesTo.TAKEOUT_DELIVERY, START, null);   // ALL 이 아니라 빠진다
        recipe(shotId, beanId, "9", RecipeAppliesTo.ALL, START, null);                 // 옵션은 더하지 않는다
        recipe(americanoId, beanId, "18", RecipeAppliesTo.ALL, START, CHANGE);
        recipe(americanoId, beanId, "20", RecipeAppliesTo.ALL, CHANGE, null);
        recipe(soldOutId, cakeId, "1", RecipeAppliesTo.ALL, START, null);
        recipe(inactiveId, beanId, "18", RecipeAppliesTo.ALL, START, null);
        recipe(deletedId, beanId, "18", RecipeAppliesTo.ALL, START, null);
        recipe(otherMenuId, item(otherStoreId, "우유", "ML"), "200", RecipeAppliesTo.ALL, START, null);
    }

    @Test
    void 기본_메뉴별_사용량을_한_번에_주고_옵션_판매중지_레시피없음_다른매장은_빠진다() {
        Map<Long, Map<Long, BigDecimal>> usage = recipeService.baseUsageByMenu(storeId, CHANGE.plusSeconds(60));

        assertThat(usage).containsOnlyKeys(latteId, americanoId, soldOutId);                  // 품절은 들어간다
        assertThat(usage.keySet()).containsExactly(latteId, americanoId, soldOutId);          // 메뉴 번호 순
        assertThat(usage.get(latteId)).containsOnlyKeys(milkId, beanId);                      // 포장 전용 컵 · 샷 옵션 제외
        assertThat(usage.get(latteId).get(milkId)).isEqualByComparingTo("200");
        assertThat(usage.get(latteId).get(beanId)).isEqualByComparingTo("18");
        assertThat(usage.get(americanoId).get(beanId)).isEqualByComparingTo("20");
    }

    @Test
    void 시점의_레시피로_계산한다() {
        Map<Long, Map<Long, BigDecimal>> before = recipeService.baseUsageByMenu(storeId, CHANGE.minusSeconds(60));
        assertThat(before.get(americanoId).get(beanId)).isEqualByComparingTo("18");
        assertThat(recipeService.baseUsageByMenu(storeId, START.minusSeconds(1))).isEmpty();   // 레시피 시작 전
    }

    @Test
    void 메뉴마다_usageOf_를_부른_값과_같다() {
        Instant at = CHANGE.plusSeconds(60);
        Map<Long, Map<Long, BigDecimal>> usage = recipeService.baseUsageByMenu(storeId, at);
        for (Long menuId : List.of(latteId, americanoId, soldOutId)) {
            Map<Long, BigDecimal> one = recipeService.usageOf(menuId, List.of(), at);
            assertThat(usage.get(menuId)).containsOnlyKeys(one.keySet().toArray(Long[]::new));
            one.forEach((itemId, qty) -> assertThat(usage.get(menuId).get(itemId)).isEqualByComparingTo(qty));
        }
        assertThat(recipeService.usageOf(noRecipeId, List.of(), at)).isEmpty();                // 빠진 이유와 같다
    }

    @Test
    void 삭제된_메뉴는_판매_상태와_레시피가_남아_있어도_빠진다() {
        Menu deleted = menuRepository.findById(deletedId).orElseThrow();
        assertThat(deleted.isDeleted()).isTrue();
        assertThat(deleted.getSaleStatus()).isEqualTo(MenuSaleStatus.ON_SALE);
        assertThat(recipeService.usageOf(deletedId, List.of(), CHANGE.plusSeconds(60))).isNotEmpty();   // 레시피는 남아 있다

        assertThat(recipeService.baseUsageByMenu(storeId, CHANGE.plusSeconds(60))).doesNotContainKey(deletedId);
    }

    @Test
    void 메뉴가_없는_매장은_빈_맵() {
        assertThat(recipeService.baseUsageByMenu(newStore(), Instant.now())).isEmpty();
    }

    private Long newStore() {
        Long memberId = memberRepository.save(Member.create("u" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        return storeRepository.save(Store.create(memberId, "%09d8".formatted(memberId), "사용량카페", "사장", LocalDate.of(2024, 1, 1))).getId();
    }

    private Long menu(Long store, String name) {
        return menuRepository.save(Menu.create(store, name, "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
    }

    private Long item(Long store, String name, String unit) {
        return jdbc.queryForObject("INSERT INTO item (store_id, name, item_type, unit) VALUES (?, ?, 'INGREDIENT', ?) RETURNING item_id",
                Long.class, store, name, unit);
    }

    private void recipe(Long menuId, Long itemId, String qty, RecipeAppliesTo appliesTo, Instant from, Instant to) {
        jdbc.update("INSERT INTO recipe_item (store_id, menu_id, item_id, quantity, applies_to, source, valid_from, valid_to) "
                        + "SELECT store_id, ?, ?, ?, ?, 'OWNER', ?, ? FROM menu WHERE menu_id = ?",
                menuId, itemId, new BigDecimal(qty), appliesTo.name(), Timestamp.from(from), to == null ? null : Timestamp.from(to), menuId);
    }
}
