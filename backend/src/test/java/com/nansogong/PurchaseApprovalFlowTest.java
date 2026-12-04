package com.nansogong;

import com.jayway.jsonpath.JsonPath;
import com.nansogong.model.AgentJob;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryStockCount;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.Store;
import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.repository.SuggestionRepository;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
 * 발주 추천안 검토 · 수정 · 승인 · 보류 · 반려 · 재생성 흐름 (#400). 추천안은 P3(#305)가 저장하는 모양 그대로 DB 에 넣고 시작한다.
 * 재생성의 AI 접수는 가짜 AI 서비스(FakeAiService)라 실제 모델 호출은 없다.
 *
 * 매장: 한빛커피유통(API) · 쿠팡(BROWSER) · 동네상회(MANUAL). 추천안(한빛): 우유 A-200 90개(2,600원, 배송 3,000) + 원두 A-100 20개(21,000원, 배송 3,000) = 660,000원
 */
@SpringBootTest(properties = {"app.internal.token=" + PurchaseApprovalFlowTest.INTERNAL, "app.inventory.deduct-job-enabled=false"})
@Import(TestcontainersConfig.class)
class PurchaseApprovalFlowTest {

    static final String INTERNAL = "purchase-approval-internal-token";
    private static final FakeAiService AI = new FakeAiService();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.ai-service.base-url", AI::baseUrl);
        registry.add("app.ai-service.token", () -> "purchase-approval-ai-token");
    }

    @AfterAll
    static void stop() {
        AI.stop();
    }

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired InventoryStockCountRepository inventoryStockCountRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired SuggestionRepository suggestionRepository;
    @Autowired AgentJobRepository agentJobRepository;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId, hanbitId, milkId, beanId;
    String base;
    final LocalDate milkArrival = LocalDate.now().plusDays(1);
    final LocalDate beanArrival = LocalDate.now().plusDays(2);

    @BeforeEach
    void setUp() {
        AI.reset();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("a" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d6".formatted(memberId), "발주카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        hanbitId = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.register(storeId, "한빛커피유통", PurchaseOrderChannel.API, "02-000-0000", 1)).getId();
        milkId = item("우유", ItemUnit.ML, "팩");
        beanId = item("원두", ItemUnit.G, "봉");
        base = "/api/stores/" + storeId + "/purchase-orders/suggestions/";
    }

    // ---- 승인 · 보류 · 반려 ----

    @Test
    void 승인하면_승인_범위를_남기고_보내기_전_발주를_만들고_같은_결정은_한_번만_반영한다() throws Exception {
        long suggestion = suggestion(defaultPayload(), 1, null);

        String body = decide(suggestion, "APPROVED", "재고 상황 확인").andExpect(status().isCreated())
                .andExpect(jsonPath("$.decision").value("APPROVED"))
                .andExpect(jsonPath("$.suggestionStatus").value("APPROVED"))
                .andExpect(jsonPath("$.purchaseOrder.status").value("READY_TO_SEND"))
                .andExpect(jsonPath("$.purchaseOrder.orderMethod").value("API"))
                .andExpect(jsonPath("$.purchaseOrder.totalAmount").value(660000))
                .andExpect(jsonPath("$.purchaseOrder.shippingFee").value(6000))
                .andExpect(jsonPath("$.purchaseOrder.expectedArrival").value(beanArrival.toString()))
                .andExpect(jsonPath("$.purchaseOrder.lines.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        long approvalId = JsonPath.<Number>read(body, "$.approvalId").longValue();
        long orderId = JsonPath.<Number>read(body, "$.purchaseOrder.id").longValue();

        // 승인 범위 = 실행기 PLACE_ORDER 칸 (P5 가 주문 직전에 대조한다)
        String scope = jdbc.queryForObject("SELECT approved_scope::text FROM approval WHERE approval_id = ?", String.class, approvalId);
        assertThat(JsonPath.<Number>read(scope, "$.supplierId").longValue()).isEqualTo(hanbitId);
        assertThat(JsonPath.<Number>read(scope, "$.maxTotalAmount").intValue()).isEqualTo(660000);
        assertThat(JsonPath.<String>read(scope, "$.items[0].productRef")).isEqualTo("A-200");
        assertThat(JsonPath.<Object>read(scope, "$.items[0].optionId")).isNull();
        assertThat(JsonPath.<String>read(scope, "$.items[0].sellerName")).isEqualTo("가나다 식자재");
        assertThat(JsonPath.<Number>read(scope, "$.items[0].qty").intValue()).isEqualTo(90);
        assertThat(JsonPath.<String>read(scope, "$.items[1].deliverBy")).isEqualTo(beanArrival.toString());

        Map<String, Object> order = jdbc.queryForMap("SELECT approval_id, workflow_key, payment_status, ordered_at FROM purchase_order WHERE purchase_order_id = ?", orderId);
        assertThat(((Number) order.get("approval_id")).longValue()).isEqualTo(approvalId);
        assertThat(order.get("workflow_key")).isEqualTo(workflowKey());
        assertThat(order.get("payment_status")).isEqualTo("PENDING");
        assertThat(order.get("ordered_at")).isNull();                       // 아직 보내지 않았다 (P5)
        assertThat(jdbc.queryForList("SELECT purchase_unit, product_options::text FROM purchase_order_item WHERE purchase_order_id = ? ORDER BY item_id", orderId))
                .extracting(row -> row.get("purchase_unit")).containsExactly("팩", "봉");

        // 같은 결정을 다시: 200 + 처음 결과, 발주는 하나
        decide(suggestion, "APPROVED", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalId").value(approvalId))
                .andExpect(jsonPath("$.purchaseOrder.id").value(orderId));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM purchase_order WHERE store_id = ?", Integer.class, storeId)).isEqualTo(1);

        // 승인 발주는 입고 예정에 들어간다 (다시 추천받아도 같은 양이 또 나오지 않게)
        user(get("/api/stores/" + storeId + "/purchase-orders/needs")).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.itemId == " + milkId + ")].incomingQty").value(90000.0));
        // 결정된 추천안은 다시 결정 · 수정할 수 없다
        decide(suggestion, "REJECTED", null).andExpect(status().isConflict());
    }

    @Test
    void 보류는_다시_결정할_수_있고_반려는_발주를_만들지_않는다() throws Exception {
        long suggestion = suggestion(defaultPayload(), 1, null);

        decide(suggestion, "ON_HOLD", "다음 주에 다시").andExpect(status().isCreated())
                .andExpect(jsonPath("$.suggestionStatus").value("ON_HOLD"))
                .andExpect(jsonPath("$.reason").value("다음 주에 다시"))
                .andExpect(jsonPath("$.purchaseOrder").isEmpty());
        decide(suggestion, "REJECTED", "  ").andExpect(status().isCreated())
                .andExpect(jsonPath("$.suggestionStatus").value("REJECTED"))
                .andExpect(jsonPath("$.reason").isEmpty())
                .andExpect(jsonPath("$.purchaseOrder").isEmpty());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM purchase_order WHERE store_id = ?", Integer.class, storeId)).isZero();
    }

    @Test
    void 거래처가_단골_가게로_바뀌거나_없어졌거나_품목이_사용_중지거나_예전_모양이면_승인하지_않는다() throws Exception {
        long suggestion = suggestion(defaultPayload(), 1, null);
        jdbc.update("UPDATE supplier SET order_channel = 'MANUAL' WHERE supplier_id = ?", hanbitId);
        decide(suggestion, "APPROVED", null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
        jdbc.update("UPDATE supplier SET order_channel = 'API' WHERE supplier_id = ?", hanbitId);

        jdbc.update("UPDATE item SET is_active = false WHERE item_id = ?", beanId);
        decide(suggestion, "APPROVED", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("원두")));
        jdbc.update("UPDATE item SET is_active = true WHERE item_id = ?", beanId);
        // 실패한 승인은 아무것도 남기지 않는다 (같은 트랜잭션)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM approval WHERE suggestion_id = ?", Integer.class, suggestion)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM suggestion WHERE suggestion_id = ?", String.class, suggestion)).isEqualTo("PENDING");

        // 예전 데모 모양 (quantity · unit 만)
        long old = suggestion(Map.of("supplierId", hanbitId, "items", List.of(Map.of("itemId", milkId, "quantity", 88, "unit", "팩"))), 1,
                "po-" + storeId + "-old");
        decide(old, "APPROVED", null).andExpect(status().isConflict());

        // 다른 매장 사장님
        Long other = memberRepository.save(Member.create("o" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        mvc.perform(post(base + suggestion + "/decisions").with(jwt().jwt(j -> j.subject(String.valueOf(other))))
                .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVED\"}")).andExpect(status().isForbidden());
    }

    @Test
    void 도착_예정일이_지난_추천안은_승인하지_않고_오늘_도착은_승인한다() throws Exception {
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
        Map<String, Object> payload = defaultPayload();
        @SuppressWarnings("unchecked") List<Map<String, Object>> items = (List<Map<String, Object>>) payload.get("items");
        items.get(0).put("expectedArrival", today.minusDays(1).toString());   // 월요일에 만든 "화요일 도착"을 수요일에 승인
        long suggestion = suggestion(payload, 1, null);

        decide(suggestion, "APPROVED", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("도착 예정일")));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM approval WHERE suggestion_id = ?", Integer.class, suggestion)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM purchase_order WHERE store_id = ?", Integer.class, storeId)).isZero();
        decide(suggestion, "REJECTED", null).andExpect(status().isCreated());   // 보류 · 반려는 막지 않는다

        items.get(0).put("expectedArrival", today.toString());
        long todayArrival = suggestion(payload, 1, "purchase:store:" + storeId + ":supplier:" + hanbitId + ":today");
        decide(todayArrival, "APPROVED", null).andExpect(status().isCreated());
    }

    // ---- 수정 ----

    @Test
    void 품목을_빼고_수량을_바꾸면_금액을_다시_계산한_새_버전이고_그_버전을_승인하면_그대로_발주된다() throws Exception {
        long v1 = suggestion(defaultPayload(), 1, null);

        String body = edit(v1, "{\"items\":[{\"itemId\":" + milkId + ",\"qty\":80}],\"reason\":\"STOCK_SITUATION\",\"reasonText\":\"주말 행사 취소\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.changeSource").value("OWNER_EDITED"))
                .andExpect(jsonPath("$.changeReason").value("STOCK_SITUATION: 주말 행사 취소"))
                .andExpect(jsonPath("$.title").value("한빛커피유통 발주 (우유)"))
                .andExpect(jsonPath("$.payload.items.length()").value(1))
                .andExpect(jsonPath("$.payload.items[0].qty").value(80))
                .andExpect(jsonPath("$.payload.items[0].lineAmount").value(208000))
                .andExpect(jsonPath("$.payload.totalAmount").value(211000))          // 80 × 2,600 + 배송 3,000
                .andExpect(jsonPath("$.evidence.ownerEdit.removedItemIds[0]").value(beanId))
                .andExpect(jsonPath("$.evidence.ownerEdit.changed[0].fromQty").value(90))
                .andExpect(jsonPath("$.evidence.needs").exists())                    // AI 근거는 그대로
                .andReturn().getResponse().getContentAsString();
        long v2 = JsonPath.<Number>read(body, "$.suggestionId").longValue();
        assertThat(jdbc.queryForObject("SELECT status FROM suggestion WHERE suggestion_id = ?", String.class, v1)).isEqualTo("SUPERSEDED");

        decide(v1, "APPROVED", null).andExpect(status().isConflict());            // 옛 버전
        decide(v2, "APPROVED", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.purchaseOrder.lines.length()").value(1))
                .andExpect(jsonPath("$.purchaseOrder.totalAmount").value(211000));
        edit(v2, "{\"items\":[{\"itemId\":" + milkId + ",\"qty\":70}],\"reason\":\"OTHER\",\"reasonText\":\"x\"}")
                .andExpect(status().isConflict());                                  // 승인된 추천안
    }

    @Test
    void 수정_요청이_추천안과_맞지_않으면_400() throws Exception {
        long v1 = suggestion(defaultPayload(), 1, null);
        edit(v1, "{\"items\":[{\"itemId\":999999,\"qty\":1}],\"reason\":\"SUPPLIER\"}").andExpect(status().isBadRequest());
        edit(v1, "{\"items\":[{\"itemId\":" + milkId + ",\"qty\":90},{\"itemId\":" + beanId + ",\"qty\":20}],\"reason\":\"SUPPLIER\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("바뀐 것이 없어요"));
        edit(v1, "{\"items\":[{\"itemId\":" + milkId + ",\"qty\":1},{\"itemId\":" + milkId + ",\"qty\":2}],\"reason\":\"SUPPLIER\"}")
                .andExpect(status().isBadRequest());
        edit(v1, "{\"items\":[{\"itemId\":" + milkId + ",\"qty\":1}],\"reason\":\"OTHER\"}").andExpect(status().isBadRequest());
        edit(v1, "{\"items\":[{\"itemId\":" + milkId + ",\"qty\":0}],\"reason\":\"SUPPLIER\"}").andExpect(status().isBadRequest());
        edit(v1, "{\"items\":[],\"reason\":\"SUPPLIER\"}").andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM suggestion WHERE workflow_key = ?", Integer.class, workflowKey())).isEqualTo(1);
    }

    // ---- 재생성 ----

    @Test
    void 재생성은_그_거래처_품목으로_같은_업무_키의_작업을_시작하고_진행_중이면_409() throws Exception {
        long v1 = suggestion(defaultPayload(), 1, null);

        String body = user(post(base + v1 + "/regenerations")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobType").value("PURCHASE_SUGGEST"))
                .andReturn().getResponse().getContentAsString();
        AgentJob job = agentJobRepository.findById(JsonPath.<Number>read(body, "$.jobId").longValue()).orElseThrow();
        assertThat(job.getWorkflowKey()).isEqualTo(workflowKey());
        assertThat(((Number) job.getRequestParams().get("supplierId")).longValue()).isEqualTo(hanbitId);
        assertThat(((Number) job.getRequestParams().get("baseSuggestionId")).longValue()).isEqualTo(v1);
        assertThat(((List<?>) job.getRequestParams().get("itemIds")).stream().map(id -> ((Number) id).longValue()).toList())
                .containsExactly(milkId, beanId);
        assertThat(AI.calls.get()).isEqualTo(1);

        user(post(base + v1 + "/regenerations")).andExpect(status().isConflict());   // 진행 중
        decide(v1, "APPROVED", null).andExpect(status().isConflict());               // AI 재추천 중에는 결정하지 않는다
        assertThat(AI.calls.get()).isEqualTo(1);
    }

    @Test
    void 사장님이_고친_버전을_재생성하면_뺀_품목은_다시_넣지_않는다() throws Exception {
        long v1 = suggestion(defaultPayload(), 1, null);
        String body = edit(v1, "{\"items\":[{\"itemId\":" + milkId + ",\"qty\":75}],\"reason\":\"STOCK_SITUATION\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long v2 = JsonPath.<Number>read(body, "$.suggestionId").longValue();

        String job = user(post(base + v2 + "/regenerations")).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        AgentJob started = agentJobRepository.findById(JsonPath.<Number>read(job, "$.jobId").longValue()).orElseThrow();
        assertThat(((List<?>) started.getRequestParams().get("itemIds")).stream().map(id -> ((Number) id).longValue()).toList())
                .containsExactly(milkId);                                         // 원두는 사장님이 뺐다
    }

    @Test
    void 거래처가_단골_가게로_바뀌었거나_살_품목이_없으면_재생성을_시작하지_않고_409() throws Exception {
        long v1 = suggestion(defaultPayload(), 1, null);
        jdbc.update("UPDATE supplier SET order_channel = 'MANUAL' WHERE supplier_id = ?", hanbitId);
        user(post(base + v1 + "/regenerations")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("단골 가게")));
        jdbc.update("UPDATE supplier SET order_channel = 'API' WHERE supplier_id = ?", hanbitId);

        jdbc.update("UPDATE item SET default_supplier_id = NULL WHERE item_id = ?", milkId);   // 주 거래처 변경
        jdbc.update("UPDATE item SET is_active = false WHERE item_id = ?", beanId);            // 사용 중지
        user(post(base + v1 + "/regenerations")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("살 품목이 없어요")));
        assertThat(AI.calls.get()).isZero();
        assertThat(agentJobRepository.findAll().stream().filter(j -> storeId.equals(j.getStoreId())).count()).isZero();
    }

    @Test
    void 끝난_추천_흐름이나_다른_유형은_재생성하지_않는다() throws Exception {
        long old = suggestion(defaultPayload(), 1, "purchase:store:" + storeId + ":supplier:" + hanbitId + ":12345");
        user(post(base + old + "/regenerations")).andExpect(status().isConflict());
        long coupon = suggestionRepository.saveAndFlush(Suggestion.createByAi(storeId, "coupon:x:" + UUID.randomUUID(), 1, null,
                SuggestionType.COUPON, 50, "쿠폰", null, Map.of(), Map.of(), Map.of(), LocalDate.now(), null)).getId();
        user(post(base + coupon + "/regenerations")).andExpect(status().isNotFound());
        assertThat(AI.calls.get()).isZero();
    }

    // ---- 도우미 ----

    private String workflowKey() {
        return "purchase:store:" + storeId + ":supplier:" + hanbitId + ":0";
    }

    /** P3 가 저장하는 payload 모양 (contracts/purchase-suggest/suggestion.request.json) */
    private Map<String, Object> defaultPayload() {
        List<Map<String, Object>> items = new ArrayList<>();
        items.add(line(milkId, "A-200", "우유 1L", 90, "1000", 2600, milkArrival, 234000));
        items.add(line(beanId, "A-100", "원두 (브라질 산토스)", 20, "1000", 21000, beanArrival, 420000));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("supplierId", hanbitId);
        payload.put("items", items);
        payload.put("totalAmount", 660000);
        return payload;
    }

    private static Map<String, Object> line(Long itemId, String ref, String name, int qty, String units, long price, LocalDate arrival, long amount) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("itemId", itemId);
        line.put("productRef", ref);
        line.put("productName", name);
        line.put("optionId", null);
        line.put("sellerName", "가나다 식자재");
        line.put("qty", qty);
        line.put("unitsPerOrder", units);
        line.put("unitPrice", price);
        line.put("shippingFee", 3000);
        line.put("expectedArrival", arrival.toString());
        line.put("checkedAt", java.time.OffsetDateTime.now(java.time.ZoneId.of("Asia/Seoul")).toString());   // 오늘 확인 (승인 때 도착 기한을 미루지 않게)
        line.put("alternative", null);
        line.put("lineAmount", String.valueOf(amount));
        return line;
    }

    private long suggestion(Map<String, Object> payload, int version, String workflowKey) {
        Map<String, Object> evidence = Map.of("needs", List.of(Map.of("itemId", milkId), Map.of("itemId", beanId)), "checks", List.of());
        return suggestionRepository.saveAndFlush(Suggestion.createByAi(storeId, workflowKey == null ? workflowKey() : workflowKey, version, null,
                SuggestionType.PURCHASE, 50, "한빛커피유통 발주 (우유 외 1개)", null, payload, evidence, Map.of(), LocalDate.now(), null)).getId();
    }

    private Long item(String name, ItemUnit unit, String purchaseUnit) {
        InventoryItem item = inventoryItemRepository.save(InventoryItem.create(storeId, name, ItemType.INGREDIENT, null, unit, purchaseUnit,
                new BigDecimal("1000")));
        item.applyPolicy(new BigDecimal("30000"), new BigDecimal("116000"), Map.of());
        item.changePurchaseSetting(hanbitId, null);
        Long id = inventoryItemRepository.saveAndFlush(item).getId();
        inventoryStockCountRepository.save(InventoryStockCount.initial(storeId, id, new BigDecimal("20000"),
                Instant.now().minus(Duration.ofDays(1)).truncatedTo(ChronoUnit.HOURS), null));
        return id;
    }

    private ResultActions decide(long suggestionId, String decision, String reason) throws Exception {
        String body = reason == null ? "{\"decision\":\"" + decision + "\"}" : "{\"decision\":\"" + decision + "\",\"reason\":\"" + reason + "\"}";
        return user(post(base + suggestionId + "/decisions").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions edit(long suggestionId, String body) throws Exception {
        return user(post(base + suggestionId + "/edits").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions user(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }
}
