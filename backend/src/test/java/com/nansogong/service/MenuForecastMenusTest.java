package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.dto.MenuForecastTarget;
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
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MenuService.forecastMenus (#267, 수요예측 스케줄러의 AgentForecastInputService.build 용): 예측할 기본 메뉴와 분류.
 * RecipeService.baseUsageByMenu 와 같은 범위다 — 옵션 · 삭제 · 판매 중지(INACTIVE)는 빠지고 품절(SOLD_OUT)은 들어간다.
 * 레시피 유무는 보지 않는다 (재고 운영 기준이 이 예측에 메뉴별 사용량을 곱한다).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class MenuForecastMenusTest {

    @Autowired MenuService menuService;
    @Autowired RecipeService recipeService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired JdbcTemplate jdbc;

    Long storeId, otherStoreId;
    Long latteId, soldOutId, noCategoryId, inactiveId, deletedId;

    @BeforeEach
    void setUp() {
        storeId = newStore();
        otherStoreId = newStore();

        latteId = menu(storeId, "라떼", "커피");
        soldOutId = menu(storeId, "품절 케이크", "디저트");
        noCategoryId = menu(storeId, "분류 없는 메뉴", null);
        inactiveId = menu(storeId, "단종 메뉴", "커피");
        deletedId = menu(storeId, "삭제한 메뉴", "커피");
        menuRepository.save(Menu.createOption(storeId, latteId, "샷 추가", new BigDecimal("500"), MenuSource.POS));
        menu(otherStoreId, "옆 가게 라떼", "커피");

        menuRepository.findById(soldOutId).orElseThrow().changeSaleStatus(MenuSaleStatus.SOLD_OUT);
        menuRepository.findById(inactiveId).orElseThrow().changeSaleStatus(MenuSaleStatus.INACTIVE);
        menuRepository.findById(deletedId).orElseThrow().delete(Instant.now());   // 판매 상태는 ON_SALE 그대로
        menuRepository.flush();
    }

    @Test
    void 기본_메뉴를_번호_순으로_주고_옵션_판매중지_삭제_다른매장은_빠진다() {
        assertThat(menuService.forecastMenus(storeId))
                .extracting(MenuForecastTarget::menuId)
                .containsExactly(latteId, soldOutId, noCategoryId);   // 품절은 들어간다
    }

    @Test
    void 분류를_그대로_주고_넣지_않은_메뉴는_null_이다() {
        assertThat(menuService.forecastMenus(storeId)).containsExactly(
                new MenuForecastTarget(latteId, "커피"),
                new MenuForecastTarget(soldOutId, "디저트"),
                new MenuForecastTarget(noCategoryId, null));
    }

    @Test
    void 레시피가_없어도_예측_대상에_넣는다() {
        // 레시피를 하나도 넣지 않았는데도 세 메뉴가 그대로 나온다 (baseUsageByMenu 와 달리 레시피 유무를 보지 않는다)
        assertThat(recipeService.baseUsageByMenu(storeId, Instant.now())).isEmpty();
        assertThat(menuService.forecastMenus(storeId)).hasSize(3);
    }

    @Test
    void 재고_운영_기준이_보는_메뉴는_모두_예측_대상이다() {
        Long beanId = item(storeId, "원두", "G");
        recipe(latteId, beanId, "18");
        recipe(inactiveId, beanId, "18");   // 판매 중지라 양쪽에서 다 빠진다

        Set<Long> forecast = menuService.forecastMenus(storeId).stream()
                .map(MenuForecastTarget::menuId).collect(Collectors.toSet());

        assertThat(recipeService.baseUsageByMenu(storeId, Instant.now()).keySet())
                .containsExactly(latteId)
                .isSubsetOf(forecast);
    }

    @Test
    void 메뉴가_없는_매장은_빈_목록() {
        assertThat(menuService.forecastMenus(newStore())).isEmpty();
    }

    private Long newStore() {
        Long memberId = memberRepository.save(Member.create("u" + UUID.randomUUID().toString().substring(0, 20),
                "hash", "사장", "010-0000-0000")).getId();
        return storeRepository.save(Store.create(memberId, "%09d7".formatted(memberId), "예측카페", "사장",
                LocalDate.of(2024, 1, 1))).getId();
    }

    private Long menu(Long store, String name, String category) {
        return menuRepository.save(Menu.create(store, name, category, new BigDecimal("4500"), MenuSource.POS)).getId();
    }

    private Long item(Long store, String name, String unit) {
        return jdbc.queryForObject("INSERT INTO item (store_id, name, item_type, unit) VALUES (?, ?, 'INGREDIENT', ?) RETURNING item_id",
                Long.class, store, name, unit);
    }

    private void recipe(Long menuId, Long itemId, String qty) {
        jdbc.update("INSERT INTO recipe_item (store_id, menu_id, item_id, quantity, applies_to, source, valid_from, valid_to) "
                        + "SELECT store_id, ?, ?, ?, ?, 'OWNER', ?, NULL FROM menu WHERE menu_id = ?",
                menuId, itemId, new BigDecimal(qty), RecipeAppliesTo.ALL.name(),
                Timestamp.from(Instant.parse("2025-01-01T00:00:00Z")), menuId);
    }
}
