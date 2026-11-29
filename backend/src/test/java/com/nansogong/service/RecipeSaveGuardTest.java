package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.dto.OptionQty;
import com.nansogong.dto.RecipeSaveRequest;
import com.nansogong.dto.RecipeSaveRequest.Line;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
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
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 레시피 저장 막기 (#71, #54 합의 4 · 5): 판매 차감이 빈 결과 · 음수 사용량을 받지 않게 저장 단계에서 막는다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class RecipeSaveGuardTest {

    @Autowired RecipeService recipeService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired JdbcTemplate jdbc;

    Long memberId, storeId, latteId, decafId, oatId;
    Long beanId, milkId, oatMilkId, cupId, syrupId;

    @BeforeEach
    void setUp() {
        memberId = memberRepository.save(Member.create("recipe-guard", "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d1".formatted(memberId), "가드카페", "사장", LocalDate.of(2023, 1, 1))).getId();
        beanId = item("원두", "G");
        milkId = item("우유", "ML");
        oatMilkId = item("오트밀크", "ML");
        cupId = item("테이크아웃컵", "EA");
        syrupId = item("바닐라 시럽", "ML");

        latteId = menuRepository.save(Menu.create(storeId, "카페라떼", "커피", new BigDecimal("5000"), MenuSource.MANUAL)).getId();
        decafId = menuRepository.save(Menu.createOption(storeId, latteId, "디카페인 변경", new BigDecimal("500"), MenuSource.MANUAL)).getId();
        oatId = menuRepository.save(Menu.createOption(storeId, latteId, "오트밀크 변경", new BigDecimal("500"), MenuSource.MANUAL)).getId();
        save(latteId, line(beanId, "18"), line(milkId, "200"));
    }

    // ---- 합의 4: 빈 레시피 ----

    @Test
    void 메뉴_레시피를_빈_목록으로_저장하면_400_기존_레시피_그대로() {
        assertBadRequest(() -> save(latteId));
        assertThat(recipeService.getRecipe(memberId, storeId, latteId).items()).hasSize(2);
    }

    @Test
    void 메뉴_레시피에_주문_유형_전용_줄만_있으면_400_기존_레시피_그대로() {
        // usageOf 는 ALL 줄만 읽어서, 이대로 저장되면 이 메뉴의 판매는 모두 레시피 없음(NEEDS_FIX)이 된다
        assertBadRequest(() -> save(latteId, new Line(beanId, new BigDecimal("18"), RecipeAppliesTo.DINE_IN),
                new Line(cupId, BigDecimal.ONE, RecipeAppliesTo.TAKEOUT_DELIVERY)));
        assertThat(recipeService.getRecipe(memberId, storeId, latteId).items()).hasSize(2);
    }

    @Test
    void 옵션_레시피는_주문_유형_전용_줄만_있어도_된다() {
        save(latteId, line(beanId, "18"), line(milkId, "200"), new Line(cupId, BigDecimal.ONE, RecipeAppliesTo.TAKEOUT_DELIVERY));
        save(oatId, new Line(cupId, new BigDecimal("-1"), RecipeAppliesTo.TAKEOUT_DELIVERY));
        assertThat(recipeService.getRecipe(memberId, storeId, oatId).items()).hasSize(1);
    }

    @Test
    void 옵션_레시피는_빈_목록으로_지울_수_있다() {
        save(oatId, line(milkId, "-200"), line(oatMilkId, "200"));
        save(oatId);
        assertThat(recipeService.getRecipe(memberId, storeId, oatId).items()).isEmpty();
    }

    // ---- 합의 5: 옵션 과다 차감 ----

    @Test
    void 옵션이_기본보다_많이_빼면_400() {
        assertBadRequest(() -> save(decafId, line(beanId, "-18.001")));
        assertThat(recipeService.getRecipe(memberId, storeId, decafId).items()).isEmpty();
    }

    @Test
    void 기본만큼_빼서_0이_되는_옵션은_된다() {
        // 디카페인: 원두 -18 + 디카페인 원두는 다른 품목이라 따로 더한다
        save(decafId, line(beanId, "-18"), line(syrupId, "5"));
        assertThat(recipeService.usageOf(latteId, List.of(new OptionQty(decafId, 1)), Instant.now()))
                .doesNotContainKey(beanId);   // 0 이 된 품목은 빠진다 (usageOf 규칙)
    }

    @Test
    void 기본에_없는_재료를_빼는_옵션은_400() {
        assertBadRequest(() -> save(oatId, line(oatMilkId, "-1")));
    }

    @Test
    void 기본에_없는_재료를_더하는_옵션은_된다() {
        save(oatId, line(milkId, "-200"), line(oatMilkId, "200"));
        assertThat(recipeService.getRecipe(memberId, storeId, oatId).items()).hasSize(2);
    }

    @Test
    void 기본_레시피를_줄여서_지금_옵션이_넘치면_400_기존_그대로() {
        save(oatId, line(milkId, "-200"), line(oatMilkId, "200"));

        ResponseStatusException e = assertBadRequest(() -> save(latteId, line(beanId, "18"), line(milkId, "150")));
        assertThat(e.getReason()).contains("오트밀크 변경").contains("우유");
        assertThat(recipeService.getRecipe(memberId, storeId, latteId).items())
                .anySatisfy(r -> assertThat(r.quantity()).isEqualByComparingTo("200"));   // 기본 레시피는 바뀌지 않음
    }

    @Test
    void 주문_유형별로_따진다() {
        // 컵은 포장 · 배달에서만 쓴다
        save(latteId, line(beanId, "18"), line(milkId, "200"), new Line(cupId, BigDecimal.ONE, RecipeAppliesTo.TAKEOUT_DELIVERY));

        // 포장 · 배달에서만 컵을 빼면 그 유형은 1 - 1 = 0 → 된다
        save(oatId, new Line(cupId, new BigDecimal("-1"), RecipeAppliesTo.TAKEOUT_DELIVERY));
        // 모든 주문에서 컵을 빼면 매장 주문은 0 - 1 → 400
        assertBadRequest(() -> save(oatId, line(cupId, "-1")));
    }

    // ---- 도우미 ----

    private void save(Long menuId, Line... lines) {
        recipeService.saveRecipe(memberId, storeId, menuId, new RecipeSaveRequest(List.of(lines)));
    }

    private static Line line(Long itemId, String quantity) {
        return new Line(itemId, new BigDecimal(quantity), null);
    }

    private Long item(String name, String unit) {
        return jdbc.queryForObject(
                "INSERT INTO item (store_id, name, item_type, unit) VALUES (?, ?, 'INGREDIENT', ?) RETURNING item_id",
                Long.class, storeId, name, unit);
    }

    private ResponseStatusException assertBadRequest(Runnable call) {
        ResponseStatusException[] caught = new ResponseStatusException[1];
        assertThatThrownBy(call::run)
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> {
                    caught[0] = (ResponseStatusException) e;
                    assertThat(caught[0].getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                });
        return caught[0];
    }
}
