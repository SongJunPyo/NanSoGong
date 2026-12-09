package com.nansogong;

import com.nansogong.dto.InventoryStockCountRequest;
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
import com.nansogong.service.InventoryStockService;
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
import java.time.OffsetDateTime;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.everyItem;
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
 * AI 신메뉴 추천 (#133) 흐름: 내부 API(맥락 · 트렌드 · 제안 저장 확인) → 화면 API(목록 · 상세 원가 · 설정 · 메뉴 추가하기).
 * AI 는 부르지 않는다. Python 이 할 일(맥락 조회 · 제안 저장)을 내부 API 로 직접 보낸다.
 *
 * 매장 품목: 원두 G 25원 · 우유 ML 2.5원 · 컵 EA 100원. 기본 메뉴: 카페라떼(커피 4,500 · 판매 중) · 딸기라떼(음료 6,000 · 판매 중지)
 */
@SpringBootTest(properties = "app.internal.token=" + NewMenuSuggestFlowTest.TOKEN)
@Import(TestcontainersConfig.class)
@Transactional
class NewMenuSuggestFlowTest {

    static final String TOKEN = "test-internal-token";

    @Autowired WebApplicationContext context;
    @Autowired InventoryStockService inventoryStockService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired AgentJobRepository agentJobRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper jsonMapper;
    @Autowired EntityManager entityManager;

    MockMvc mvc;
    Long memberId, storeId, beanId, milkId, cupId;
    String base;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = storeRepository.save(Store.create(memberId, "%09d3".formatted(memberId), "추천카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        base = "/api/stores/" + storeId + "/menus";
        beanId = item("원두", "G", "25");
        milkId = item("우유", "ML", "2.5");
        cupId = item("컵", "EA", "100");
        menuRepository.save(Menu.create(storeId, "카페라떼", "커피", new BigDecimal("4500"), MenuSource.MANUAL));
        menuRepository.save(Menu.create(storeId, "딸기라떼", "음료", new BigDecimal("6000"), MenuSource.MANUAL)).changeSaleStatus(MenuSaleStatus.INACTIVE);
        menuRepository.flush();
    }

    // ---- 내부 API ----

    @Test
    void 맥락에는_판매_중지_메뉴와_재고_수량과_부족한_자료_코드가_들어간다() throws Exception {
        inventoryStockService.setInitialStock(memberId, storeId, beanId,
                new InventoryStockCountRequest(new BigDecimal("1200.5"), OffsetDateTime.now().minusHours(1), null));
        jdbc.update("INSERT INTO menu_category (store_id, name, menu_group) VALUES (?, '커피', 'DRINK'), (?, '디저트', 'FOOD')", storeId, storeId);
        Long jobId = job(AgentJobType.NEW_MENU_SUGGEST);
        internal(get(url(jobId, "/menu-suggest-context")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categories[*].name").value(contains("커피", "디저트")))     // 메뉴가 없는 분류도 준다
                .andExpect(jsonPath("$.categories[*].group").value(contains("DRINK", "FOOD")))
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[?(@.itemId == %d)].stock".formatted(beanId)).value(contains(1200.5)))   // 지금 추정 재고 (관리 단위)
                .andExpect(jsonPath("$.items[?(@.itemId == %d)].stock".formatted(milkId)).value(contains(nullValue())))  // 기준점 없음 → null (0 아님)
                .andExpect(jsonPath("$.menus[*].name").value(contains("카페라떼", "딸기라떼")))
                .andExpect(jsonPath("$.menus[1].saleStatus").value("INACTIVE"))
                .andExpect(jsonPath("$.menus[1].deleted").value(false))
                .andExpect(jsonPath("$.sales").value(nullValue()))                       // 판매를 받은 날이 없다 (0 이 아님)
                .andExpect(jsonPath("$.dataGaps").value(contains("SALES_NOT_RECEIVED")));   // 원두 재고를 아니 STOCK_NOT_PROVIDED 는 오지 않는다 (#234)

        Long recipeJob = job(AgentJobType.RECIPE_DRAFT, "recipe-draft:menu:1");
        internal(get(url(recipeJob, "/menu-suggest-context"))).andExpect(status().isConflict());   // 신메뉴 추천 작업만
    }

    @Test
    void 맥락은_재고를_아는_품목이_하나도_없으면_STOCK_NOT_PROVIDED_를_보낸다() throws Exception {
        Long jobId = job(AgentJobType.NEW_MENU_SUGGEST);   // 기준점을 넣지 않는다 → 품목 3개 모두 stock = null
        internal(get(url(jobId, "/menu-suggest-context")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].stock").value(everyItem(nullValue())))
                .andExpect(jsonPath("$.dataGaps").value(contains("SALES_NOT_RECEIVED", "STOCK_NOT_PROVIDED")));
    }

    @Test
    void 트렌드는_키워드를_검사하고_조회하지_못해도_200이다() throws Exception {
        Long jobId = job(AgentJobType.NEW_MENU_SUGGEST);
        internal(post(url(jobId, "/trends")).contentType(MediaType.APPLICATION_JSON).content("{\"keywords\":[\"뱅쇼\",\" 뱅쇼 \"]}"))
                .andExpect(status().isBadRequest());                                       // 같은 키워드
        internal(post(url(jobId, "/trends")).contentType(MediaType.APPLICATION_JSON).content("{\"keywords\":[]}"))
                .andExpect(status().isBadRequest());
        internal(post(url(jobId, "/trends")).contentType(MediaType.APPLICATION_JSON).content("{\"keywords\":[\"a\",\"b\",\"c\",\"d\",\"e\",\"f\"]}"))
                .andExpect(status().isBadRequest());
        // 목업 서버가 켜져 있으면 조회되고(mock), 없으면 available = false. 어느 쪽이든 추천을 막지 않는다
        internal(post(url(jobId, "/trends")).contentType(MediaType.APPLICATION_JSON).content("{\"keywords\":[\"뱅쇼\",\"유자차\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("NAVER_DATALAB"))
                .andExpect(jsonPath("$.results").isArray());
    }

    @Test
    void 제안_저장_전에_새_재료_개수_매장_재료_사용_이름_중복을_다시_확인한다() throws Exception {
        saveSuggestion("카페 라떼", "커피", line(beanId, "원두", "18", "G")).andExpect(status().isBadRequest());      // 띄어쓰기만 다른 같은 이름
        saveSuggestion("딸기 라떼", "음료", line(milkId, "우유", "200", "ML")).andExpect(status().isBadRequest());     // 판매 중지 메뉴와 같은 이름
        saveSuggestion("과일 펀치", "음료", line(null, "사과", "1", "EA"), line(null, "배", "1", "EA"), line(null, "귤", "1", "EA"),
                line(milkId, "우유", "100", "ML")).andExpect(status().isBadRequest());                                    // 새 재료 3개
        saveSuggestion("생강차", "음료", line(null, "생강", "20", "G")).andExpect(status().isBadRequest());               // 매장 재료 없음
        saveSuggestion("빈칸 라떼", "커피", line(beanId, "원두", "18", "G"), "{\"itemId\":null,\"itemName\":\"우유\",\"quantity\":\"200\"}")
                .andExpect(status().isBadRequest());                                                                    // 단위 없음 → 500 이 아니라 400
        saveSuggestion("바닐라 라떼", "커피", line(beanId, "원두", "18", "G"), line(null, "바닐라 시럽", "15", "ML"))
                .andExpect(status().isOk());
    }

    @Test
    void 제안_저장_전에_사장님이_고른_재료를_모두_썼는지_작업_입력으로_확인한다() throws Exception {
        Map<String, Object> input = Map.of("direction", "STOCK", "menuGroup", "DRINK", "itemIds", List.of(beanId, milkId));
        saveSuggestion(input, "", "콜드브루", "커피", line(beanId, "원두", "20", "G"))
                .andExpect(status().isBadRequest())
                .andExpect(status().reason("고른 재료가 레시피에 없어요: 우유"));
        saveSuggestion(input, "", "콜드브루 라떼", "커피", line(beanId, "원두", "20", "G"), line(null, "우유", "150", "ML"))
                .andExpect(status().isOk());                                                    // 이름만 적어도 매장 품목으로 찾으면 쓴 것이다
        saveSuggestion(Map.of("direction", "TREND", "menuGroup", "DRINK"), "", "카페 모카", "커피", line(beanId, "원두", "20", "G"))
                .andExpect(status().isOk());                                                    // 고른 재료가 없으면 확인하지 않는다
    }

    // ---- 화면 API ----

    @Test
    void 상세와_목록은_추천을_시작할_때_고른_방향_종류_재료_키워드를_준다() throws Exception {
        long stock = savedSuggestion(Map.of("direction", "STOCK", "menuGroup", "DRINK", "itemIds", List.of(beanId)),
                ",\"direction\":\"STOCK\",\"menuGroup\":\"DRINK\",\"selectedItems\":[{\"itemId\":%d,\"itemName\":\"원두\"}],\"keyword\":null".formatted(beanId),
                "아인슈페너", "커피", line(beanId, "원두", "18", "G"));
        user(get(base + "/new-menu-suggestions/" + stock))
                .andExpect(jsonPath("$.direction").value("STOCK"))
                .andExpect(jsonPath("$.menuGroup").value("DRINK"))
                .andExpect(jsonPath("$.selectedItems[0].itemId").value(beanId))
                .andExpect(jsonPath("$.selectedItems[0].itemName").value("원두"))
                .andExpect(jsonPath("$.keyword").value(nullValue()));

        long trend = savedSuggestion(Map.of("direction", "TREND", "menuGroup", "FOOD", "keyword", "두바이 쫀득쿠키"),
                ",\"direction\":\"TREND\",\"menuGroup\":\"FOOD\",\"selectedItems\":[],\"keyword\":\"두바이 쫀득쿠키\"",
                "피스타치오 쿠키", "디저트", line(beanId, "원두", "2", "G"));
        user(get(base + "/new-menu-suggestions/" + trend))
                .andExpect(jsonPath("$.direction").value("TREND"))
                .andExpect(jsonPath("$.menuGroup").value("FOOD"))
                .andExpect(jsonPath("$.selectedItems", hasSize(0)))
                .andExpect(jsonPath("$.keyword").value("두바이 쫀득쿠키"));

        long old = savedSuggestion("바닐라 라떼", "커피", line(beanId, "원두", "18", "G"));        // 칸이 없는 이전 추천
        user(get(base + "/new-menu-suggestions/" + old))
                .andExpect(jsonPath("$.direction").value(nullValue()))
                .andExpect(jsonPath("$.menuGroup").value(nullValue()))
                .andExpect(jsonPath("$.selectedItems", hasSize(0)));

        user(get(base + "/new-menu-suggestions"))                                                // 최근 것부터
                .andExpect(jsonPath("$[0].direction").value(nullValue()))
                .andExpect(jsonPath("$[0].menuGroup").value(nullValue()))
                .andExpect(jsonPath("$[1].direction").value("TREND"))
                .andExpect(jsonPath("$[1].menuGroup").value("FOOD"))
                .andExpect(jsonPath("$[2].direction").value("STOCK"))
                .andExpect(jsonPath("$[2].menuGroup").value("DRINK"));
    }

    @Test
    void 상세는_지금_단가로_원가와_추천_판매가를_계산하고_목표_원가율을_바꾸면_다시_계산한다() throws Exception {
        long id = savedSuggestion("아인슈페너", "커피", line(beanId, "원두", "18", "G"), line(milkId, "우유", "0.2", "L"), line(cupId, "컵", "1", "EA"));
        // 원가 = 18 × 25 + 200 × 2.5 + 1 × 100 = 1,050 → ÷ 30% = 3,500
        user(get(base + "/new-menu-suggestions/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.menuName").value("아인슈페너"))
                .andExpect(jsonPath("$.lines[1].itemId").value(milkId))
                .andExpect(jsonPath("$.lines[1].quantity").value(200.0))                    // L → ML 환산
                .andExpect(jsonPath("$.costStatus").value("COMPLETE"))
                .andExpect(jsonPath("$.cost").value(1050.0))
                .andExpect(jsonPath("$.targetCostRate").value(30.0))
                .andExpect(jsonPath("$.targetCostRateDefault").value(true))
                .andExpect(jsonPath("$.suggestedPrice").value(3500))
                .andExpect(jsonPath("$.suggestedCostRate").value(30.0))
                .andExpect(jsonPath("$.suggestedGrossProfit").value(2450.0))
                .andExpect(jsonPath("$.categoryPrice.min").value(4500.0))                  // 같은 카테고리 기존 메뉴
                .andExpect(jsonPath("$.dataGaps").value(contains("STOCK_NOT_PROVIDED")))
                .andExpect(jsonPath("$.addedMenuId").value(nullValue()));

        user(get(base + "/settings")).andExpect(jsonPath("$.targetCostRate").value(30.0)).andExpect(jsonPath("$.isDefault").value(true));
        user(put(base + "/settings"), "{\"targetCostRate\":35}").andExpect(status().isOk()).andExpect(jsonPath("$.isDefault").value(false));
        user(put(base + "/settings"), "{\"targetCostRate\":0}").andExpect(status().isBadRequest());
        user(put(base + "/settings"), "{\"targetCostRate\":100.001}").andExpect(status().isBadRequest());
        user(get(base + "/new-menu-suggestions/" + id))
                .andExpect(jsonPath("$.targetCostRateDefault").value(false))
                .andExpect(jsonPath("$.suggestedPrice").value(3000));                       // 1,050 ÷ 35% = 3,000

        user(get(base + "/new-menu-suggestions"))
                .andExpect(jsonPath("$[0].suggestionId").value(id))
                .andExpect(jsonPath("$[0].menuName").value("아인슈페너"));
    }

    @Test
    void 추천_뒤에_품목_단위가_바뀌어_환산하지_못하면_초안의_수량과_단위를_그대로_보여_준다() throws Exception {
        long id = savedSuggestion("밀크티", "음료", line(beanId, "원두", "5", "G"), line(milkId, "우유", "0.2", "L"));
        jdbc.update("UPDATE item SET unit = 'G' WHERE item_id = ?", milkId);                 // 우유를 G 로 관리하게 바뀜
        entityManager.clear();                                                                // 같은 트랜잭션의 JPA 캐시에 남은 옛 품목을 버린다
        user(get(base + "/new-menu-suggestions/" + id))
                .andExpect(jsonPath("$.costStatus").value("INVALID"))
                .andExpect(jsonPath("$.lines[1].reason").value("UNIT_MISMATCH"))
                .andExpect(jsonPath("$.lines[1].quantity").value(0.2))
                .andExpect(jsonPath("$.lines[1].unit").value("L"))                           // '0.2 G' 로 보이지 않는다
                .andExpect(jsonPath("$.baseDate").value("2026-11-30"))
                .andExpect(jsonPath("$.focus").value(nullValue()));
    }

    @Test
    void 새_재료가_있으면_원가와_추천_판매가를_만들지_않는다() throws Exception {
        long id = savedSuggestion("바닐라 라떼", "커피", line(beanId, "원두", "18", "G"), line(null, "바닐라 시럽", "15", "ML"));
        user(get(base + "/new-menu-suggestions/" + id))
                .andExpect(jsonPath("$.costStatus").value("NEW_ITEMS"))
                .andExpect(jsonPath("$.cost").value(nullValue()))
                .andExpect(jsonPath("$.suggestedPrice").value(nullValue()))
                .andExpect(jsonPath("$.lines[1].reason").value("NEW_ITEM"));
    }

    @Test
    void 메뉴_추가하기는_메뉴와_레시피를_저장하고_같은_추천으로_다시_누르면_처음_메뉴를_준다() throws Exception {
        long id = savedSuggestion("아인슈페너", "커피", line(beanId, "원두", "18", "G"), line(milkId, "우유", "200", "ML"));
        String body = """
                {"menu":{"name":"아인슈페너","category":"커피","price":5500},
                 "items":[{"itemId":%d,"quantity":18},{"itemId":%d,"quantity":180}]}""".formatted(beanId, milkId);

        String created = user(post(base + "/new-menu-suggestions/" + id + "/menus"), body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("아인슈페너"))
                .andExpect(jsonPath("$.source").value("AI_SUGGESTED"))
                .andReturn().getResponse().getContentAsString();
        long menuId = jsonMapper.readTree(created).get("id").asLong();

        user(post(base + "/new-menu-suggestions/" + id + "/menus"), body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(menuId));                                  // 두 번 눌러도 메뉴는 하나
        assertThat(jdbc.queryForObject("SELECT count(*) FROM menu WHERE store_id = ? AND name = '아인슈페너'", Long.class, storeId)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT added_menu_id FROM suggestion WHERE suggestion_id = ?", Long.class, id)).isEqualTo(menuId);
        assertThat(jdbc.queryForObject("SELECT status FROM suggestion WHERE suggestion_id = ?", String.class, id))
                .isEqualTo("ACKNOWLEDGED");                                                  // 추가한 추천은 검토 대기에서 빠진다
        assertThat(jdbc.queryForList("SELECT suggestion_id FROM recipe_item WHERE menu_id = ? AND valid_to IS NULL", Long.class, menuId))
                .containsOnly(id);                                                           // 레시피 행에 추천 제안이 연결된다 (#78)
        user(get(base + "/" + menuId + "/recipe")).andExpect(jsonPath("$.items", hasSize(2)));
        user(get(base + "/new-menu-suggestions")).andExpect(jsonPath("$[0].addedMenuId").value(menuId));
    }

    @Test
    void 메뉴_추가하기_요청_검증() throws Exception {
        long id = savedSuggestion("아인슈페너", "커피", line(beanId, "원두", "18", "G"));
        user(post(base + "/new-menu-suggestions/" + id + "/menus"), "{\"menu\":{\"name\":\"아인슈페너\",\"price\":5500},\"items\":[]}")
                .andExpect(status().isBadRequest());                                         // 레시피 없음
        user(post(base + "/new-menu-suggestions/" + id + "/menus"), "{\"menu\":{\"name\":\" \",\"price\":5500},\"items\":[{\"itemId\":%d,\"quantity\":18}]}".formatted(beanId))
                .andExpect(status().isBadRequest());                                         // 이름 없음
        user(post(base + "/new-menu-suggestions/999999/menus"), "{\"menu\":{\"name\":\"아인슈페너\",\"price\":5500},\"items\":[{\"itemId\":%d,\"quantity\":18}]}".formatted(beanId))
                .andExpect(status().isNotFound());                                           // 없는 추천
    }

    @Test
    void 남의_매장이면_403() throws Exception {
        long id = savedSuggestion("아인슈페너", "커피", line(beanId, "원두", "18", "G"));
        Long intruder = newMember();
        as(intruder, get(base + "/new-menu-suggestions"), null).andExpect(status().isForbidden());
        as(intruder, get(base + "/new-menu-suggestions/" + id), null).andExpect(status().isForbidden());
        as(intruder, post(base + "/new-menu-suggestions/" + id + "/menus"),
                "{\"menu\":{\"name\":\"몰래\",\"price\":5500},\"items\":[{\"itemId\":%d,\"quantity\":18}]}".formatted(beanId))
                .andExpect(status().isForbidden());
        as(intruder, put(base + "/settings"), "{\"targetCostRate\":40}").andExpect(status().isForbidden());
        as(intruder, post(base + "/new-menu-suggestions"), "{}").andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT added_menu_id FROM suggestion WHERE suggestion_id = ?", Long.class, id)).isNull();
    }

    // ---- 도우미 ----

    /** Python 처럼 작업을 만들고 제안을 저장한 뒤 작업을 끝낸다 (매장당 진행 중 신메뉴 작업은 하나) */
    private long savedSuggestion(String name, String category, String... lines) throws Exception {
        return savedSuggestion(Map.of(), "", name, category, lines);
    }

    private long savedSuggestion(Map<String, Object> jobInput, String moreEvidence, String name, String category, String... lines) throws Exception {
        String saved = saveSuggestion(jobInput, moreEvidence, name, category, lines).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(saved).get("suggestionId").asLong();
    }

    private ResultActions saveSuggestion(String name, String category, String... lines) throws Exception {
        return saveSuggestion(Map.of(), "", name, category, lines);
    }

    /** jobInput: 작업 입력 (ai_job.request_params) · moreEvidence: 근거에 더할 칸 (",\"direction\":\"STOCK\"" 처럼 쉼표부터) */
    private ResultActions saveSuggestion(Map<String, Object> jobInput, String moreEvidence, String name, String category, String... lines) throws Exception {
        Long jobId = agentJobRepository.save(AgentJob.create(storeId, memberId, AgentJobType.NEW_MENU_SUGGEST, "new-menu:store:" + storeId, jobInput,
                Instant.now().plus(Duration.ofMinutes(5)))).getId();
        String body = """
                {"workflowKey":"new-menu:store:%d","suggestionType":"MENU","title":"신메뉴 추천: %s","summary":null,
                 "payload":{"menuName":"%s","category":"%s","lines":[%s],"description":"설명","reason":"이유","keywords":[]},
                 "evidence":{"valid":true,"lines":[],"reasons":[],"totalCost":null,"missingCosts":[],"usedItems":[],"newItems":[],
                             "sales":null,"stock":null,"trends":null,"dataGaps":["STOCK_NOT_PROVIDED"],"baseDate":"2026-11-30","focus":null%s}}
                """.formatted(storeId, name, name, category, String.join(",", lines), moreEvidence);
        ResultActions result = internal(post(url(jobId, "/suggestions")).contentType(MediaType.APPLICATION_JSON).content(body));
        // 저장이 바꾼 작업 엔티티를 먼저 DB 에 쓰고 캐시를 버린다. 아니면 나중에 JPA 가 진행 중 상태로 다시 덮어써
        // 한 테스트에서 두 번째 작업을 만들 때 "진행 중 작업은 하나" 제약에 걸린다
        entityManager.flush();
        jdbc.update("UPDATE ai_job SET status = 'SUCCEEDED', finished_at = now() WHERE ai_job_id = ?", jobId);
        entityManager.clear();
        return result;
    }

    private static String line(Long itemId, String name, String quantity, String unit) {
        return "{\"itemId\":%s,\"itemName\":\"%s\",\"quantity\":\"%s\",\"unit\":\"%s\"}".formatted(itemId, name, quantity, unit);
    }

    private Long job(AgentJobType type) {
        return job(type, "new-menu:store:" + storeId);
    }

    private Long job(AgentJobType type, String workflowKey) {
        return agentJobRepository.save(AgentJob.create(storeId, memberId, type, workflowKey, Map.of(),
                Instant.now().plus(Duration.ofMinutes(5)))).getId();
    }

    private Long item(String name, String unit, String cost) {
        Long id = jdbc.queryForObject("INSERT INTO item (store_id, name, item_type, unit) VALUES (?, ?, 'INGREDIENT', ?) RETURNING item_id",
                Long.class, storeId, name, unit);
        jdbc.update("INSERT INTO item_cost (store_id, item_id, unit_cost, effective_from, source, created_at) VALUES (?, ?, ?, ?, 'MANUAL', now())",
                storeId, id, new BigDecimal(cost), Timestamp.from(Instant.now().minus(Duration.ofDays(1))));
        return id;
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
        return memberRepository.save(Member.create("n" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }
}
