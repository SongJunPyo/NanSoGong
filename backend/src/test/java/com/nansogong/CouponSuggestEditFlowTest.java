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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 쿠폰 추천안 직접 수정 (#194): 고친 조건을 다시 검증해 통과하면 새 버전(OWNER_EDITED), 실패하면 422 · 저장 안 함.
 * 최신 버전 · 검토 대기 또는 보완 필요(VALIDATION)만, 같은 업무에 승인 버전이 있으면 409.
 */
@SpringBootTest(properties = "app.inventory.deduct-job-enabled=false")
@Import(TestcontainersConfig.class)
class CouponSuggestEditFlowTest {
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
    Long memberId, storeId, latteId;
    LocalDate from;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = members.save(Member.create("e" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "01000000000")).getId();
        storeId = stores.save(Store.create(memberId, "%09d2".formatted(memberId), "수정카페", "사장", LocalDate.of(2020, 1, 1))).getId();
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
    }

    @Test
    void 검토_대기_추천안을_고치면_새_버전_OWNER_EDITED_이전_버전은_대체됨() throws Exception {
        String key = "coupon:store:" + storeId + ":0";
        Long base = suggestion(key, 1, "PENDING", Map.of());

        edit(base, condition("평일 오후 라떼 700원 할인", "700"), "할인을 조금 더 크게").andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.parentSuggestionId").value(base))
                .andExpect(jsonPath("$.changeSource").value("OWNER_EDITED"))
                .andExpect(jsonPath("$.changeReason").value("할인을 조금 더 크게"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.workflowKey").value(key))
                .andExpect(jsonPath("$.title").value("평일 오후 라떼 700원 할인"))
                .andExpect(jsonPath("$.payload.discountValue").value(700))
                .andExpect(jsonPath("$.evidence.stage").doesNotExist())
                .andExpect(jsonPath("$.evidence.validation.valid").value(true))
                .andExpect(jsonPath("$.evidence.validation.calculated.maxDiscountAmount").value(21000));   // 30 × 700
        owner(base).andExpect(jsonPath("$.status").value("SUPERSEDED"));
    }

    @Test
    void 검증_실패로_보류된_추천안도_고치면_검토_대기가_된다() throws Exception {
        Long base = suggestion("coupon:store:" + storeId + ":0", 1, "NEEDS_FIX", Map.of("stage", "VALIDATION"));
        edit(base, condition("라떼 500원", "500"), null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.changeReason").doesNotExist());
    }

    @Test
    void 사장님이_보류한_추천안도_고칠_수_있다() throws Exception {
        // 보류는 결정이 아니다 (#192): 고치면 새 검토 대기 버전, 보류 버전은 대체됨
        Long held = suggestion("coupon:store:" + storeId + ":0", 1, "ON_HOLD", Map.of());
        edit(held, condition("라떼 500원", "500"), "보류했다가 할인 조정").andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.parentSuggestionId").value(held));
        owner(held).andExpect(jsonPath("$.status").value("SUPERSEDED"));
    }

    @Test
    void 같은_업무로_AI_재추천이_도는_중이면_고칠_수_없다() throws Exception {
        String key = "coupon:store:" + storeId + ":0";
        Long base = suggestion(key, 1, "PENDING", Map.of());
        Long job = jobs.save(AgentJob.create(storeId, memberId, AgentJobType.COUPON_SUGGEST, key, Map.of(),
                Instant.now().plus(Duration.ofMinutes(10)))).getId();
        edit(base, condition("라떼 500원", "500"), null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("AI 가 다시 추천하는 중이에요. 끝난 뒤 고쳐 주세요"));
        assertThat(versions()).isEqualTo(1);

        // 작업이 끝나면 다시 고칠 수 있다. 다른 업무 키의 작업은 상관없다
        jdbc.update("UPDATE ai_job SET status = 'FAILED', error_code = 'TEST', finished_at = now() WHERE ai_job_id = ?", job);
        jobs.save(AgentJob.create(storeId, memberId, AgentJobType.COUPON_SUGGEST, "coupon:store:" + storeId + ":999", Map.of(),
                Instant.now().plus(Duration.ofMinutes(10))));
        edit(base, condition("라떼 500원", "500"), null).andExpect(status().isCreated());
    }

    @Test
    void 다시_검증에_실패하면_422_검증결과를_주고_저장하지_않는다() throws Exception {
        Long base = suggestion("coupon:store:" + storeId + ":0", 1, "PENDING", Map.of());
        edit(base, condition("라떼 3,000원", "3000"), null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("COUPON_CONDITION_INVALID"))
                .andExpect(jsonPath("$.validation.valid").value(false))
                .andExpect(jsonPath("$.validation.issues[0].code").value("LOW_MARGIN"))      // 3,000 > 1,775
                .andExpect(jsonPath("$.validation.calculated.menus[0].discountAmount").value(3000));
        assertThat(versions()).isEqualTo(1);
        owner(base).andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void 재고가_부족한_재료를_쓰는_메뉴로_고치면_422_STOCK_CONFLICT() throws Exception {
        // 우유 재고 0 (부족). 원두는 재고를 몰라 판단하지 않는다
        Long milk = jdbc.queryForObject("SELECT item_id FROM item WHERE store_id = ? AND name = '우유'", Long.class, storeId);
        stockCounts.save(InventoryStockCount.initial(storeId, milk, BigDecimal.ZERO, Instant.now().minus(Duration.ofHours(1)), null));
        Long base = suggestion("coupon:store:" + storeId + ":0", 1, "PENDING", Map.of());
        edit(base, condition("라떼 500원", "500"), null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("COUPON_CONDITION_INVALID"))
                .andExpect(jsonPath("$.validation.issues.length()").value(1))
                .andExpect(jsonPath("$.validation.issues[0].code").value("STOCK_CONFLICT"))
                .andExpect(jsonPath("$.validation.issues[0].menuId").value(latteId));
        assertThat(versions()).isEqualTo(1);
        owner(base).andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void 고칠_수_없는_추천안은_409() throws Exception {
        // 사전 점검 보류: 조건이 없다
        Long precheck = suggestion("coupon:store:" + storeId + ":p", 1, "NEEDS_FIX", Map.of("stage", "PRECHECK"));
        edit(precheck, condition("라떼", "500"), null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COUPON_SUGGESTION_NOT_EDITABLE"));
        // 승인 · 반려된 추천안
        Long approved = suggestion("coupon:store:" + storeId + ":a", 1, "APPROVED", Map.of());
        edit(approved, condition("라떼", "500"), null).andExpect(status().isConflict());
        // 옛 버전 (더 새로운 버전이 있음)
        String key = "coupon:store:" + storeId + ":v";
        Long v1 = suggestion(key, 1, "PENDING", Map.of());
        edit(v1, condition("라떼 500원", "500"), null).andExpect(status().isCreated());
        edit(v1, condition("라떼 600원", "600"), null).andExpect(status().isConflict());
        // 재추천 작업이 도는 중에 이전 버전을 승인 → 늦게 저장된 검토 대기 버전은 같은 업무라 고칠 수 없다 (#151 리뷰)
        String raced = "coupon:store:" + storeId + ":r";
        suggestion(raced, 1, "APPROVED", Map.of());
        Long late = suggestion(raced, 2, "PENDING", Map.of());
        edit(late, condition("라떼 500원", "500"), null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));
    }

    @Test
    void 다른_매장_다른_종류_형식_오류() throws Exception {
        Long base = suggestion("coupon:store:" + storeId + ":0", 1, "PENDING", Map.of());
        Long other = members.save(Member.create("x" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "01000000009")).getId();
        mvc.perform(post(url(base)).contentType(MediaType.APPLICATION_JSON).content(body(condition("라떼", "500"), null))
                .with(jwt().jwt(j -> j.subject(String.valueOf(other))))).andExpect(status().isForbidden());

        Long recipe = suggestions.save(Suggestion.createByAi(storeId, "recipe-draft:menu:" + latteId, 1, null, SuggestionType.MENU, 100,
                "레시피", null, Map.of(), Map.of(), null, LocalDate.now(KST), null)).getId();
        edit(recipe, condition("라떼", "500"), null).andExpect(status().isNotFound());
        edit(999_999L, condition("라떼", "500"), null).andExpect(status().isNotFound());

        Map<String, Object> duplicated = new HashMap<>(condition("라떼", "500"));
        duplicated.put("menuIds", List.of(latteId, latteId));
        edit(base, duplicated, null).andExpect(status().isBadRequest());
        Map<String, Object> missing = new HashMap<>(condition("라떼", "500"));
        missing.remove("issueQty");
        edit(base, missing, null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COUPON_INVALID_REQUEST"));
        assertThat(versions()).isEqualTo(1);
    }

    // ---- 도우미 ----

    private Long suggestion(String key, int version, String status, Map<String, Object> evidence) {
        Long id = suggestions.save(Suggestion.createByAi(storeId, key, version, null, SuggestionType.COUPON, 1, "AI 추천 쿠폰", "근거",
                Map.of("name", "AI 추천 쿠폰"), evidence, null, LocalDate.now(KST), null)).getId();
        jdbc.update("UPDATE suggestion SET status = ? WHERE suggestion_id = ?", status, id);
        return id;
    }

    private Map<String, Object> condition(String name, String discount) {
        return Map.ofEntries(Map.entry("name", name), Map.entry("goal", "SLOW_HOURS"), Map.entry("menuIds", List.of(latteId)),
                Map.entry("discountType", "AMOUNT"), Map.entry("discountValue", discount),
                Map.entry("validFrom", from.toString()), Map.entry("validTo", from.plusDays(6).toString()),
                Map.entry("timeRanges", List.of(Map.of("start", "14:00", "end", "17:00"))),
                Map.entry("daysOfWeek", List.of("MON", "TUE", "WED", "THU", "FRI")),
                Map.entry("issueQty", 30), Map.entry("reason", "한가한 오후 방문을 늘립니다"));
    }

    private String body(Map<String, Object> condition, String reason) {
        Map<String, Object> body = new HashMap<>();
        body.put("condition", condition);
        if (reason != null) body.put("changeReason", reason);
        return JSON.writeValueAsString(body);
    }

    private ResultActions edit(Long suggestionId, Map<String, Object> condition, String reason) throws Exception {
        return mvc.perform(post(url(suggestionId)).contentType(MediaType.APPLICATION_JSON).content(body(condition, reason))
                .with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }

    private ResultActions owner(Long suggestionId) throws Exception {
        return mvc.perform(get("/api/stores/" + storeId + "/agent/suggestions/" + suggestionId)
                .with(jwt().jwt(j -> j.subject(String.valueOf(memberId))))).andExpect(status().isOk());
    }

    private String url(Long suggestionId) {
        return "/api/stores/" + storeId + "/coupons/suggestions/" + suggestionId + "/edits";
    }

    private int versions() {
        return jdbc.queryForObject("SELECT count(*) FROM suggestion WHERE store_id = ? AND suggestion_type = 'COUPON'", Integer.class, storeId);
    }
}
