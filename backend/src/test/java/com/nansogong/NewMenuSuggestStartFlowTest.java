package com.nansogong;

import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 신메뉴 추천 (#133) 중 실제 커밋이 필요한 흐름: 작업 시작(작업 행을 따로 커밋 → 가짜 Python POST /jobs) · 메뉴 추가하기 동시 요청 · 실패 시 되돌리기.
 * @Transactional 없이 실제로 커밋한다. 회원 · 매장은 테스트마다 새로 만든다.
 */
@SpringBootTest(properties = "app.internal.token=" + NewMenuSuggestStartFlowTest.INTERNAL)
@Import(TestcontainersConfig.class)
class NewMenuSuggestStartFlowTest {

    static final String TOKEN = "test-ai-service-token";
    static final String INTERNAL = "test-internal-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FakeAiService AI = new FakeAiService();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.ai-service.base-url", AI::baseUrl);
        registry.add("app.ai-service.token", () -> TOKEN);
    }

    @AfterAll
    static void stop() {
        AI.stop();
    }

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired AgentJobRepository agentJobRepository;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId;
    String base;

    @BeforeEach
    void setUp() {
        AI.reset();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("s" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d4".formatted(memberId), "시작카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        base = "/api/stores/" + storeId + "/menus";
    }

    @Test
    void 시작하면_202_Python에_업무_키와_focus를_넘기고_진행_중이면_그_작업을_200으로() throws Exception {
        long jobId = jobId(user(post(base + "/new-menu-suggestions"), "{\"focus\":\"  겨울 따뜻한 음료 \"}")
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobType").value("NEW_MENU_SUGGEST")));
        assertThat(AI.calls.get()).isEqualTo(1);
        JsonNode sent = JSON.readTree(AI.bodies.get(0));
        assertThat(sent.get("jobType").asString()).isEqualTo("NEW_MENU_SUGGEST");
        assertThat(sent.get("workflowKey").asString()).isEqualTo("new-menu:store:" + storeId);
        assertThat(sent.at("/input/focus").asString()).isEqualTo("겨울 따뜻한 음료");      // 앞뒤 공백 제거

        long again = jobId(user(post(base + "/new-menu-suggestions"), "{}").andExpect(status().isOk()));
        assertThat(again).isEqualTo(jobId);
        assertThat(AI.calls.get()).isEqualTo(1);
    }

    @Test
    void 진행_중_작업_조회는_없으면_null_시작하면_그_작업() throws Exception {
        String running = base + "/new-menu-suggestions/running-job";
        user(get(running), "").andExpect(status().isOk()).andExpect(jsonPath("$.runningJob").value(nullValue()));

        long jobId = jobId(user(post(base + "/new-menu-suggestions"), "{}").andExpect(status().isAccepted()));
        user(get(running), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.runningJob.jobId").value(jobId))
                .andExpect(jsonPath("$.runningJob.jobType").value("NEW_MENU_SUGGEST"))
                .andExpect(jsonPath("$.runningJob.status").value("PENDING"));
    }

    @Test
    void 다른_매장의_진행_중_작업은_볼_수_없다() throws Exception {
        user(post(base + "/new-menu-suggestions"), "{}").andExpect(status().isAccepted());
        Long other = memberRepository.save(Member.create("o" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        mvc.perform(get(base + "/new-menu-suggestions/running-job").with(jwt().jwt(j -> j.subject(String.valueOf(other)))))
                .andExpect(status().isForbidden());
    }

    @Test
    void focus_가_없거나_비어_있으면_null_로_넘기고_100자를_넘으면_400() throws Exception {
        user(post(base + "/new-menu-suggestions"), "{\"focus\":\"" + "가".repeat(101) + "\"}").andExpect(status().isBadRequest());
        assertThat(AI.calls.get()).isZero();
        user(post(base + "/new-menu-suggestions"), "{\"focus\":\"   \"}").andExpect(status().isAccepted());
        assertThat(JSON.readTree(AI.bodies.get(0)).at("/input/focus").isNull()).isTrue();
    }

    @Test
    void 남은_재료_방향은_방향_종류_고른_재료를_따로_넘긴다() throws Exception {
        Long milk = item("우유", "ML", "3");
        Long strawberry = item("딸기", "G", "20");
        stock(milk, "1000");                                                                // 재고가 있으면 고를 수 있다 (딸기는 재고 모름)
        user(post(base + "/new-menu-suggestions"),
                "{\"direction\":\"STOCK\",\"menuGroup\":\"DRINK\",\"itemIds\":[%d,%d],\"focus\":\" 달지 않게 \"}".formatted(milk, strawberry))
                .andExpect(status().isAccepted());
        JsonNode input = JSON.readTree(AI.bodies.get(0)).get("input");
        assertThat(input.get("direction").asString()).isEqualTo("STOCK");
        assertThat(input.get("menuGroup").asString()).isEqualTo("DRINK");
        List<Long> itemIds = new ArrayList<>();
        input.get("itemIds").forEach(n -> itemIds.add(n.asLong()));
        assertThat(itemIds).containsExactly(milk, strawberry);
        assertThat(input.get("focus").asString()).isEqualTo("달지 않게");
        assertThat(input.get("keyword").isNull()).isTrue();
    }

    @Test
    void 트렌드_방향은_고른_키워드를_넘기고_재료는_넘기지_않는다() throws Exception {
        user(post(base + "/new-menu-suggestions"), "{\"direction\":\"TREND\",\"menuGroup\":\"FOOD\",\"keyword\":\" 두바이 쫀득쿠키 \"}")
                .andExpect(status().isAccepted());
        JsonNode input = JSON.readTree(AI.bodies.get(0)).get("input");
        assertThat(input.get("direction").asString()).isEqualTo("TREND");
        assertThat(input.get("menuGroup").asString()).isEqualTo("FOOD");
        assertThat(input.get("keyword").asString()).isEqualTo("두바이 쫀득쿠키");
        assertThat(input.get("itemIds").isNull()).isTrue();
        assertThat(input.get("focus").isNull()).isTrue();
    }

    @Test
    void 방향별_조건을_어기면_400_이고_작업을_시작하지_않는다() throws Exception {
        Long a = item("우유", "ML", "3"), b = item("딸기", "G", "20"), c = item("바나나", "G", "5"), d = item("말차", "G", "50");
        Long cup = jdbc.queryForObject("INSERT INTO item (store_id, name, item_type, unit) VALUES (?, '컵', 'PACKAGING', 'EA') RETURNING item_id", Long.class, storeId);
        Long otherStoreId = storeRepository.save(Store.create(memberId, "%09d5".formatted(memberId), "다른카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        Long other = jdbc.queryForObject("INSERT INTO item (store_id, name, item_type, unit) VALUES (?, '원두', 'INGREDIENT', 'G') RETURNING item_id", Long.class, otherStoreId);
        Long empty = item("초코", "G", "10");
        stock(empty, "0");

        List<String> bodies = List.of(
                "{\"direction\":\"STOCK\",\"itemIds\":[%d]}".formatted(a),                                    // 메뉴 종류 없음
                "{\"menuGroup\":\"DRINK\"}",                                                                  // 방향 없이 다른 칸
                "{\"itemIds\":[%d]}".formatted(a),
                "{\"direction\":\"STOCK\",\"menuGroup\":\"DRINK\",\"itemIds\":[]}",                         // 재료 0개
                "{\"direction\":\"STOCK\",\"menuGroup\":\"DRINK\",\"itemIds\":[%d,%d,%d,%d]}".formatted(a, b, c, d),  // 4개
                "{\"direction\":\"STOCK\",\"menuGroup\":\"DRINK\",\"itemIds\":[%d,%d]}".formatted(a, a),     // 중복
                "{\"direction\":\"STOCK\",\"menuGroup\":\"DRINK\",\"itemIds\":[%d]}".formatted(cup),         // 포장재
                "{\"direction\":\"STOCK\",\"menuGroup\":\"DRINK\",\"itemIds\":[%d]}".formatted(other),       // 다른 매장 품목
                "{\"direction\":\"STOCK\",\"menuGroup\":\"DRINK\",\"itemIds\":[%d]}".formatted(empty),       // 재고 0
                "{\"direction\":\"STOCK\",\"menuGroup\":\"DRINK\",\"itemIds\":[%d],\"keyword\":\"딸기\"}".formatted(a),
                "{\"direction\":\"TREND\",\"menuGroup\":\"DRINK\",\"itemIds\":[%d]}".formatted(a),
                "{\"direction\":\"TREND\",\"menuGroup\":\"DRINK\",\"keyword\":\"" + "가".repeat(21) + "\"}",
                "{\"direction\":\"WINTER\",\"menuGroup\":\"DRINK\"}");                                         // 모르는 방향
        for (String body : bodies) {
            user(post(base + "/new-menu-suggestions"), body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        assertThat(AI.calls.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_job WHERE store_id = ?", Long.class, storeId)).isZero();
    }

    @Test
    void 메뉴_추가하기를_동시에_눌러도_메뉴는_하나만_생긴다() throws Exception {
        Long beanId = item("원두", "G", "25");
        long suggestionId = suggestion(beanId);
        String body = "{\"menu\":{\"name\":\"아인슈페너\",\"category\":\"커피\",\"price\":5500},\"items\":[{\"itemId\":%d,\"quantity\":18}]}".formatted(beanId);

        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<MvcResult>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> {
                    go.await();
                    return user(post(base + "/new-menu-suggestions/" + suggestionId + "/menus"), body).andReturn();
                }));
            }
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<MvcResult> r : results) {
                statuses.add(r.get().getResponse().getStatus());
            }
            assertThat(statuses).containsExactlyInAnyOrder(201, 200);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM menu WHERE store_id = ? AND name = '아인슈페너'", Long.class, storeId)).isEqualTo(1L);
    }

    @Test
    void 목표_원가율_첫_저장을_동시에_해도_행은_하나고_500이_나지_않는다() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<MvcResult>> results = new ArrayList<>();
            for (String rate : List.of("35", "40")) {
                results.add(pool.submit(() -> {
                    go.await();
                    return user(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(base + "/settings"),
                            "{\"targetCostRate\":" + rate + "}").andReturn();
                }));
            }
            go.countDown();
            for (Future<MvcResult> r : results) {
                assertThat(r.get().getResponse().getStatus()).isEqualTo(200);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM menu_setting WHERE store_id = ?", Long.class, storeId)).isEqualTo(1L);
    }

    @Test
    void 레시피_저장이_실패하면_메뉴도_저장되지_않는다() throws Exception {
        Long beanId = item("원두", "G", "25");
        long suggestionId = suggestion(beanId);
        user(post(base + "/new-menu-suggestions/" + suggestionId + "/menus"),
                "{\"menu\":{\"name\":\"아인슈페너\",\"category\":\"커피\",\"price\":5500},\"items\":[{\"itemId\":%d,\"quantity\":-1}]}".formatted(beanId))
                .andExpect(status().isBadRequest());                                         // 기본 메뉴 사용량은 양수
        assertThat(jdbc.queryForObject("SELECT count(*) FROM menu WHERE store_id = ?", Long.class, storeId)).isZero();
        assertThat(jdbc.queryForObject("SELECT added_menu_id FROM suggestion WHERE suggestion_id = ?", Long.class, suggestionId)).isNull();
    }

    // ---- 도우미 ----

    /** Python 처럼 신메뉴 작업을 만들고 내부 API 로 제안을 저장한다 */
    private long suggestion(Long beanId) throws Exception {
        Long jobId = agentJobRepository.save(AgentJob.create(storeId, memberId, AgentJobType.NEW_MENU_SUGGEST, "new-menu:store:" + storeId,
                Map.of(), Instant.now().plus(Duration.ofMinutes(5)))).getId();
        String body = """
                {"workflowKey":"new-menu:store:%d","suggestionType":"MENU","title":"신메뉴 추천: 아인슈페너",
                 "payload":{"menuName":"아인슈페너","category":"커피","lines":[{"itemId":%d,"itemName":"원두","quantity":"18","unit":"G"}],
                            "description":"설명","reason":"이유","keywords":[]},
                 "evidence":{"dataGaps":[]}}
                """.formatted(storeId, beanId);
        String saved = mvc.perform(post("/internal/ai-jobs/" + jobId + "/suggestions").header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JSON.readTree(saved).get("suggestionId").asLong();
    }

    private Long item(String name, String unit, String cost) {
        Long id = jdbc.queryForObject("INSERT INTO item (store_id, name, item_type, unit) VALUES (?, ?, 'INGREDIENT', ?) RETURNING item_id",
                Long.class, storeId, name, unit);
        jdbc.update("INSERT INTO item_cost (store_id, item_id, unit_cost, effective_from, source, created_at) VALUES (?, ?, ?, ?, 'MANUAL', now())",
                storeId, id, new BigDecimal(cost), Timestamp.from(Instant.now().minus(Duration.ofDays(1))));
        return id;
    }

    /** 어제 시각의 초기 재고 기준점 (장부 변동이 없으면 그대로 지금 추정 재고) */
    private void stock(Long itemId, String qty) {
        jdbc.update("INSERT INTO stock_count (store_id, item_id, count_type, counted_qty, counted_at) VALUES (?, ?, 'INITIAL', ?, ?)",
                storeId, itemId, new BigDecimal(qty), Timestamp.from(Instant.now().minus(Duration.ofDays(1))));
    }

    private long jobId(ResultActions result) throws Exception {
        return JSON.readTree(result.andReturn().getResponse().getContentAsString()).get("jobId").asLong();
    }

    private ResultActions user(MockHttpServletRequestBuilder request, String body) throws Exception {
        return mvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(body)
                .with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }
}
