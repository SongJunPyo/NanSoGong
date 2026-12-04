package com.nansogong;

import com.jayway.jsonpath.JsonPath;
import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryPurchaseConfig;
import com.nansogong.model.InventoryStockCount;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.Store;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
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
 * AI 발주 제안 Spring 쪽 흐름 (#305). Python 은 가짜 AI 서비스(FakeAiService), 쇼핑몰 · 거래처 서버는 가짜(FakeMall)라 실제 모델 · 외부 호출은 없다.
 * 시작 → (Python 대신) 맥락 → 상품 확인 → 계획 검증 → 제안 저장 → 사장님 조회.
 *
 * 매장 품목 (초기 재고만 있고 사용 기록 없음 → 추정 재고 = 초기 재고)
 * - 우유 (ML): 20,000 · 기준 30,000 · 목표 116,000 → 필요 96,000. 주 거래처 쿠팡(BROWSER), 지정 상품 P-1002 (1L × 10개 = 10,000ml, 26,000원)
 * - 원두 (G): 2,500 · 기준 5,000 · 목표 12,000 → 필요 9,500. 주 거래처 한빛커피유통(API), 지정 상품 A-100 (1kg, 21,000원 + 배송 3,000원)
 * - 컵 (EA): 단골 가게(MANUAL) / 시럽 (ML): 주 거래처 없음 / 설탕 (G): 재고 넉넉 (필요 0, 쿠팡)
 */
@SpringBootTest(properties = {"app.internal.token=" + PurchaseSuggestFlowTest.INTERNAL, "app.inventory.deduct-job-enabled=false"})
@Import(TestcontainersConfig.class)
class PurchaseSuggestFlowTest {

    static final String INTERNAL = "purchase-suggest-internal-token";
    private static final FakeAiService AI = new FakeAiService();
    private static final FakeMall MALL = new FakeMall();
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Seoul"));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.ai-service.base-url", AI::baseUrl);
        registry.add("app.ai-service.token", () -> "purchase-ai-token");
        registry.add("app.external.shop-base-url", () -> MALL.baseUrl() + "/shop/v1");
        registry.add("app.external.supplier-base-url", () -> MALL.baseUrl() + "/supplier/v1");
    }

    @AfterAll
    static void stop() {
        AI.stop();
        MALL.stop();
    }

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired InventoryStockCountRepository inventoryStockCountRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired AgentJobRepository agentJobRepository;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId, coupangId, hanbitId, daonId, milkId, beanId, cupId, syrupId, sugarId;
    String start;
    final Instant t0 = Instant.now().minus(Duration.ofDays(3)).truncatedTo(ChronoUnit.HOURS);

    @BeforeEach
    void setUp() {
        AI.reset();
        MALL.reset();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("p" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d5".formatted(memberId), "발주카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        coupangId = supplier("쿠팡", PurchaseOrderChannel.BROWSER);
        hanbitId = supplier("한빛커피유통", PurchaseOrderChannel.API);
        daonId = supplier("다온베이커리포장", PurchaseOrderChannel.MANUAL);
        milkId = item("우유", ItemUnit.ML, "1000", "30000", "116000", "20000", coupangId,
                new InventoryPurchaseConfig("P-1002", null, "OPT-DEFAULT", null, new BigDecimal("3"), new BigDecimal("0.1"),
                        new InventoryPurchaseConfig.Substitutes(null, List.of("1L"), List.of(InventoryPurchaseConfig.StorageType.REFRIGERATED))));
        beanId = item("원두", ItemUnit.G, "1000", "5000", "12000", "2500", hanbitId,
                new InventoryPurchaseConfig("A-100", null, null, null, new BigDecimal("26"), null, null));
        cupId = item("컵", ItemUnit.EA, "1000", "500", "3000", "100", daonId, null);
        syrupId = item("시럽", ItemUnit.ML, "750", "1000", "3000", "500", null, null);
        sugarId = item("설탕", ItemUnit.G, "1000", "1000", "3000", "5000", coupangId, null);
        start = "/api/stores/" + storeId + "/purchase-orders/suggestion-jobs";

        MALL.on("/shop/v1/products/P-1002", 200, """
                {"productId":"P-1002","name":"우유 1L x 10개","sellerName":"가나다 유업","options":[{"optionId":"OPT-DEFAULT","optionName":"기본"}],
                 "packQty":10000,"packUnit":"ml","price":26000,"shippingFee":0,"expectedDeliveryDate":"%s","inStock":true}""".formatted(TODAY.plusDays(1)));
        MALL.on("/supplier/v1/products", 200, """
                {"supplierId":"SUP-A","supplierName":"가나다 식자재","products":[
                  {"sku":"A-100","name":"원두 (브라질 산토스)","category":"원재료","unit":"g","packSize":1000,"unitPrice":21000,
                   "minOrderPacks":1,"leadTimeDays":2,"shippingFee":3000,"inStock":true},
                  {"sku":"A-300","name":"바닐라 시럽 750ml","category":"원재료","unit":"ml","packSize":750,"unitPrice":12000,
                   "minOrderPacks":1,"leadTimeDays":3,"shippingFee":3000,"inStock":false}]}""");
    }

    // ---- 시작 ----

    @Test
    void 거래처마다_작업을_시작하고_단골_가게_주_거래처_없음은_건너뛴다() throws Exception {
        String body = user(post(start)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobs.length()").value(2))
                .andExpect(jsonPath("$.jobs[0].supplierId").value(coupangId))
                .andExpect(jsonPath("$.jobs[0].supplierName").value("쿠팡"))
                .andExpect(jsonPath("$.jobs[0].created").value(true))
                .andExpect(jsonPath("$.jobs[0].job.jobType").value("PURCHASE_SUGGEST"))
                .andExpect(jsonPath("$.jobs[1].supplierId").value(hanbitId))
                .andExpect(jsonPath("$.skipped.length()").value(2))
                .andExpect(jsonPath("$.skipped[?(@.itemId == " + cupId + ")].reason").value("MANUAL_SUPPLIER"))
                .andExpect(jsonPath("$.skipped[?(@.itemId == " + syrupId + ")].reason").value("NO_SUPPLIER"))
                .andReturn().getResponse().getContentAsString();
        assertThat(AI.calls.get()).isEqualTo(2);
        assertThat(AI.bodies.get(0)).contains("\"input\":{}");

        AgentJob coupangJob = agentJobRepository.findById(jobIdAt(body, 0)).orElseThrow();
        assertThat(coupangJob.getWorkflowKey()).isEqualTo("purchase:store:" + storeId + ":supplier:" + coupangId + ":0");
        assertThat(((Number) coupangJob.getRequestParams().get("supplierId")).longValue()).isEqualTo(coupangId);
        assertThat(((List<?>) coupangJob.getRequestParams().get("itemIds")).stream().map(id -> ((Number) id).longValue()).toList())
                .containsExactly(milkId);

        // 다시 누르면 진행 중인 작업을 그대로 (200, 새 작업 없음)
        user(post(start)).andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[0].created").value(false))
                .andExpect(jsonPath("$.jobs[0].job.jobId").value(coupangJob.getId()));
        assertThat(AI.calls.get()).isEqualTo(2);
    }

    @Test
    void 고른_품목만_시작하고_필요량이_없으면_작업_없이_사유를_준다() throws Exception {
        user(post(start).contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[" + sugarId + "]}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs.length()").value(0))
                .andExpect(jsonPath("$.skipped[0].itemId").value(sugarId))
                .andExpect(jsonPath("$.skipped[0].reason").value("NO_NEED"));
        assertThat(AI.calls.get()).isZero();

        user(post(start).contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[" + milkId + "]}")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobs.length()").value(1))
                .andExpect(jsonPath("$.jobs[0].supplierId").value(coupangId));

        user(post(start).contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[999999999]}")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        Long other = memberRepository.save(Member.create("o" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        mvc.perform(post(start).with(jwt().jwt(j -> j.subject(String.valueOf(other))))).andExpect(status().isForbidden());
    }

    @Test
    void 같은_거래처_작업이_진행_중이면_그_작업에_없는_품목은_JOB_IN_PROGRESS_로_알린다() throws Exception {
        Long creamId = item("생크림", ItemUnit.ML, "1000", "3000", "10000", "1000", coupangId, null);
        long job = startFor(milkId);

        // 진행 중인 쿠팡 작업(우유)을 돌려주고, 새로 고른 생크림은 빠졌다고 알린다 (새 작업 없음)
        user(post(start).contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[" + milkId + "," + creamId + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs.length()").value(1))
                .andExpect(jsonPath("$.jobs[0].created").value(false))
                .andExpect(jsonPath("$.jobs[0].job.jobId").value(job))
                .andExpect(jsonPath("$.skipped.length()").value(1))
                .andExpect(jsonPath("$.skipped[0].itemId").value(creamId))
                .andExpect(jsonPath("$.skipped[0].reason").value("JOB_IN_PROGRESS"));
        assertThat(AI.calls.get()).isEqualTo(1);

        // 작업에 있는 품목만 다시 고르면 건너뛴 품목이 없다
        user(post(start).contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[" + milkId + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skipped.length()").value(0));

        // 작업이 끝나면(여기서는 실패) 같은 업무 키로 두 품목을 새로 시작한다
        jdbc.update("UPDATE ai_job SET status = 'FAILED', error_code = 'TEST', finished_at = now() WHERE ai_job_id = ?", job);
        long next = startFor(milkId, creamId);
        assertThat(((List<?>) agentJobRepository.findById(next).orElseThrow().getRequestParams().get("itemIds")).stream()
                .map(id -> ((Number) id).longValue()).toList()).containsExactlyInAnyOrder(milkId, creamId);
    }

    // ---- 쇼핑몰 거래처 전체 흐름 ----

    @Test
    void 맥락_상품_확인_검증_저장까지_이어지고_결정되면_그_거래처만_새_업무_키() throws Exception {
        long job = startFor(milkId);

        internal(get("/internal/ai-jobs/" + job + "/purchase-context")).andExpect(status().isOk())
                .andExpect(jsonPath("$.baseDate").value(TODAY.toString()))
                .andExpect(jsonPath("$.supplier.supplierId").value(coupangId))
                .andExpect(jsonPath("$.supplier.orderChannel").value("BROWSER"))
                .andExpect(jsonPath("$.supplier.contact").doesNotExist())          // 연락처는 AI 에 주지 않는다
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].itemId").value(milkId))
                .andExpect(jsonPath("$.items[0].needQty").value(96000))
                .andExpect(jsonPath("$.items[0].neededBy").isEmpty())
                .andExpect(jsonPath("$.items[0].purchaseConfig.productRef").value("P-1002"));

        String checkedAt = lookup(job, "P-1002").andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.type").value("LOOKUP_PRODUCT"))
                .andExpect(jsonPath("$.storeId").value(storeId))
                .andExpect(jsonPath("$.data.price").value(26000))
                .andReturn().getResponse().getContentAsString();
        checkedAt = JsonPath.read(checkedAt, "$.finishedAt");

        // 수량이 모자라면 issues (AI 가 고칠 수 있게 200)
        validate(job, plan(9, checkedAt)).andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.issues[0].code").value("QTY_MISMATCH"));
        validate(job, plan(10, checkedAt)).andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.calculated.items[0].lineAmount").value(260000))
                .andExpect(jsonPath("$.calculated.items[0].pricePerUnit").value(2.6))
                .andExpect(jsonPath("$.calculated.totalAmount").value(260000));
        // 형식 오류는 400
        internal(post("/internal/ai-jobs/" + job + "/purchase-plans/validate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"supplierId\":" + coupangId + ",\"items\":[]}")).andExpect(status().isBadRequest());

        // 저장: 서버 계산과 다른 총액 · 검증 실패 계획은 400, 통과한 계획만 PENDING
        save(job, payload(10, checkedAt, "260000", "259000")).andExpect(status().isBadRequest());
        save(job, payload(9, checkedAt, "234000", "234000")).andExpect(status().isBadRequest());
        long suggestion = JsonPath.<Number>read(save(job, payload(10, checkedAt, "260000", "260000")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.suggestionId").longValue();
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + suggestion)).andExpect(status().isOk())
                .andExpect(jsonPath("$.suggestionType").value("PURCHASE"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.payload.totalAmount").value("260000"))
                .andExpect(jsonPath("$.payload.items[0].productRef").value("P-1002"));
        finish(job);

        // 승인되면(P4 전이라 DB 로 표시) 그 거래처의 다음 추천은 새 업무 키, 다른 거래처는 그대로
        jdbc.update("UPDATE suggestion SET status = 'APPROVED' WHERE suggestion_id = ?", suggestion);
        long next = startFor(milkId);
        assertThat(workflowKey(next)).isEqualTo("purchase:store:" + storeId + ":supplier:" + coupangId + ":" + suggestion);
        assertThat(workflowKey(startFor(beanId))).isEqualTo("purchase:store:" + storeId + ":supplier:" + hanbitId + ":0");
    }

    @Test
    void 재생성_작업이_저장한_추천안은_기준_추천안을_부모로_한_REGENERATE_REQUESTED_새_버전이다() throws Exception {
        long job = startFor(milkId);
        String checkedAt = JsonPath.read(lookup(job, "P-1002").andReturn().getResponse().getContentAsString(), "$.finishedAt");
        long v1 = JsonPath.<Number>read(save(job, payload(10, checkedAt, "260000", "260000")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.suggestionId").longValue();
        finish(job);

        // #400 재생성: 같은 업무 키 · 같은 거래처 품목으로 새 작업
        String started = user(post("/api/stores/" + storeId + "/purchase-orders/suggestions/" + v1 + "/regenerations"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        long job2 = JsonPath.<Number>read(started, "$.jobId").longValue();
        assertThat(workflowKey(job2)).isEqualTo(workflowKey(job));
        internal(get("/internal/ai-jobs/" + job2 + "/purchase-context")).andExpect(status().isOk())   // request_params 에 baseSuggestionId 가 더 있어도 맥락은 같다
                .andExpect(jsonPath("$.items[0].itemId").value(milkId));
        String checkedAt2 = JsonPath.read(lookup(job2, "P-1002").andReturn().getResponse().getContentAsString(), "$.finishedAt");
        long v2 = JsonPath.<Number>read(save(job2, payload(10, checkedAt2, "260000", "260000")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.suggestionId").longValue();

        user(get("/api/stores/" + storeId + "/agent/suggestions/" + v2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.parentSuggestionId").value(v1))
                .andExpect(jsonPath("$.changeSource").value("REGENERATE_REQUESTED"));
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + v1)).andExpect(jsonPath("$.status").value("SUPERSEDED"));
    }

    // ---- 상품 확인 결과 모양 ----

    @Test
    void 쇼핑몰_응답을_실행기_결과로_바꾼다_품절은_성공_로그인_필요와_조회_오류는_구분한다() throws Exception {
        long job = startFor(milkId);

        lookup(job, "P-404").andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.errorCode").value("PRODUCT_NOT_FOUND"))
                .andExpect(jsonPath("$.data").isEmpty());
        MALL.on("/shop/v1/products/P-1002", 401, "{\"code\":\"SESSION_EXPIRED\",\"message\":\"만료\"}");
        lookup(job, "P-1002").andExpect(jsonPath("$.status").value("NEEDS_AUTH")).andExpect(jsonPath("$.errorCode").value("SESSION_EXPIRED"));
        MALL.on("/shop/v1/products/P-1002", 503, "{\"code\":\"LOOKUP_ERROR\",\"message\":\"오류\"}");
        lookup(job, "P-1002").andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.errorCode").value("LOOKUP_ERROR"));
        // 요청과 다른 상품을 돌려주면 그 상품 결과로 남기지 않는다 (조회 오류)
        MALL.on("/shop/v1/products/P-1002", 200, """
                {"productId":"P-9999","name":"다른 우유","sellerName":"가나다 유업","options":[{"optionId":"OPT-DEFAULT","optionName":"기본"}],
                 "packQty":10000,"packUnit":"ml","price":1000,"shippingFee":0,"expectedDeliveryDate":"%s","inStock":true}""".formatted(TODAY.plusDays(1)));
        lookup(job, "P-1002").andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.errorCode").value("LOOKUP_ERROR"))
                .andExpect(jsonPath("$.data").isEmpty());
        MALL.on("/shop/v1/products/P-1002", 200, """
                {"productId":"P-1002","name":"우유 1L x 10개","sellerName":"가나다 유업","options":[{"optionId":"OPT-DEFAULT","optionName":"기본"}],
                 "packQty":10000,"packUnit":"ml","price":26000,"shippingFee":0,"expectedDeliveryDate":null,"inStock":false}""");
        lookup(job, "P-1002").andExpect(jsonPath("$.status").value("SUCCEEDED")).andExpect(jsonPath("$.data.inStock").value(false));

        // 검색: 쇼핑몰 응답 그대로 (검색어는 요청 값)
        MALL.on("/shop/v1/products", 200, """
                {"keyword":"x","products":[{"productId":"P-3001","name":"냉장 우유 1L x 10개","sellerName":"마바사 유업","price":27000,"shippingFee":0,"inStock":true}]}""");
        search(job, "우유 1L").andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.keyword").value("우유 1L"))
                .andExpect(jsonPath("$.data.products[0].productId").value("P-3001"));
        assertThat(MALL.requests).anyMatch(r -> r.startsWith("/shop/v1/products?keyword="));

        // 품절이 확인된 지정 상품 대신 같은 쇼핑몰의 대안 → 통과
        MALL.on("/shop/v1/products/P-3001", 200, """
                {"productId":"P-3001","name":"냉장 우유 1L x 10개","sellerName":"마바사 유업","options":[{"optionId":"OPT-A","optionName":"기본"}],
                 "packQty":10,"packUnit":"L","price":27000,"shippingFee":0,"expectedDeliveryDate":"%s","inStock":true}""".formatted(TODAY.plusDays(2)));
        String checkedAt = JsonPath.read(lookup(job, "P-3001").andReturn().getResponse().getContentAsString(), "$.finishedAt");
        validate(job, """
                {"supplierId": %d, "items": [{"itemId": %d, "productRef": "P-3001", "productName": "냉장 우유 1L x 10개", "optionId": "OPT-A",
                  "sellerName": "마바사 유업", "qty": 10, "unitsPerOrder": "10000", "unitPrice": 27000, "shippingFee": 0,
                  "expectedArrival": "%s", "checkedAt": "%s", "alternative": {"reason": "OUT_OF_STOCK", "designatedProductRef": "P-1002"}}]}"""
                .formatted(coupangId, milkId, TODAY.plusDays(2), checkedAt))
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.calculated.totalAmount").value(270000));
    }

    @Test
    void 연동_거래처는_상품_목록에서_찾아_옵션_없는_상품으로_준다() throws Exception {
        long job = startFor(beanId);

        String result = lookup(job, "A-100").andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.productId").value("A-100"))
                .andExpect(jsonPath("$.data.sellerName").value("가나다 식자재"))
                .andExpect(jsonPath("$.data.options.length()").value(0))
                .andExpect(jsonPath("$.data.packQty").value(1000))
                .andExpect(jsonPath("$.data.packUnit").value("g"))
                .andExpect(jsonPath("$.data.expectedDeliveryDate").value(TODAY.plusDays(2).toString()))
                .andReturn().getResponse().getContentAsString();
        lookup(job, "A-999").andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.errorCode").value("PRODUCT_NOT_FOUND"));
        search(job, "브라질 산토스").andExpect(jsonPath("$.data.products.length()").value(1))
                .andExpect(jsonPath("$.data.products[0].productId").value("A-100"));
        search(job, "우유").andExpect(jsonPath("$.status").value("SUCCEEDED")).andExpect(jsonPath("$.data.products.length()").value(0));

        // 옵션이 없는 상품은 optionId null 로 계획한다. 9,500g → 1kg × 10개, 21,000 × 10 + 배송 3,000
        validate(job, """
                {"supplierId": %d, "items": [{"itemId": %d, "productRef": "A-100", "productName": "원두 (브라질 산토스)", "optionId": null,
                  "sellerName": "가나다 식자재", "qty": 10, "unitsPerOrder": 1000, "unitPrice": 21000, "shippingFee": 3000,
                  "expectedArrival": "%s", "checkedAt": "%s", "alternative": null}]}"""
                .formatted(hanbitId, beanId, TODAY.plusDays(2), JsonPath.<String>read(result, "$.finishedAt")))
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.calculated.totalAmount").value(213000));

        MALL.on("/supplier/v1/products", 500, "{}");
        lookup(job, "A-100").andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.errorCode").value("LOOKUP_ERROR"));
    }

    // ---- 맥락 때 다시 확인 ----

    @Test
    void 거래처가_단골_가게로_바뀌거나_살_품목이_없으면_409_발주_제안_작업이_아니면_409() throws Exception {
        long job = startFor(milkId);

        jdbc.update("UPDATE supplier SET order_channel = 'MANUAL' WHERE supplier_id = ?", coupangId);
        internal(get("/internal/ai-jobs/" + job + "/purchase-context")).andExpect(status().isConflict());
        lookup(job, "P-1002").andExpect(status().isConflict());
        jdbc.update("UPDATE supplier SET order_channel = 'BROWSER' WHERE supplier_id = ?", coupangId);

        jdbc.update("UPDATE item SET default_supplier_id = ? WHERE item_id = ?", hanbitId, milkId);   // 주 거래처가 바뀜
        internal(get("/internal/ai-jobs/" + job + "/purchase-context")).andExpect(status().isConflict());

        long coupon = agentJobRepository.save(AgentJob.create(storeId, memberId, AgentJobType.COUPON_SUGGEST, "coupon:" + UUID.randomUUID(),
                Map.of(), Instant.now().plus(Duration.ofMinutes(10)))).getId();
        internal(get("/internal/ai-jobs/" + coupon + "/purchase-context")).andExpect(status().isConflict());
        mvc.perform(get("/internal/ai-jobs/" + job + "/purchase-context")).andExpect(status().isUnauthorized());   // 토큰 없음
    }

    // ---- 준비 도우미 ----

    private Long supplier(String name, PurchaseOrderChannel channel) {
        return purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.register(storeId, name, channel, "02-000-0000", 1)).getId();
    }

    private Long item(String name, ItemUnit unit, String packSize, String reorderPoint, String targetQty, String initial,
                      Long supplier, InventoryPurchaseConfig config) {
        InventoryItem item = inventoryItemRepository.save(InventoryItem.create(storeId, name, ItemType.INGREDIENT, null, unit, "팩",
                new BigDecimal(packSize)));
        item.applyPolicy(new BigDecimal(reorderPoint), new BigDecimal(targetQty), Map.of());
        item.changePurchaseSetting(supplier, config);
        Long id = inventoryItemRepository.saveAndFlush(item).getId();
        inventoryStockCountRepository.save(InventoryStockCount.initial(storeId, id, new BigDecimal(initial), t0, null));
        return id;
    }

    private long startFor(Long... itemIds) throws Exception {
        String ids = String.join(",", java.util.Arrays.stream(itemIds).map(String::valueOf).toList());
        String body = user(post(start).contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[" + ids + "]}"))
                .andReturn().getResponse().getContentAsString();
        return jobIdAt(body, 0);
    }

    private static long jobIdAt(String body, int index) {
        return JsonPath.<Number>read(body, "$.jobs[" + index + "].job.jobId").longValue();
    }

    private String workflowKey(long jobId) {
        return agentJobRepository.findById(jobId).orElseThrow().getWorkflowKey();
    }

    private String plan(int qty, String checkedAt) {
        return """
                {"supplierId": %d, "items": [{"itemId": %d, "productRef": "P-1002", "productName": "우유 1L x 10개", "optionId": "OPT-DEFAULT",
                  "sellerName": "가나다 유업", "qty": %d, "unitsPerOrder": "10000", "unitPrice": 26000, "shippingFee": 0,
                  "expectedArrival": "%s", "checkedAt": "%s", "alternative": null}]}""".formatted(coupangId, milkId, qty, TODAY.plusDays(1), checkedAt);
    }

    private String payload(int qty, String checkedAt, String lineAmount, String totalAmount) {
        return """
                {"supplierId": %d, "items": [{"itemId": %d, "productRef": "P-1002", "productName": "우유 1L x 10개", "optionId": "OPT-DEFAULT",
                  "sellerName": "가나다 유업", "qty": %d, "unitsPerOrder": "10000", "unitPrice": 26000, "shippingFee": 0,
                  "expectedArrival": "%s", "checkedAt": "%s", "alternative": null, "lineAmount": "%s"}], "totalAmount": "%s"}"""
                .formatted(coupangId, milkId, qty, TODAY.plusDays(1), checkedAt, lineAmount, totalAmount);
    }

    private ResultActions lookup(long job, String productId) throws Exception {
        return internal(post("/internal/ai-jobs/" + job + "/purchase-lookups").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"LOOKUP_PRODUCT\",\"payload\":{\"productId\":\"" + productId + "\"}}"));
    }

    private ResultActions search(long job, String keyword) throws Exception {
        return internal(post("/internal/ai-jobs/" + job + "/purchase-lookups").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"SEARCH_PRODUCTS\",\"payload\":{\"keyword\":\"" + keyword + "\"}}")).andExpect(status().isOk());
    }

    private ResultActions validate(long job, String plan) throws Exception {
        return internal(post("/internal/ai-jobs/" + job + "/purchase-plans/validate").contentType(MediaType.APPLICATION_JSON).content(plan))
                .andExpect(status().isOk());
    }

    private ResultActions save(long job, String payload) throws Exception {
        String key = workflowKey(job);
        return internal(post("/internal/ai-jobs/" + job + "/suggestions").contentType(MediaType.APPLICATION_JSON).content("""
                {"workflowKey": "%s", "suggestionType": "PURCHASE", "title": "쿠팡 발주 (우유)", "summary": null,
                 "payload": %s, "evidence": {"needs": [], "checks": []}}""".formatted(key, payload)));
    }

    private void finish(long job) throws Exception {
        internal(post("/internal/ai-jobs/" + job + "/reports").contentType(MediaType.APPLICATION_JSON)
                .content("{\"seq\":1,\"status\":\"SUCCEEDED\",\"step\":\"save\"}")).andExpect(status().isOk());
    }

    private ResultActions internal(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Internal-Token", INTERNAL));
    }

    private ResultActions user(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }
}
