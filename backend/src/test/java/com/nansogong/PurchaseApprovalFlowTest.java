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
 * 발주 추천안 검토 · 수정 · 승인 · 보류 · 반려 · 재생성 흐름 (#400 · #463 품목 단위). 추천안은 발주 제안 저장(#305 · #463)이 남기는 모양 그대로 DB 에 넣고 시작한다.
 * 재생성의 AI 접수는 가짜 AI 서비스(FakeAiService)라 실제 모델 호출은 없다.
 *
 * 매장: 한빛커피유통(API, 우유 · 원두의 주 거래처). 제휴몰은 application.yml 의 새벽곳간(saebyeok) · 한바구니(hanbaguni).
 * 우유 추천안 후보 (총액 순): C1 새벽곳간 B-3101 9개 × 25,000 + 배송 3,000 = 228,000 / C2 한빛 A-200 90개 × 2,600 + 배송 3,000 = 237,000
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
    final LocalDate mallArrival = LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(1);
    final LocalDate hanbitArrival = LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(2);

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
    void 고른_후보만_승인_범위에_남기고_보내기_전_발주를_만들고_같은_결정은_한_번만_반영한다() throws Exception {
        long suggestion = suggestion(milkPayload(), 1, null);

        String body = decide(suggestion, "APPROVED", "재고 상황 확인", "C2").andExpect(status().isCreated())
                .andExpect(jsonPath("$.decision").value("APPROVED"))
                .andExpect(jsonPath("$.suggestionStatus").value("APPROVED"))
                .andExpect(jsonPath("$.supplierCreated").value(false))
                .andExpect(jsonPath("$.purchaseOrder.status").value("READY_TO_SEND"))
                .andExpect(jsonPath("$.purchaseOrder.orderMethod").value("API"))
                .andExpect(jsonPath("$.purchaseOrder.supplierId").value(hanbitId))
                .andExpect(jsonPath("$.purchaseOrder.totalAmount").value(237000))
                .andExpect(jsonPath("$.purchaseOrder.shippingFee").value(3000))
                .andExpect(jsonPath("$.purchaseOrder.expectedArrival").value(hanbitArrival.toString()))
                .andExpect(jsonPath("$.purchaseOrder.lines.length()").value(1))
                .andReturn().getResponse().getContentAsString();
        long approvalId = JsonPath.<Number>read(body, "$.approvalId").longValue();
        long orderId = JsonPath.<Number>read(body, "$.purchaseOrder.id").longValue();

        // 승인 범위 = 고른 후보 하나 (P5 가 주문 직전에 대조한다)
        String scope = jdbc.queryForObject("SELECT approved_scope::text FROM approval WHERE approval_id = ?", String.class, approvalId);
        assertThat(JsonPath.<Number>read(scope, "$.supplierId").longValue()).isEqualTo(hanbitId);
        assertThat(JsonPath.<String>read(scope, "$.candidateId")).isEqualTo("C2");
        assertThat(JsonPath.<Object>read(scope, "$.mallKey")).isNull();
        assertThat(JsonPath.<Number>read(scope, "$.maxTotalAmount").intValue()).isEqualTo(237000);
        assertThat(JsonPath.<List<?>>read(scope, "$.items")).hasSize(1);
        assertThat(JsonPath.<Number>read(scope, "$.items[0].itemId").longValue()).isEqualTo(milkId);
        assertThat(JsonPath.<String>read(scope, "$.items[0].productRef")).isEqualTo("A-200");
        assertThat(JsonPath.<Object>read(scope, "$.items[0].optionId")).isNull();
        assertThat(JsonPath.<Object>read(scope, "$.items[0].optionName")).isNull();
        assertThat(JsonPath.<String>read(scope, "$.items[0].sellerName")).isEqualTo("가나다 식자재");
        assertThat(JsonPath.<Number>read(scope, "$.items[0].qty").intValue()).isEqualTo(90);
        assertThat(JsonPath.<String>read(scope, "$.items[0].deliverBy")).isEqualTo(hanbitArrival.toString());

        Map<String, Object> order = jdbc.queryForMap("SELECT approval_id, workflow_key, payment_status, ordered_at FROM purchase_order WHERE purchase_order_id = ?", orderId);
        assertThat(((Number) order.get("approval_id")).longValue()).isEqualTo(approvalId);
        assertThat(order.get("workflow_key")).isEqualTo(workflowKey(milkId));
        assertThat(order.get("payment_status")).isEqualTo("PENDING");
        assertThat(order.get("ordered_at")).isNull();                       // 아직 보내지 않았다 (P5)
        assertThat(jdbc.queryForObject("SELECT purchase_unit FROM purchase_order_item WHERE purchase_order_id = ?", String.class, orderId)).isEqualTo("팩");
        String request = jdbc.queryForObject("SELECT request_body::text FROM execution WHERE purchase_order_id = ?", String.class, orderId);
        assertThat(JsonPath.<String>read(request, "$.items[0].sku")).isEqualTo("A-200");
        assertThat(JsonPath.<Number>read(request, "$.maxTotalAmount").intValue()).isEqualTo(237000);

        // 같은 결정을 다시: 200 + 처음 결과, 발주는 하나 (후보 번호는 보지 않는다)
        decide(suggestion, "APPROVED", null, "C1").andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalId").value(approvalId))
                .andExpect(jsonPath("$.purchaseOrder.id").value(orderId));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM purchase_order WHERE store_id = ?", Integer.class, storeId)).isEqualTo(1);

        // 승인 발주는 입고 예정에 들어간다 (다시 추천받아도 같은 양이 또 나오지 않게)
        user(get("/api/stores/" + storeId + "/purchase-orders/needs")).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.itemId == " + milkId + ")].incomingQty").value(90000.0));
        // 결정된 추천안은 다시 결정 · 수정할 수 없다
        decide(suggestion, "REJECTED", null, null).andExpect(status().isConflict());
    }

    @Test
    void 거래처로_등록하지_않은_제휴몰_후보를_승인하면_그_쇼핑몰_거래처를_만들고_다음엔_그_거래처를_쓴다() throws Exception {
        long milk = suggestion(milkPayload(), 1, null);

        String body = decide(milk, "APPROVED", null, "C1").andExpect(status().isCreated())
                .andExpect(jsonPath("$.supplierCreated").value(true))
                .andExpect(jsonPath("$.purchaseOrder.orderMethod").value("BROWSER"))
                .andExpect(jsonPath("$.purchaseOrder.supplierName").value("새벽곳간"))
                .andExpect(jsonPath("$.purchaseOrder.totalAmount").value(228000))
                .andReturn().getResponse().getContentAsString();
        long created = JsonPath.<Number>read(body, "$.purchaseOrder.supplierId").longValue();
        Map<String, Object> supplier = jdbc.queryForMap("SELECT source, order_channel, mall_key, lead_time_days FROM supplier WHERE supplier_id = ?", created);
        assertThat(supplier.get("source")).isEqualTo("DISCOVERED");
        assertThat(supplier.get("order_channel")).isEqualTo("BROWSER");
        assertThat(supplier.get("mall_key")).isEqualTo("saebyeok");
        assertThat(supplier.get("lead_time_days")).isNull();
        long approvalId = JsonPath.<Number>read(body, "$.approvalId").longValue();
        String scope = jdbc.queryForObject("SELECT approved_scope::text FROM approval WHERE approval_id = ?", String.class, approvalId);
        assertThat(JsonPath.<Number>read(scope, "$.supplierId").longValue()).isEqualTo(created);
        assertThat(JsonPath.<String>read(scope, "$.mallKey")).isEqualTo("saebyeok");
        // 주문서 명령의 optionName 재료 (#408)
        assertThat(JsonPath.<String>read(scope, "$.items[0].optionName")).isEqualTo("기본");

        // 다른 품목의 같은 제휴몰 후보: 이미 만든 거래처를 쓴다
        long bean = suggestion(beanPayload(), 1, null);
        decide(bean, "APPROVED", null, "C1").andExpect(status().isCreated())
                .andExpect(jsonPath("$.supplierCreated").value(false))
                .andExpect(jsonPath("$.purchaseOrder.supplierId").value(created));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM supplier WHERE store_id = ? AND mall_key = 'saebyeok'", Integer.class, storeId)).isEqualTo(1);
    }

    @Test
    void 승인은_후보를_골라야_하고_추천안에_없는_후보면_400() throws Exception {
        long suggestion = suggestion(milkPayload(), 1, null);
        decide(suggestion, "APPROVED", null, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("후보")));
        decide(suggestion, "APPROVED", null, "C9").andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM approval WHERE suggestion_id = ?", Integer.class, suggestion)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM supplier WHERE store_id = ?", Integer.class, storeId)).isEqualTo(1);
    }

    @Test
    void 보류는_다시_결정할_수_있고_반려는_발주를_만들지_않는다() throws Exception {
        long suggestion = suggestion(milkPayload(), 1, null);

        decide(suggestion, "ON_HOLD", "다음 주에 다시", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.suggestionStatus").value("ON_HOLD"))
                .andExpect(jsonPath("$.reason").value("다음 주에 다시"))
                .andExpect(jsonPath("$.purchaseOrder").isEmpty());
        decide(suggestion, "REJECTED", "  ", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.suggestionStatus").value("REJECTED"))
                .andExpect(jsonPath("$.reason").isEmpty())
                .andExpect(jsonPath("$.purchaseOrder").isEmpty());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM purchase_order WHERE store_id = ?", Integer.class, storeId)).isZero();
    }

    @Test
    void 후보_거래처가_단골_가게로_바뀌었거나_품목이_사용_중지거나_예전_모양이면_승인하지_않는다() throws Exception {
        long suggestion = suggestion(milkPayload(), 1, null);
        jdbc.update("UPDATE supplier SET order_channel = 'MANUAL' WHERE supplier_id = ?", hanbitId);
        decide(suggestion, "APPROVED", null, "C2").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
        jdbc.update("UPDATE supplier SET order_channel = 'API' WHERE supplier_id = ?", hanbitId);

        jdbc.update("UPDATE item SET is_active = false WHERE item_id = ?", milkId);
        decide(suggestion, "APPROVED", null, "C1").andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("우유")));
        jdbc.update("UPDATE item SET is_active = true WHERE item_id = ?", milkId);
        // 실패한 승인은 아무것도 남기지 않는다 (같은 트랜잭션: 그사이 만든 제휴몰 거래처도 되돌린다)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM approval WHERE suggestion_id = ?", Integer.class, suggestion)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM suggestion WHERE suggestion_id = ?", String.class, suggestion)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM supplier WHERE store_id = ? AND mall_key IS NOT NULL", Integer.class, storeId)).isZero();

        // 거래처 단위였던 예전 모양
        long old = suggestion(Map.of("supplierId", hanbitId, "items", List.of(Map.of("itemId", milkId, "qty", 88)), "totalAmount", 1), 1,
                "po-" + storeId + "-old");
        decide(old, "APPROVED", null, "C1").andExpect(status().isConflict());

        // 다른 매장 사장님
        Long other = memberRepository.save(Member.create("o" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        mvc.perform(post(base + suggestion + "/decisions").with(jwt().jwt(j -> j.subject(String.valueOf(other))))
                .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVED\",\"candidateId\":\"C1\"}")).andExpect(status().isForbidden());
    }

    @Test
    void 도착_예정일이_지난_후보는_승인하지_않고_오늘_도착은_승인한다() throws Exception {
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
        Map<String, Object> payload = milkPayload();
        candidates(payload).get(1).put("expectedArrival", today.minusDays(1).toString());   // 월요일에 만든 "화요일 도착"을 수요일에 승인
        long suggestion = suggestion(payload, 1, null);

        decide(suggestion, "APPROVED", null, "C2").andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("도착 예정일")));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM approval WHERE suggestion_id = ?", Integer.class, suggestion)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM purchase_order WHERE store_id = ?", Integer.class, storeId)).isZero();
        decide(suggestion, "REJECTED", null, null).andExpect(status().isCreated());   // 보류 · 반려는 막지 않는다

        candidates(payload).get(1).put("expectedArrival", today.toString());
        long todayArrival = suggestion(payload, 1, "purchase:store:" + storeId + ":item:" + milkId + ":today");
        decide(todayArrival, "APPROVED", null, "C2").andExpect(status().isCreated());
    }

    // ---- 수정 ----

    @Test
    void 후보를_빼고_수량을_바꾸면_금액을_다시_계산한_새_버전이고_그_버전을_승인하면_그대로_발주된다() throws Exception {
        long v1 = suggestion(milkPayload(), 1, null);

        String body = edit(v1, "{\"candidates\":[{\"candidateId\":\"C2\",\"qty\":80}],\"reason\":\"STOCK_SITUATION\",\"reasonText\":\"주말 행사 취소\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.changeSource").value("OWNER_EDITED"))
                .andExpect(jsonPath("$.changeReason").value("STOCK_SITUATION: 주말 행사 취소"))
                .andExpect(jsonPath("$.title").value("우유 발주"))
                .andExpect(jsonPath("$.payload.itemId").value(milkId))
                .andExpect(jsonPath("$.payload.candidates.length()").value(1))
                .andExpect(jsonPath("$.payload.candidates[0].candidateId").value("C2"))
                .andExpect(jsonPath("$.payload.candidates[0].qty").value(80))
                .andExpect(jsonPath("$.payload.candidates[0].lineAmount").value(208000))
                .andExpect(jsonPath("$.payload.candidates[0].totalAmount").value(211000))   // 80 × 2,600 + 배송 3,000
                .andExpect(jsonPath("$.evidence.ownerEdit.removedCandidateIds[0]").value("C1"))
                .andExpect(jsonPath("$.evidence.ownerEdit.changed[0].fromQty").value(90))
                .andExpect(jsonPath("$.evidence.need").exists())                             // AI 근거는 그대로
                .andReturn().getResponse().getContentAsString();
        long v2 = JsonPath.<Number>read(body, "$.suggestionId").longValue();
        assertThat(jdbc.queryForObject("SELECT status FROM suggestion WHERE suggestion_id = ?", String.class, v1)).isEqualTo("SUPERSEDED");

        decide(v1, "APPROVED", null, "C2").andExpect(status().isConflict());            // 옛 버전
        decide(v2, "APPROVED", null, "C2").andExpect(status().isCreated())
                .andExpect(jsonPath("$.purchaseOrder.lines.length()").value(1))
                .andExpect(jsonPath("$.purchaseOrder.totalAmount").value(211000));
        edit(v2, "{\"candidates\":[{\"candidateId\":\"C2\",\"qty\":70}],\"reason\":\"OTHER\",\"reasonText\":\"x\"}")
                .andExpect(status().isConflict());                                        // 승인된 추천안
    }

    @Test
    void 수량을_바꿔_총액_순서가_바뀌면_후보를_다시_정렬한다() throws Exception {
        long v1 = suggestion(milkPayload(), 1, null);
        edit(v1, "{\"candidates\":[{\"candidateId\":\"C1\",\"qty\":20},{\"candidateId\":\"C2\",\"qty\":90}],\"reason\":\"STOCK_SITUATION\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.payload.candidates[0].candidateId").value("C2"))          // 237,000
                .andExpect(jsonPath("$.payload.candidates[1].candidateId").value("C1"))          // 20 × 25,000 + 3,000 = 503,000
                .andExpect(jsonPath("$.payload.candidates[1].totalAmount").value(503000));
    }

    @Test
    void 수정_요청이_추천안과_맞지_않으면_400() throws Exception {
        long v1 = suggestion(milkPayload(), 1, null);
        edit(v1, "{\"candidates\":[{\"candidateId\":\"C9\",\"qty\":1}],\"reason\":\"SUPPLIER\"}").andExpect(status().isBadRequest());
        edit(v1, "{\"candidates\":[{\"candidateId\":\"C1\",\"qty\":9},{\"candidateId\":\"C2\",\"qty\":90}],\"reason\":\"SUPPLIER\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("바뀐 것이 없어요"));
        edit(v1, "{\"candidates\":[{\"candidateId\":\"C1\",\"qty\":1},{\"candidateId\":\"C1\",\"qty\":2}],\"reason\":\"SUPPLIER\"}")
                .andExpect(status().isBadRequest());
        edit(v1, "{\"candidates\":[{\"candidateId\":\"C1\",\"qty\":1}],\"reason\":\"OTHER\"}").andExpect(status().isBadRequest());
        edit(v1, "{\"candidates\":[{\"candidateId\":\"C1\",\"qty\":0}],\"reason\":\"SUPPLIER\"}").andExpect(status().isBadRequest());
        edit(v1, "{\"candidates\":[],\"reason\":\"SUPPLIER\"}").andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM suggestion WHERE workflow_key = ?", Integer.class, workflowKey(milkId))).isEqualTo(1);
    }

    // ---- 재생성 ----

    @Test
    void 재생성은_그_품목과_주_거래처로_같은_업무_키의_작업을_시작하고_진행_중이면_409() throws Exception {
        long v1 = suggestion(milkPayload(), 1, null);

        String body = user(post(base + v1 + "/regenerations")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobType").value("PURCHASE_SUGGEST"))
                .andReturn().getResponse().getContentAsString();
        AgentJob job = agentJobRepository.findById(JsonPath.<Number>read(body, "$.jobId").longValue()).orElseThrow();
        assertThat(job.getWorkflowKey()).isEqualTo(workflowKey(milkId));
        assertThat(((Number) job.getRequestParams().get("supplierId")).longValue()).isEqualTo(hanbitId);
        assertThat(((Number) job.getRequestParams().get("baseSuggestionId")).longValue()).isEqualTo(v1);
        assertThat(((List<?>) job.getRequestParams().get("itemIds")).stream().map(id -> ((Number) id).longValue()).toList())
                .containsExactly(milkId);
        assertThat(AI.calls.get()).isEqualTo(1);

        user(post(base + v1 + "/regenerations")).andExpect(status().isConflict());   // 진행 중
        decide(v1, "APPROVED", null, "C1").andExpect(status().isConflict());         // AI 재추천 중에는 결정하지 않는다
        assertThat(AI.calls.get()).isEqualTo(1);
    }

    @Test
    void 거래처가_단골_가게로_바뀌었거나_주_거래처가_바뀌면_재생성을_시작하지_않고_409() throws Exception {
        long v1 = suggestion(milkPayload(), 1, null);
        jdbc.update("UPDATE supplier SET order_channel = 'MANUAL' WHERE supplier_id = ?", hanbitId);
        user(post(base + v1 + "/regenerations")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("단골 가게")));
        jdbc.update("UPDATE supplier SET order_channel = 'API' WHERE supplier_id = ?", hanbitId);

        jdbc.update("UPDATE item SET default_supplier_id = NULL WHERE item_id = ?", milkId);   // 주 거래처 변경
        user(post(base + v1 + "/regenerations")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("주 거래처")));
        assertThat(AI.calls.get()).isZero();
        assertThat(agentJobRepository.findAll().stream().filter(j -> storeId.equals(j.getStoreId())).count()).isZero();
    }

    @Test
    void 끝난_추천_흐름이나_다른_유형은_재생성하지_않는다() throws Exception {
        long old = suggestion(milkPayload(), 1, "purchase:store:" + storeId + ":item:" + milkId + ":12345");
        user(post(base + old + "/regenerations")).andExpect(status().isConflict());
        long coupon = suggestionRepository.saveAndFlush(Suggestion.createByAi(storeId, "coupon:x:" + UUID.randomUUID(), 1, null,
                SuggestionType.COUPON, 50, "쿠폰", null, Map.of(), Map.of(), Map.of(), LocalDate.now(), null)).getId();
        user(post(base + coupon + "/regenerations")).andExpect(status().isNotFound());
        assertThat(AI.calls.get()).isZero();
    }

    // ---- 도우미 ----

    private String workflowKey(Long itemId) {
        return "purchase:store:" + storeId + ":item:" + itemId + ":0";
    }

    /** 발주 제안 저장이 남기는 payload 모양 (contracts/purchase-suggest/suggestion.request.json + 후보 번호). 지정 상품 A-200 품절 → 대안 2개 */
    private Map<String, Object> milkPayload() {
        List<Map<String, Object>> candidates = new ArrayList<>();
        candidates.add(candidate("C1", null, "saebyeok", "B-3101", "냉장 우유 1L x 10개", "OPT-B", "새벽곳간", 9, "10000", 25000, mallArrival, 225000, 228000));
        candidates.add(candidate("C2", hanbitId, null, "A-200", "우유 1L", null, "가나다 식자재", 90, "1000", 2600, hanbitArrival, 234000, 237000));
        return payload(milkId, candidates);
    }

    /** 원두: 새벽곳간 후보 하나 */
    private Map<String, Object> beanPayload() {
        List<Map<String, Object>> candidates = new ArrayList<>();
        candidates.add(candidate("C1", null, "saebyeok", "B-5001", "원두 1kg", "OPT-A", "새벽곳간", 10, "1000", 20000, mallArrival, 200000, 203000));
        return payload(beanId, candidates);
    }

    private Map<String, Object> payload(Long itemId, List<Map<String, Object>> candidates) {
        Map<String, Object> designated = new LinkedHashMap<>();
        designated.put("supplierId", hanbitId);
        designated.put("productRef", "A-900");
        designated.put("outcome", "OUT_OF_STOCK");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("itemId", itemId);
        payload.put("designated", designated);
        payload.put("candidates", candidates);
        return payload;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> candidates(Map<String, Object> payload) {
        return (List<Map<String, Object>>) payload.get("candidates");
    }

    private static Map<String, Object> candidate(String id, Long supplierId, String mallKey, String ref, String name, String option, String seller,
                                                 int qty, String units, long price, LocalDate arrival, long lineAmount, long totalAmount) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("candidateId", id);
        c.put("supplierId", supplierId);
        c.put("mallKey", mallKey);
        c.put("productRef", ref);
        c.put("productName", name);
        c.put("optionId", option);
        c.put("optionName", option == null ? null : "기본");
        c.put("sellerName", seller);
        c.put("qty", qty);
        c.put("unitsPerOrder", units);
        c.put("unitPrice", price);
        c.put("shippingFee", 3000);
        c.put("expectedArrival", arrival.toString());
        c.put("checkedAt", java.time.OffsetDateTime.now(java.time.ZoneId.of("Asia/Seoul")).toString());   // 오늘 확인 (승인 때 도착 기한을 미루지 않게)
        c.put("alternative", Map.of("reason", "OUT_OF_STOCK", "designatedProductRef", "A-900"));
        c.put("lineAmount", String.valueOf(lineAmount));
        c.put("totalAmount", String.valueOf(totalAmount));
        return c;
    }

    private long suggestion(Map<String, Object> payload, int version, String workflowKey) {
        Long itemId = payload.get("itemId") instanceof Number n ? n.longValue() : milkId;
        Map<String, Object> evidence = Map.of("need", Map.of("itemId", itemId), "dropped", List.of());
        return suggestionRepository.saveAndFlush(Suggestion.createByAi(storeId, workflowKey == null ? workflowKey(itemId) : workflowKey, version, null,
                SuggestionType.PURCHASE, 50, itemId.equals(milkId) ? "우유 발주" : "원두 발주", null, payload, evidence, Map.of(), LocalDate.now(), null)).getId();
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

    private ResultActions decide(long suggestionId, String decision, String reason, String candidateId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("decision", decision);
        body.put("reason", reason);
        body.put("candidateId", candidateId);
        return user(post(base + suggestionId + "/decisions").contentType(MediaType.APPLICATION_JSON)
                .content(new tools.jackson.databind.json.JsonMapper().writeValueAsString(body)));
    }

    private ResultActions edit(long suggestionId, String body) throws Exception {
        return user(post(base + suggestionId + "/edits").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions user(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }
}
