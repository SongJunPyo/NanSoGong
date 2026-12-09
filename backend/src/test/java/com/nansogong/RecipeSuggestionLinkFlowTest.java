package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.Store;
import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.repository.SuggestionRepository;
import com.nansogong.service.RecipeService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 레시피 저장 시 AI 제안 연결 (#83, #78 결정): 레시피 저장 요청의 suggestionId → 새 recipe_item 행의 suggestion_id.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class RecipeSuggestionLinkFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired SuggestionRepository suggestionRepository;
    @Autowired RecipeService recipeService;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;

    MockMvc mvc;
    Long memberId, storeId, latteId, shotId, milkId, otherStoreId;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("link-owner", "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "1230000093", "내카페", "사장", LocalDate.of(2023, 1, 1))).getId();
        Long otherMember = memberRepository.save(Member.create("link-other", "hash", "옆", "010-0000-0001")).getId();
        otherStoreId = storeRepository.save(Store.create(otherMember, "1230000094", "옆카페", "옆", LocalDate.of(2023, 1, 1))).getId();
        latteId = menuRepository.save(Menu.create(storeId, "딸기라떼", "음료", new BigDecimal("5500"), MenuSource.MANUAL)).getId();
        shotId = menuRepository.save(Menu.createOption(storeId, latteId, "샷 추가", new BigDecimal("500"), MenuSource.MANUAL)).getId();
        milkId = jdbc.queryForObject("INSERT INTO item (store_id, name, item_type, unit) VALUES (?, '우유', 'INGREDIENT', 'ML') RETURNING item_id",
                Long.class, storeId);
    }

    @Test
    void 제안과_함께_저장하면_새_레시피_행에_연결된다() throws Exception {
        Long draft = suggestion(storeId, SuggestionType.MENU, "recipe-draft:menu:" + latteId, 1);
        save(latteId, draft).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].suggestionId").value(draft))
                .andExpect(jsonPath("$.items[0].source").value("OWNER"));       // 줄마다 출처는 지금은 항상 OWNER (#78)
        assertThat(openRows(latteId)).containsExactly(draft);
        assertThat(statusOf(draft)).isEqualTo("ACKNOWLEDGED");                // 쓴 초안은 검토 대기에서 빠진다
        var versions = recipeService.versionsOf(storeId, latteId, Instant.EPOCH, Instant.now().plusSeconds(1));
        assertThat(versions).singleElement().satisfies(version -> {
            assertThat(version.suggestionId()).isEqualTo(draft);
            assertThat(recipeService.versionOf(storeId, version.versionId()).items()).hasSize(1);
        });
    }

    @Test
    void 옵션_메뉴도_그_옵션의_초안이면_연결된다() throws Exception {
        save(latteId, null).andExpect(status().isOk());   // 옵션 저장은 기본 레시피와 더해 음수인지 본다
        Long draft = suggestion(storeId, SuggestionType.MENU, "recipe-draft:menu:" + shotId, 1);   // #220 옵션 초안
        save(shotId, draft).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].suggestionId").value(draft));
        assertThat(openRows(shotId)).containsExactly(draft);
    }

    @Test
    void 제안_없이_저장하면_비어_있다() throws Exception {
        save(latteId, null).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].suggestionId").value(nullValue()));
        assertThat(openRows(latteId)).containsExactly((Long) null);
    }

    @Test
    void 같은_메뉴에_두_번_저장하면_각각_그때_본_제안이_남는다() throws Exception {
        Long v1 = suggestion(storeId, SuggestionType.MENU, "recipe-draft:menu:" + latteId, 1);
        Long v2 = suggestion(storeId, SuggestionType.MENU, "recipe-draft:menu:" + latteId, 2);
        save(latteId, v1).andExpect(status().isOk());
        save(latteId, v2).andExpect(status().isOk());
        assertThat(openRows(latteId)).containsExactly(v2);
        assertThat(jdbc.queryForList("SELECT suggestion_id FROM recipe_item WHERE menu_id = ? AND valid_to IS NOT NULL", Long.class, latteId))
                .containsExactly(v1);                                              // 닫힌 레시피는 그때 본 제안 그대로

        save(latteId, null).andExpect(status().isOk());                            // 그 뒤 직접 고쳐 저장하면 새 행은 비어 있다
        assertThat(openRows(latteId)).containsExactly((Long) null);
    }

    @Test
    void 연결할_수_없는_제안은_400_이고_레시피는_그대로다() throws Exception {
        save(latteId, null).andExpect(status().isOk());
        entityManager.flush();
        Long before = jdbc.queryForObject("SELECT count(*) FROM recipe_item WHERE menu_id = ?", Long.class, latteId);

        Long otherStore = suggestion(otherStoreId, SuggestionType.MENU, "recipe-draft:menu:" + latteId, 1);
        Long coupon = suggestion(storeId, SuggestionType.COUPON, "recipe-draft:menu:" + latteId, 1);
        Long otherMenu = suggestion(storeId, SuggestionType.MENU, "recipe-draft:menu:" + (latteId + 1000), 1);
        Long mine = suggestion(storeId, SuggestionType.MENU, "recipe-draft:menu:" + latteId, 2);

        save(latteId, otherStore).andExpect(status().isBadRequest());             // 다른 매장 제안
        save(latteId, coupon).andExpect(status().isBadRequest());                 // MENU 제안이 아님
        save(latteId, otherMenu).andExpect(status().isBadRequest());              // 다른 메뉴의 초안
        save(latteId, 999_999_999L).andExpect(status().isBadRequest());           // 없는 번호
        save(shotId, mine).andExpect(status().isBadRequest());                    // 옵션에 기본 메뉴의 초안

        assertThat(jdbc.queryForObject("SELECT count(*) FROM recipe_item WHERE menu_id = ?", Long.class, latteId)).isEqualTo(before);
        assertThat(openRows(latteId)).containsExactly((Long) null);
        assertThat(statusOf(mine)).isEqualTo("PENDING");                           // 저장하지 못했으면 상태도 그대로
    }

    @Test
    void 대체된_옛_초안으로_저장하면_상태를_바꾸지_않는다() throws Exception {
        Long old = suggestion(storeId, SuggestionType.MENU, "recipe-draft:menu:" + latteId, 1);
        suggestionRepository.findById(old).orElseThrow().supersedeIfUndecided();   // 새 버전이 생겨 대체된 초안
        save(latteId, old).andExpect(status().isOk());
        assertThat(statusOf(old)).isEqualTo("SUPERSEDED");
    }

    // ---- 도우미 ----

    private String statusOf(Long suggestionId) {
        entityManager.flush();
        return jdbc.queryForObject("SELECT status FROM suggestion WHERE suggestion_id = ?", String.class, suggestionId);
    }

    private ResultActions save(Long menuId, Long suggestionId) throws Exception {
        boolean option = menuId.equals(shotId);
        String body = """
                { "items": [ { "itemId": %d, "quantity": %s } ]%s }
                """.formatted(milkId, option ? "50" : "200", suggestionId == null ? "" : ", \"suggestionId\": " + suggestionId);
        return mvc.perform(put("/api/stores/" + storeId + "/menus/" + menuId + "/recipe")
                .with(jwt().jwt(j -> j.subject(String.valueOf(memberId))))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private List<Long> openRows(Long menuId) {
        entityManager.flush();   // 옛 레시피 닫기(UPDATE)가 아직 DB 로 가지 않았을 수 있다 (테스트가 트랜잭션 하나라)
        return jdbc.queryForList("SELECT suggestion_id FROM recipe_item WHERE menu_id = ? AND valid_to IS NULL", Long.class, menuId);
    }

    private Long suggestion(Long store, SuggestionType type, String workflowKey, int version) {
        return suggestionRepository.save(Suggestion.createByAi(store, workflowKey, version, null, type, 100, "딸기라떼 레시피 초안", null,
                Map.of("menuName", "딸기라떼"), Map.of("valid", true), null, LocalDate.of(2026, 11, 30), null)).getId();
    }
}
