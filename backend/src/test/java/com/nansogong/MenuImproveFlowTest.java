package com.nansogong;

import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuSource;
import com.nansogong.model.Store;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.StoreRepository;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AI 메뉴 개선 추천 (#185) 흐름: 그룹별 목표 원가율 → 후보 계산 → 내부 API(맥락 · 제안 저장 확인) → 화면 API(목록 · 상세).
 * AI 는 부르지 않는다. Python 이 할 일(맥락 조회 · 제안 저장)을 내부 API 로 직접 보낸다. 작업 시작(Python 호출)은 MenuImproveStartFlowTest.
 *
 * 품목 단가 (90일 전 → 1일 전): 원두 G 25 → 25 · 우유(유제품) ML 2.5 → 4 · 컵 EA 100 → 120 · 쿠키반죽 G 10 → 10
 * 메뉴 (카테고리 커피 = 음료, 디저트 = 푸드, 모두 90일 전 등록):
 * <ul>
 *   <li>카페라떼 4,000 = 원두 18 + 우유 200 + 컵 1 → 원가 1,050 → 1,370 (원가율 34.3%, 이익 2,950 → 2,630 = −10.8%) · 우유 든 음료</li>
 *   <li>아메리카노 3,000 (3일 전 3,500 에서 내림) = 원두 18 + 컵 1 → 550 → 570 (19.0%, 이익 2,950 → 2,430 = −17.6%) · 우유 없는 음료</li>
 *   <li>에스프레소 2,500 = 원두 18 → 450 (18.0%, 변화 없음)</li>
 *   <li>쿠키 2,000 = 쿠키반죽 50 → 500 (25.0%, 변화 없음) · 디저트</li>
 *   <li>신메뉴 3,000 레시피 없음 · 딸기라떼 판매 중지</li>
 * </ul>
 */
@SpringBootTest(properties = "app.internal.token=" + MenuImproveFlowTest.TOKEN)
@Import(TestcontainersConfig.class)
@Transactional
class MenuImproveFlowTest {

    static final String TOKEN = "test-internal-token";

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired AgentJobRepository agentJobRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper jsonMapper;
    @Autowired EntityManager entityManager;

    MockMvc mvc;
    Long memberId, storeId, latteId, americanoId, espressoId, cookieId, newMenuId, strawberryId;
    String base;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = storeRepository.save(Store.create(memberId, "%09d5".formatted(memberId), "개선카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        base = "/api/stores/" + storeId + "/menus";
        jdbc.update("INSERT INTO menu_category (store_id, name, menu_group) VALUES (?, '커피', 'DRINK'), (?, '디저트', 'FOOD')", storeId, storeId);

        Long bean = item("원두", "G", "원두", "25", "25");
        Long milk = item("우유", "ML", "유제품", "2.5", "4");
        Long cup = item("컵", "EA", "포장재", "100", "120");
        Long dough = item("쿠키반죽", "G", "디저트", "10", "10");

        latteId = menu("카페라떼", "커피", "4000");
        americanoId = menu("아메리카노", "커피", "3000");
        espressoId = menu("에스프레소", "커피", "2500");
        cookieId = menu("쿠키", "디저트", "2000");
        newMenuId = menu("신메뉴", "커피", "3000");
        strawberryId = menu("딸기라떼", "커피", "5000");
        menuRepository.findById(strawberryId).orElseThrow().changeSaleStatus(MenuSaleStatus.INACTIVE);
        menuRepository.flush();
        jdbc.update("UPDATE menu SET created_at = now() - interval '90 days' WHERE store_id = ?", storeId);
        jdbc.update("INSERT INTO menu_price_history (store_id, menu_id, before_price, after_price, changed_at) VALUES (?, ?, 3500, 3000, now() - interval '3 days')",
                storeId, americanoId);

        recipe(latteId, bean, "18");
        recipe(latteId, milk, "200");
        recipe(latteId, cup, "1");
        recipe(americanoId, bean, "18");
        recipe(americanoId, cup, "1");
        recipe(espressoId, bean, "18");
        recipe(cookieId, dough, "50");
        recipe(strawberryId, milk, "300");
        entityManager.clear();   // SQL 로 바꾼 등록 시각을 JPA 가 다시 읽게 (같은 트랜잭션의 캐시에 지금 시각이 남아 있다)
    }

    // ---- 설정 · 후보 ----

    @Test
    void 그룹별_목표_원가율은_따로_저장하고_기본값과_섞이지_않는다() throws Exception {
        user(get(base + "/settings"))
                .andExpect(jsonPath("$.targetCostRate").value(30.0))
                .andExpect(jsonPath("$.isDefault").value(true))
                .andExpect(jsonPath("$.milkDrinkCostRate").value(nullValue()));

        user(put(base + "/settings/group-cost-rates"), "{\"milkDrinkCostRate\":32,\"dessertCostRate\":20}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isDefault").value(true))                       // 그룹 값만 정해도 기본값은 그대로 서버 기본값
                .andExpect(jsonPath("$.drinkCostRate").value(nullValue()))
                .andExpect(jsonPath("$.milkDrinkCostRate").value(32.0))
                .andExpect(jsonPath("$.dessertCostRate").value(20.0));

        user(put(base + "/settings"), "{\"targetCostRate\":35}")
                .andExpect(jsonPath("$.targetCostRate").value(35.0))
                .andExpect(jsonPath("$.isDefault").value(false))
                .andExpect(jsonPath("$.milkDrinkCostRate").value(32.0));              // 기본값을 바꿔도 그룹 값은 남는다

        user(put(base + "/settings/group-cost-rates"), "{\"milkDrinkCostRate\":0}").andExpect(status().isBadRequest());
        user(put(base + "/settings/group-cost-rates"), "{\"dessertCostRate\":100.001}").andExpect(status().isBadRequest());
        user(put(base + "/settings/group-cost-rates"), "{}")
                .andExpect(jsonPath("$.milkDrinkCostRate").value(nullValue()))         // 보내지 않은 칸은 비운다
                .andExpect(jsonPath("$.targetCostRate").value(35.0));
    }

    @Test
    void 후보는_원가율이_목표를_넘거나_이익이_10퍼센트_이상_줄어든_판매_중_메뉴다() throws Exception {
        // 기본 30% : 카페라떼(34.3% · −10.8%) · 아메리카노(가격 인하로 −17.6%). 쿠키(25%) · 에스프레소는 아님
        user(get(base + "/improve-candidates"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profitDropRate").value(10))
                .andExpect(jsonPath("$.candidates[*].name").value(contains("카페라떼", "아메리카노")))   // 목표를 많이 넘은 순
                .andExpect(jsonPath("$.candidates[0].costGroup").value("MILK_DRINK"))
                .andExpect(jsonPath("$.candidates[0].cost").value(1370.0))
                .andExpect(jsonPath("$.candidates[0].costRate").value(34.3))
                .andExpect(jsonPath("$.candidates[0].targetCostRate").value(30.0))
                .andExpect(jsonPath("$.candidates[0].targetCostRateDefault").value(true))
                .andExpect(jsonPath("$.candidates[0].previousCost").value(1050.0))
                .andExpect(jsonPath("$.candidates[0].previousGrossProfit").value(2950.0))
                .andExpect(jsonPath("$.candidates[0].profitChangeRate").value(-10.8))
                .andExpect(jsonPath("$.candidates[0].reasons").value(contains("COST_RATE_OVER_TARGET", "PROFIT_DROPPED")))
                .andExpect(jsonPath("$.candidates[1].costGroup").value("DRINK"))
                .andExpect(jsonPath("$.candidates[1].previousPrice").value(3500.0))             // 가격 변경 기록으로 되짚은 그때 판매가
                .andExpect(jsonPath("$.candidates[1].profitChangeRate").value(-17.6))
                .andExpect(jsonPath("$.candidates[1].reasons").value(contains("PROFIT_DROPPED")))
                .andExpect(jsonPath("$.excluded", hasSize(1)))                                    // 판매 중지 딸기라떼는 아예 빠진다
                .andExpect(jsonPath("$.excluded[0].name").value("신메뉴"))
                .andExpect(jsonPath("$.excluded[0].reason").value("NO_RECIPE"));

        // 디저트 목표 20% → 쿠키(25%)도 후보. 우유 든 음료 35% → 카페라떼는 이익 감소로만 후보
        user(put(base + "/settings/group-cost-rates"), "{\"milkDrinkCostRate\":35,\"dessertCostRate\":20}").andExpect(status().isOk());
        user(get(base + "/improve-candidates"))
                .andExpect(jsonPath("$.candidates[*].name").value(contains("쿠키", "카페라떼", "아메리카노")))
                .andExpect(jsonPath("$.candidates[0].costGroup").value("DESSERT"))
                .andExpect(jsonPath("$.candidates[0].targetCostRate").value(20.0))
                .andExpect(jsonPath("$.candidates[0].targetCostRateDefault").value(false))
                .andExpect(jsonPath("$.candidates[0].profitChangeRate").value(0.0))
                .andExpect(jsonPath("$.candidates[1].targetCostRate").value(35.0))
                .andExpect(jsonPath("$.candidates[1].reasons").value(contains("PROFIT_DROPPED")));
    }

    @Test
    void 후보가_아니거나_판매하지_않는_메뉴는_추천을_시작할_수_없다() throws Exception {
        user(post(base + "/" + espressoId + "/improve-suggestions")).andExpect(status().isBadRequest());   // 목표 안
        user(post(base + "/" + newMenuId + "/improve-suggestions")).andExpect(status().isBadRequest());    // 원가 계산 불가
        user(post(base + "/" + strawberryId + "/improve-suggestions")).andExpect(status().isBadRequest()); // 판매 중지
        user(post(base + "/999999/improve-suggestions")).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_job WHERE store_id = ?", Long.class, storeId)).isZero();
    }

    // ---- 내부 API ----

    @Test
    void 맥락에는_대상_메뉴의_지금과_비교_시점_원가와_재료별_단가_변화가_들어간다() throws Exception {
        Long jobId = job(AgentJobType.MENU_IMPROVE_SUGGEST, latteId);
        internal(get(url(jobId, "/menu-improve-context")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.target.menuId").value(latteId))
                .andExpect(jsonPath("$.target.reasons").value(contains("COST_RATE_OVER_TARGET", "PROFIT_DROPPED")))
                .andExpect(jsonPath("$.lines", hasSize(3)))
                .andExpect(jsonPath("$.lines[1].itemName").value("우유"))
                .andExpect(jsonPath("$.lines[1].unitCost").value(4.0))
                .andExpect(jsonPath("$.lines[1].previousUnitCost").value(2.5))
                .andExpect(jsonPath("$.menuNames").value(hasItem("딸기라떼")));                     // 판매 중지 메뉴 이름도 (겹치지 않게)

        Long newMenuJob = agentJobRepository.save(AgentJob.create(storeId, memberId, AgentJobType.NEW_MENU_SUGGEST, "new-menu:store:" + storeId,
                Map.of(), Instant.now().plus(Duration.ofMinutes(5)))).getId();
        internal(get(url(newMenuJob, "/menu-improve-context"))).andExpect(status().isConflict());    // 개선 추천 작업만
        Long noRecipe = job(AgentJobType.MENU_IMPROVE_SUGGEST, newMenuId);
        internal(get(url(noRecipe, "/menu-improve-context"))).andExpect(status().isConflict());      // 원가를 계산할 수 없음
    }

    @Test
    void 맥락의_비교_시점_단가는_그_뒤에_추가한_재료도_준다() throws Exception {
        // 10일 전 아메리카노에 시럽을 추가했다 (28일 전 레시피에는 없지만 시럽 단가는 90일 전부터 있다, #188 리뷰 3)
        Long syrup = item("시럽", "ML", "시럽 · 소스", "5", "5");
        jdbc.update("INSERT INTO recipe_item (store_id, menu_id, item_id, quantity, applies_to, source, valid_from) VALUES (?, ?, ?, 10, 'ALL', 'OWNER', ?)",
                storeId, americanoId, syrup, Timestamp.from(Instant.now().minus(Duration.ofDays(10))));
        Long jobId = job(AgentJobType.MENU_IMPROVE_SUGGEST, americanoId);
        internal(get(url(jobId, "/menu-improve-context")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines", hasSize(3)))
                .andExpect(jsonPath("$.lines[2].itemName").value("시럽"))
                .andExpect(jsonPath("$.lines[2].previousUnitCost").value(5.0));
    }

    @Test
    void 제안_저장_전에_메뉴_개선_방향_새_이름을_다시_확인한다() throws Exception {
        saveSuggestion(latteId, americanoId, "\"우유 단가가 올랐어요\"", null).andExpect(status().isBadRequest());           // 작업과 다른 메뉴
        saveSuggestion(latteId, latteId, "\"  \"", null).andExpect(status().isBadRequest());                               // 개선 방향 없음
        saveSuggestion(latteId, latteId, "\"" + "가".repeat(1001) + "\"", null).andExpect(status().isBadRequest());
        saveSuggestion(latteId, latteId, "\"  " + "가".repeat(999) + "\"", null).andExpect(status().isBadRequest());           // 공백 포함 원래 길이 1001자 (#188 리뷰 4)
        saveSuggestion(latteId, latteId, "\"방향\"", "\" " + "가".repeat(100) + "\"").andExpect(status().isBadRequest());     // 새 이름 원래 길이 101자
        saveSuggestion(latteId, latteId, "\"방향\"", "\"아메 리카노\"").andExpect(status().isBadRequest());                 // 다른 메뉴 이름
        saveSuggestion(latteId, latteId, "\"방향\"", "\"딸기라떼\"").andExpect(status().isBadRequest());                   // 판매 중지 메뉴 이름
        saveSuggestion(latteId, latteId, "\"방향\"", "\"카페 라떼\"").andExpect(status().isBadRequest());                  // 지금 이름
        saveSuggestion(latteId, latteId, "\"방향\"", "\" \"").andExpect(status().isBadRequest());
        saveSuggestion(latteId, latteId, "\"우유 단가가 올랐어요\"", "\"고소한 우유 라떼\"").andExpect(status().isOk());
        saveSuggestion(cookieId, cookieId, "\"반죽 사용량을 확인해 보세요\"", null).andExpect(status().isOk());           // 이름은 바꾸지 않아도 된다
    }

    // ---- 화면 API ----

    @Test
    void 상세는_지금_단가와_그룹_목표_원가율로_참고_판매가를_다시_계산한다() throws Exception {
        long id = savedSuggestion(latteId, "\"우유 단가가 1ml당 2.5원에서 4원으로 올랐어요\"", "\"고소한 우유 라떼\"");
        user(put(base + "/settings/group-cost-rates"), "{\"milkDrinkCostRate\":32}").andExpect(status().isOk());

        // 참고 판매가 = 1,370 ÷ 32% = 4,281.25 → 4,300 (원가율 31.9%, 이익 2,930)
        user(get(base + "/" + latteId + "/improve-suggestions/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.menuName").value("카페라떼"))
                .andExpect(jsonPath("$.menuDeleted").value(false))
                .andExpect(jsonPath("$.direction").value("우유 단가가 1ml당 2.5원에서 4원으로 올랐어요"))
                .andExpect(jsonPath("$.suggestedName").value("고소한 우유 라떼"))
                .andExpect(jsonPath("$.current.targetCostRate").value(32.0))
                .andExpect(jsonPath("$.current.reasons").value(contains("COST_RATE_OVER_TARGET", "PROFIT_DROPPED")))
                .andExpect(jsonPath("$.excludedReason").value(nullValue()))
                .andExpect(jsonPath("$.referencePrice").value(4300))
                .andExpect(jsonPath("$.referenceCostRate").value(31.9))
                .andExpect(jsonPath("$.referenceGrossProfit").value(2930.0))
                .andExpect(jsonPath("$.evidence.baseDate").value("2026-12-01"));

        user(get(base + "/" + latteId + "/improve-suggestions"))
                .andExpect(jsonPath("$[0].suggestionId").value(id))
                .andExpect(jsonPath("$[0].suggestedName").value("고소한 우유 라떼"));
        user(get(base + "/" + cookieId + "/improve-suggestions/" + id)).andExpect(status().isNotFound());   // 다른 메뉴의 추천 번호

        // 추천을 확인해도 메뉴 · 판매가 · 레시피는 바뀌지 않는다
        assertThat(jdbc.queryForObject("SELECT name FROM menu WHERE menu_id = ?", String.class, latteId)).isEqualTo("카페라떼");
        assertThat(jdbc.queryForObject("SELECT price FROM menu WHERE menu_id = ?", BigDecimal.class, latteId)).isEqualByComparingTo("4000");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM recipe_item WHERE menu_id = ? AND valid_to IS NULL", Long.class, latteId)).isEqualTo(3L);
    }

    @Test
    void 레시피를_지워_원가를_계산할_수_없게_되면_상세는_참고_판매가_없이_이유를_준다() throws Exception {
        long id = savedSuggestion(latteId, "\"방향\"", null);
        jdbc.update("UPDATE recipe_item SET valid_to = now() WHERE menu_id = ? AND valid_to IS NULL", latteId);
        user(get(base + "/" + latteId + "/improve-suggestions/" + id))
                .andExpect(jsonPath("$.current").value(nullValue()))
                .andExpect(jsonPath("$.excludedReason").value("NO_RECIPE"))
                .andExpect(jsonPath("$.referencePrice").value(nullValue()))
                .andExpect(jsonPath("$.evidence.target.cost").value(1370.0));                     // 추천 당시 근거는 그대로
    }

    @Test
    void 남의_매장이면_403() throws Exception {
        long id = savedSuggestion(latteId, "\"방향\"", null);
        Long intruder = newMember();
        as(intruder, get(base + "/improve-candidates"), null).andExpect(status().isForbidden());
        as(intruder, post(base + "/" + latteId + "/improve-suggestions"), null).andExpect(status().isForbidden());
        as(intruder, get(base + "/" + latteId + "/improve-suggestions"), null).andExpect(status().isForbidden());
        as(intruder, get(base + "/" + latteId + "/improve-suggestions/" + id), null).andExpect(status().isForbidden());
        as(intruder, put(base + "/settings/group-cost-rates"), "{\"dessertCostRate\":20}").andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM menu_setting WHERE store_id = ?", Long.class, storeId)).isZero();
    }

    // ---- 도우미 ----

    /** Python 처럼 작업을 만들고 제안을 저장한 뒤 작업을 끝낸다 (메뉴마다 진행 중 개선 작업은 하나) */
    private long savedSuggestion(Long menuId, String direction, String suggestedName) throws Exception {
        String saved = saveSuggestion(menuId, menuId, direction, suggestedName).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(saved).get("suggestionId").asLong();
    }

    private ResultActions saveSuggestion(Long jobMenuId, Long payloadMenuId, String direction, String suggestedName) throws Exception {
        Long jobId = job(AgentJobType.MENU_IMPROVE_SUGGEST, jobMenuId);
        String body = """
                {"workflowKey":"menu-improve:menu:%d","suggestionType":"MENU","title":"메뉴 개선 추천","summary":null,
                 "payload":{"menuId":%d,"direction":%s,"suggestedName":%s},
                 "evidence":{"baseDate":"2026-12-01","comparedDate":"2026-11-03","target":{"cost":1370.00},"lines":[]}}
                """.formatted(jobMenuId, payloadMenuId, direction, suggestedName);
        ResultActions result = internal(post(url(jobId, "/suggestions")).contentType(MediaType.APPLICATION_JSON).content(body));
        // 작업을 끝낸다. JPA 캐시의 작업(진행 중)이 나중에 다시 써져 다음 작업과 겹치지 않게 먼저 내보내고 비운다
        entityManager.flush();
        jdbc.update("UPDATE ai_job SET status = 'SUCCEEDED', finished_at = now() WHERE ai_job_id = ?", jobId);
        entityManager.clear();
        return result;
    }

    private Long job(AgentJobType type, Long menuId) {
        return agentJobRepository.save(AgentJob.create(storeId, memberId, type, "menu-improve:menu:" + menuId, Map.of("menuId", menuId),
                Instant.now().plus(Duration.ofMinutes(5)))).getId();
    }

    /** 품목과 단가 두 줄: 90일 전부터 oldCost, 1일 전부터 newCost (같으면 한 줄) */
    private Long item(String name, String unit, String category, String oldCost, String newCost) {
        Long id = jdbc.queryForObject("INSERT INTO item (store_id, name, item_type, category, unit) VALUES (?, ?, 'INGREDIENT', ?, ?) RETURNING item_id",
                Long.class, storeId, name, category, unit);
        cost(id, oldCost, 90);
        if (new BigDecimal(oldCost).compareTo(new BigDecimal(newCost)) != 0) {
            cost(id, newCost, 1);
        }
        return id;
    }

    private void cost(Long itemId, String unitCost, int daysAgo) {
        jdbc.update("INSERT INTO item_cost (store_id, item_id, unit_cost, effective_from, source, created_at) VALUES (?, ?, ?, ?, 'MANUAL', now())",
                storeId, itemId, new BigDecimal(unitCost), Timestamp.from(Instant.now().minus(Duration.ofDays(daysAgo))));
    }

    private Long menu(String name, String category, String price) {
        return menuRepository.save(Menu.create(storeId, name, category, new BigDecimal(price), MenuSource.MANUAL)).getId();
    }

    private void recipe(Long menuId, Long itemId, String quantity) {
        jdbc.update("INSERT INTO recipe_item (store_id, menu_id, item_id, quantity, applies_to, source, valid_from) VALUES (?, ?, ?, ?, 'ALL', 'OWNER', ?)",
                storeId, menuId, itemId, new BigDecimal(quantity), Timestamp.from(Instant.now().minus(Duration.ofDays(90))));
    }

    private String url(Long jobId, String path) {
        return "/internal/ai-jobs/" + jobId + path;
    }

    private ResultActions internal(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Internal-Token", TOKEN));
    }

    private ResultActions user(MockHttpServletRequestBuilder request) throws Exception {
        return as(memberId, request, null);
    }

    private ResultActions user(MockHttpServletRequestBuilder request, String body) throws Exception {
        return as(memberId, request, body);
    }

    private ResultActions as(Long member, MockHttpServletRequestBuilder request, String body) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(member)))));
    }

    private Long newMember() {
        return memberRepository.save(Member.create("i" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }
}
