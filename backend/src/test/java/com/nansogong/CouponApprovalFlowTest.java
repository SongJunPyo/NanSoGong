package com.nansogong;

import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryStockCount;
import com.nansogong.model.ItemCost;
import com.nansogong.model.ItemCostSource;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.RecipeItem;
import com.nansogong.model.RecipeSource;
import com.nansogong.model.Store;
import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.RecipeItemRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.repository.SuggestionRepository;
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
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 쿠폰 추천안 승인 · 보류 · 반려 (#226): 승인하면 현재 조건으로 다시 검증하고 approval · coupon(PENDING) · execution(COUPON_CREATE) 을 만든다.
 * 같은 결정은 한 번만 반영, 최신 버전의 검토 대기 · 보류만 결정, POS 연동이 없으면 승인 409.
 */
@SpringBootTest(properties = "app.inventory.deduct-job-enabled=false")
@Import(TestcontainersConfig.class)
class CouponApprovalFlowTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired MenuRepository menus;
    @Autowired InventoryItemRepository items;
    @Autowired ItemCostRepository costs;
    @Autowired RecipeItemRepository recipes;
    @Autowired InventoryStockCountRepository stockCounts;
    @Autowired SuggestionRepository suggestions;
    @Autowired AgentJobRepository jobs;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId, latteId, posId;
    LocalDate from;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = members.save(Member.create("e" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "01000000000")).getId();
        storeId = stores.save(Store.create(memberId, "%09d1".formatted(memberId), "승인카페", "사장", LocalDate.of(2020, 1, 1))).getId();
        latteId = menus.save(Menu.create(storeId, "카페라떼", "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
        // 라떼 원가 950 → 1개 할인 상한 (4500 − 950) × 50% = 1,775
        Instant since = Instant.parse("2020-01-01T00:00:00Z");
        Long milk = items.save(InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, null, null)).getId();
        Long bean = items.save(InventoryItem.create(storeId, "원두", ItemType.INGREDIENT, null, ItemUnit.G, null, null)).getId();
        costs.save(ItemCost.create(storeId, milk, new BigDecimal("2.5"), since, ItemCostSource.MANUAL, null));
        costs.save(ItemCost.create(storeId, bean, new BigDecimal("25"), since, ItemCostSource.MANUAL, null));
        recipes.save(RecipeItem.create(storeId, latteId, milk, new BigDecimal("200"), RecipeAppliesTo.ALL, RecipeSource.OWNER, since));
        recipes.save(RecipeItem.create(storeId, latteId, bean, new BigDecimal("18"), RecipeAppliesTo.ALL, RecipeSource.OWNER, since));
        jdbc.update("UPDATE store SET coupon_settings = ?::jsonb WHERE store_id = ?",
                "{\"goal\":\"SLOW_HOURS\",\"monthlyBudget\":100000,\"excludedMenuIds\":[],\"excludedHours\":[],\"readjustLimit\":2}", storeId);
        from = LocalDate.now(KST).plusDays(2);
        posId = jdbc.queryForObject("""
                INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at)
                VALUES (?, 'TOSS_PLACE', 'CONNECTED', ?, 'test/ref', now()) RETURNING integration_id
                """, Long.class, storeId, "TP-" + UUID.randomUUID());
    }

    @Test
    void 승인하면_결정_기록_쿠폰_반영대기_실행요청을_만든다() throws Exception {
        String key = "coupon:store:" + storeId + ":0";
        Long id = suggestion(key, 1, "PENDING", condition(from, "500"));

        decide(id, "APPROVED", "좋아요").andExpect(status().isCreated())
                .andExpect(jsonPath("$.decision").value("APPROVED"))
                .andExpect(jsonPath("$.suggestionStatus").value("APPROVED"))
                .andExpect(jsonPath("$.reason").value("좋아요"))
                .andExpect(jsonPath("$.coupon.posSyncStatus").value("PENDING"))     // 승인만으로 발행 완료가 아니다
                .andExpect(jsonPath("$.coupon.name").value("평일 오후 라떼 500원 할인"))
                .andExpect(jsonPath("$.coupon.validFrom").value(from.toString()))
                .andExpect(jsonPath("$.coupon.workflowKey").value(key));

        assertThat(jdbc.queryForObject("SELECT status FROM suggestion WHERE suggestion_id = ?", String.class, id)).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT approved_scope->>'name' FROM approval WHERE suggestion_id = ?", String.class, id))
                .isEqualTo("평일 오후 라떼 500원 할인");
        assertThat(jdbc.queryForObject("SELECT (conditions->>'maxDiscountAmount')::numeric FROM coupon WHERE workflow_key = ?", BigDecimal.class, key))
                .isEqualByComparingTo("15000");                                     // 30장 × 500원 (#150 예산 사용액이 읽는다)
        assertThat(jdbc.queryForObject("SELECT integration_id FROM coupon WHERE workflow_key = ?", Long.class, key)).isEqualTo(posId);
        var execution = jdbc.queryForMap("SELECT operation, exec_status, idempotency_key, coupon_id IS NOT NULL AS has_coupon FROM execution WHERE store_id = ?", storeId);
        assertThat(execution).containsEntry("operation", "COUPON_CREATE").containsEntry("exec_status", "PENDING")
                .containsEntry("idempotency_key", "COUPON_CREATE:" + key).containsEntry("has_coupon", true);
    }

    @Test
    void 같은_결정을_다시_보내면_처음_결과를_200으로() throws Exception {
        Long id = suggestion("coupon:store:" + storeId + ":0", 1, "PENDING", condition(from, "500"));
        long approvalId = JSON.readTree(decide(id, "APPROVED", null).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString())
                .get("approvalId").asLong();

        decide(id, "APPROVED", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalId").value(approvalId))
                .andExpect(jsonPath("$.coupon.posSyncStatus").value("PENDING"));
        assertThat(counts()).containsExactly(1, 1, 1);                              // approval · coupon · execution
    }

    @Test
    void 동시에_두_번_승인해도_쿠폰은_하나() throws Exception {
        Long id = suggestion("coupon:store:" + storeId + ":0", 1, "PENDING", condition(from, "500"));
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> { go.await(); return decide(id, "APPROVED", null).andReturn().getResponse().getStatus(); }));
            }
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> r : results) statuses.add(r.get());
            assertThat(statuses).containsExactlyInAnyOrder(201, 200);
        } finally {
            pool.shutdownNow();
        }
        assertThat(counts()).containsExactly(1, 1, 1);
    }

    @Test
    void 보류와_반려는_기록만_하고_보류한_추천안은_다시_승인할_수_있다() throws Exception {
        Long held = suggestion("coupon:store:" + storeId + ":h", 1, "PENDING", condition(from, "500"));
        decide(held, "ON_HOLD", "다음 주에 보자").andExpect(status().isCreated())
                .andExpect(jsonPath("$.suggestionStatus").value("ON_HOLD"))
                .andExpect(jsonPath("$.coupon").doesNotExist());
        assertThat(counts()).containsExactly(1, 0, 0);
        decide(held, "APPROVED", null).andExpect(status().isCreated()).andExpect(jsonPath("$.suggestionStatus").value("APPROVED"));
        assertThat(counts()).containsExactly(2, 1, 1);                              // 보류 1 + 승인 1

        Long rejected = suggestion("coupon:store:" + storeId + ":r", 1, "PENDING", condition(from.plusDays(10), "500"));
        decide(rejected, "REJECTED", "할인이 커요").andExpect(status().isCreated()).andExpect(jsonPath("$.suggestionStatus").value("REJECTED"));
        decide(rejected, "APPROVED", null).andExpect(status().isConflict());        // 반려는 다시 결정할 수 없다
    }

    @Test
    void 결정할_수_없는_추천안은_409() throws Exception {
        Long needsFix = suggestion("coupon:store:" + storeId + ":n", 1, "NEEDS_FIX", condition(from, "500"));
        decide(needsFix, "APPROVED", null).andExpect(status().isConflict());

        String key = "coupon:store:" + storeId + ":v";
        Long v1 = suggestion(key, 1, "SUPERSEDED", condition(from, "500"));
        suggestion(key, 2, "PENDING", condition(from, "600"));
        decide(v1, "APPROVED", null).andExpect(status().isConflict());              // 옛 버전

        // 재추천 작업이 도는 중에 이전 버전을 승인 → 늦게 저장된 검토 대기 버전은 승인할 수 없다 (#151 리뷰)
        String raced = "coupon:store:" + storeId + ":a";
        suggestion(raced, 1, "APPROVED", condition(from, "500"));
        Long late = suggestion(raced, 2, "PENDING", condition(from, "500"));
        decide(late, "APPROVED", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("이미 승인한 추천안이 있어요. 새로 추천받아 주세요"));

        // 같은 업무 키로 AI 재추천 중
        String running = "coupon:store:" + storeId + ":j";
        Long pending = suggestion(running, 1, "PENDING", condition(from, "500"));
        jobs.save(AgentJob.create(storeId, memberId, AgentJobType.COUPON_SUGGEST, running, Map.of(), Instant.now().plus(Duration.ofMinutes(10))));
        decide(pending, "APPROVED", null).andExpect(status().isConflict());
        assertThat(counts()).containsExactly(0, 0, 0);
    }

    @Test
    void 승인_시점에_다시_검증해_맞지_않으면_422_아무것도_저장하지_않는다() throws Exception {
        Long past = suggestion("coupon:store:" + storeId + ":0", 1, "PENDING", condition(LocalDate.now(KST).minusDays(1), "500"));
        decide(past, "APPROVED", null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("COUPON_CONDITION_INVALID"))
                .andExpect(jsonPath("$.validation.issues[0].code").value("PAST_PERIOD"));
        Long overBudget = suggestion("coupon:store:" + storeId + ":b", 1, "PENDING", condition(from, "1000", 200));   // 200장 × 1,000 > 100,000
        decide(overBudget, "APPROVED", null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.validation.issues[*].code").value(hasItem("OVER_BUDGET")));
        assertThat(counts()).containsExactly(0, 0, 0);
        assertThat(jdbc.queryForObject("SELECT status FROM suggestion WHERE suggestion_id = ?", String.class, past)).isEqualTo("PENDING");
    }

    @Test
    void 승인_시점에_재고가_부족한_재료를_쓰면_422_STOCK_CONFLICT_아무것도_저장하지_않는다() throws Exception {
        // 우유 재고 0 (부족). 원두는 재고를 몰라 판단하지 않는다
        Long milk = jdbc.queryForObject("SELECT item_id FROM item WHERE store_id = ? AND name = '우유'", Long.class, storeId);
        stockCounts.save(InventoryStockCount.initial(storeId, milk, BigDecimal.ZERO, Instant.now().minus(Duration.ofHours(1)), null));
        Long id = suggestion("coupon:store:" + storeId + ":0", 1, "PENDING", condition(from, "500"));
        decide(id, "APPROVED", null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("COUPON_CONDITION_INVALID"))
                .andExpect(jsonPath("$.validation.issues.length()").value(1))
                .andExpect(jsonPath("$.validation.issues[0].code").value("STOCK_CONFLICT"));
        assertThat(counts()).containsExactly(0, 0, 0);
        assertThat(jdbc.queryForObject("SELECT status FROM suggestion WHERE suggestion_id = ?", String.class, id)).isEqualTo("PENDING");
    }

    @Test
    void 조건이_형식_규칙에_맞지_않으면_승인할_수_없다_409() throws Exception {
        // #226 리뷰: 저장된 payload 를 CouponConditionRequest 로 읽을 때도 @NotBlank · @Size 같은 형식 규칙을 본다
        Map<String, Object> blankName = condition(from, "500");
        blankName.put("name", "  ");
        Long id = suggestion("coupon:store:" + storeId + ":0", 1, "PENDING", blankName);
        decide(id, "APPROVED", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_SUGGESTION_NOT_APPROVABLE"));

        Map<String, Object> noMenus = condition(from, "500");
        noMenus.put("menuIds", List.of());
        Long empty = suggestion("coupon:store:" + storeId + ":m", 1, "PENDING", noMenus);
        decide(empty, "APPROVED", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_SUGGESTION_NOT_APPROVABLE"));
        assertThat(counts()).containsExactly(0, 0, 0);
    }

    @Test
    void POS_연동이_없으면_승인은_409_보류는_된다() throws Exception {
        jdbc.update("UPDATE integration SET status = 'DISCONNECTED' WHERE integration_id = ?", posId);
        Long id = suggestion("coupon:store:" + storeId + ":0", 1, "PENDING", condition(from, "500"));
        decide(id, "APPROVED", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_POS_NOT_CONNECTED"));
        decide(id, "ON_HOLD", null).andExpect(status().isCreated());
    }

    @Test
    void 다른_매장_다른_종류_형식_오류() throws Exception {
        Long id = suggestion("coupon:store:" + storeId + ":0", 1, "PENDING", condition(from, "500"));
        Long other = members.save(Member.create("x" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "01000000009")).getId();
        mvc.perform(post(url(id)).contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVED\"}")
                .with(jwt().jwt(j -> j.subject(String.valueOf(other))))).andExpect(status().isForbidden());
        Long recipe = suggestions.save(Suggestion.createByAi(storeId, "recipe-draft:menu:" + latteId, 1, null, SuggestionType.MENU, 100,
                "레시피", null, Map.of(), Map.of(), null, LocalDate.now(KST), null)).getId();
        decide(recipe, "APPROVED", null).andExpect(status().isNotFound());
        decide(999_999L, "APPROVED", null).andExpect(status().isNotFound());
        mvc.perform(post(url(id)).contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"MAYBE\"}")
                .with(jwt().jwt(j -> j.subject(String.valueOf(memberId))))).andExpect(status().isBadRequest());
        assertThat(counts()).containsExactly(0, 0, 0);
    }

    // ---- 도우미 ----

    private Long suggestion(String key, int version, String status, Map<String, Object> payload) {
        Long id = suggestions.save(Suggestion.createByAi(storeId, key, version, null, SuggestionType.COUPON, 1, "AI 추천 쿠폰", "근거",
                payload, Map.of(), null, LocalDate.now(KST), null)).getId();
        jdbc.update("UPDATE suggestion SET status = ? WHERE suggestion_id = ?", status, id);
        return id;
    }

    private Map<String, Object> condition(LocalDate start, String discount) {
        return condition(start, discount, 30);
    }

    private Map<String, Object> condition(LocalDate start, String discount, int issueQty) {
        Map<String, Object> c = new HashMap<>();
        c.put("name", "평일 오후 라떼 " + discount + "원 할인");
        c.put("goal", "SLOW_HOURS");
        c.put("menuIds", List.of(latteId));
        c.put("discountType", "AMOUNT");
        c.put("discountValue", discount);
        c.put("validFrom", start.toString());
        c.put("validTo", start.plusDays(6).toString());
        c.put("timeRanges", List.of(Map.of("start", "14:00", "end", "17:00")));
        c.put("daysOfWeek", List.of());
        c.put("issueQty", issueQty);
        c.put("usageLimitQty", null);
        c.put("reason", "한가한 오후 방문을 늘립니다");
        return c;
    }

    private ResultActions decide(Long suggestionId, String decision, String reason) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("decision", decision);
        if (reason != null) body.put("reason", reason);
        return mvc.perform(post(url(suggestionId)).contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body))
                .with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }

    private String url(Long suggestionId) {
        return "/api/stores/" + storeId + "/coupons/suggestions/" + suggestionId + "/decisions";
    }

    /** 이 매장의 approval · coupon · execution 행 수 */
    private List<Integer> counts() {
        return List.of("approval", "coupon", "execution").stream()
                .map(t -> jdbc.queryForObject("SELECT count(*) FROM " + t + " WHERE store_id = ?", Integer.class, storeId)).toList();
    }
}
