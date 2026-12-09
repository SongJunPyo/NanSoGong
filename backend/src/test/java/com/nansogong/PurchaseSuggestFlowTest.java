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
 * AI 발주 제안 Spring 쪽 흐름 (#305 · #463 품목 단위). Python 은 가짜 AI 서비스(FakeAiService), 쇼핑몰 · 거래처 서버는 가짜(FakeMall)라 실제 모델 · 외부 호출은 없다.
 * 발주 신청 → (Python 대신) 맥락 → 상품 확인(주 거래처 · 제휴몰) → 계획 검증 → 제안 저장(후보 번호) → 사장님 조회.
 * 제휴몰은 application.yml 의 새벽곳간(saebyeok) · 한바구니(hanbaguni). 목업 쇼핑몰 하나가 모든 쇼핑몰 조회를 받는다.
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

    // ---- 시작 (발주 신청) ----

    @Test
    void 품목마다_작업을_시작하고_단골_가게는_AI_없이_제안을_만들고_주_거래처_없음_필요량_없음은_건너뛴다() throws Exception {
        String body = startBody(milkId, beanId, cupId, syrupId, sugarId).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.started.length()").value(3))
                .andExpect(jsonPath("$.started[0].itemId").value(milkId))
                .andExpect(jsonPath("$.started[0].itemName").value("우유"))
                .andExpect(jsonPath("$.started[0].supplierId").value(coupangId))
                .andExpect(jsonPath("$.started[0].supplierName").value("쿠팡"))
                .andExpect(jsonPath("$.started[0].created").value(true))
                .andExpect(jsonPath("$.started[0].job.jobType").value("PURCHASE_SUGGEST"))
                .andExpect(jsonPath("$.started[0].suggestionId").isEmpty())
                .andExpect(jsonPath("$.started[1].itemId").value(beanId))
                .andExpect(jsonPath("$.started[1].supplierId").value(hanbitId))
                // 단골 가게는 AI 작업 없이 바로 제안 (#423)
                .andExpect(jsonPath("$.started[2].itemId").value(cupId))
                .andExpect(jsonPath("$.started[2].created").value(true))
                .andExpect(jsonPath("$.started[2].job").isEmpty())
                .andExpect(jsonPath("$.started[2].suggestionId").isNumber())
                .andExpect(jsonPath("$.skipped.length()").value(2))
                .andExpect(jsonPath("$.skipped[?(@.itemId == " + syrupId + ")].reason").value("NO_SUPPLIER"))
                .andExpect(jsonPath("$.skipped[?(@.itemId == " + sugarId + ")].reason").value("NO_NEED"))
                .andReturn().getResponse().getContentAsString();
        assertThat(AI.calls.get()).isEqualTo(2);
        assertThat(AI.bodies.get(0)).contains("\"input\":{}");

        AgentJob milkJob = agentJobRepository.findById(jobIdAt(body, 0)).orElseThrow();
        assertThat(milkJob.getWorkflowKey()).isEqualTo("purchase:store:" + storeId + ":item:" + milkId + ":0");
        assertThat(((Number) milkJob.getRequestParams().get("supplierId")).longValue()).isEqualTo(coupangId);
        assertThat(((List<?>) milkJob.getRequestParams().get("itemIds")).stream().map(id -> ((Number) id).longValue()).toList())
                .containsExactly(milkId);

        // 다시 누르면 진행 중인 작업을 그대로 (200, 새 작업 없음)
        startBody(milkId).andExpect(status().isOk())
                .andExpect(jsonPath("$.started[0].created").value(false))
                .andExpect(jsonPath("$.started[0].job.jobId").value(milkJob.getId()));
        assertThat(AI.calls.get()).isEqualTo(2);
    }

    @Test
    void 품목이_없으면_400_없는_품목은_404_남의_매장은_403() throws Exception {
        user(post(start)).andExpect(status().isBadRequest());
        user(post(start).contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[]}")).andExpect(status().isBadRequest());
        startBody(999999999L).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        Long other = memberRepository.save(Member.create("o" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        mvc.perform(post(start).with(jwt().jwt(j -> j.subject(String.valueOf(other)))).contentType(MediaType.APPLICATION_JSON)
                .content("{\"itemIds\":[" + milkId + "]}")).andExpect(status().isForbidden());
        assertThat(AI.calls.get()).isZero();
    }

    @Test
    void 열린_추천안이_있으면_새로_만들지_않고_그_추천안을_주고_결정되면_그_품목만_새_업무_키() throws Exception {
        long job = startFor(milkId);
        String checkedAt = finishedAt(lookup(job, "P-1002"));
        long suggestion = savedId(save(job, payload(designatedCandidate(10, checkedAt, "260000", "260000"))));
        finish(job);

        // 검토 대기 중인 추천안이 있으면 작업 없이 그 추천안 (200)
        startBody(milkId).andExpect(status().isOk())
                .andExpect(jsonPath("$.started[0].created").value(false))
                .andExpect(jsonPath("$.started[0].job").isEmpty())
                .andExpect(jsonPath("$.started[0].suggestionId").value(suggestion));
        jdbc.update("UPDATE suggestion SET status = 'ON_HOLD' WHERE suggestion_id = ?", suggestion);   // 보류도 열린 추천안
        startBody(milkId).andExpect(jsonPath("$.started[0].suggestionId").value(suggestion));
        assertThat(AI.calls.get()).isEqualTo(1);

        // 결정(승인 · 반려)되면 그 품목의 다음 추천은 새 업무 키, 다른 품목은 그대로
        jdbc.update("UPDATE suggestion SET status = 'REJECTED' WHERE suggestion_id = ?", suggestion);
        assertThat(workflowKey(startFor(milkId))).isEqualTo("purchase:store:" + storeId + ":item:" + milkId + ":" + suggestion);
        assertThat(workflowKey(startFor(beanId))).isEqualTo("purchase:store:" + storeId + ":item:" + beanId + ":0");
    }

    // ---- 지정 상품 흐름 ----

    @Test
    void 맥락_상품_확인_검증_저장까지_이어지고_후보에_번호를_붙인다() throws Exception {
        long job = startFor(milkId);

        internal(get("/internal/ai-jobs/" + job + "/purchase-context")).andExpect(status().isOk())
                .andExpect(jsonPath("$.baseDate").value(TODAY.toString()))
                .andExpect(jsonPath("$.supplier.supplierId").value(coupangId))
                .andExpect(jsonPath("$.supplier.orderChannel").value("BROWSER"))
                .andExpect(jsonPath("$.supplier.contact").doesNotExist())          // 연락처는 AI 에 주지 않는다
                .andExpect(jsonPath("$.partnerMalls.length()").value(2))           // 설정의 제휴몰 (application.yml)
                .andExpect(jsonPath("$.partnerMalls[0].mallKey").value("saebyeok"))
                .andExpect(jsonPath("$.partnerMalls[0].name").value("새벽곳간"))
                .andExpect(jsonPath("$.partnerMalls[0].supplierId").isEmpty())
                .andExpect(jsonPath("$.item.itemId").value(milkId))
                .andExpect(jsonPath("$.item.needQty").value(96000))
                .andExpect(jsonPath("$.item.neededBy").isEmpty())
                .andExpect(jsonPath("$.item.purchaseConfig.productRef").value("P-1002"));

        String checkedAt = finishedAt(lookup(job, "P-1002").andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.type").value("LOOKUP_PRODUCT"))
                .andExpect(jsonPath("$.storeId").value(storeId))
                .andExpect(jsonPath("$.data.price").value(26000)));

        // 수량이 모자라면 후보 문제 (AI 가 고칠 수 있게 200)
        validate(job, plan("OK", "P-1002", designatedCandidate(9, checkedAt, null, null))).andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.issues.length()").value(0))
                .andExpect(jsonPath("$.candidates[0].valid").value(false))
                .andExpect(jsonPath("$.candidates[0].issues[0].code").value("QTY_MISMATCH"));
        validate(job, plan("OK", "P-1002", designatedCandidate(10, checkedAt, null, null))).andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.candidates[0].calculated.lineAmount").value(260000))
                .andExpect(jsonPath("$.candidates[0].calculated.pricePerUnit").value(2.6))
                .andExpect(jsonPath("$.candidates[0].calculated.totalAmount").value(260000));
        // 형식 오류는 400: 후보 없음 · 후보의 쇼핑몰을 둘 다 정함
        validateRaw(job, "{\"itemId\":" + milkId + ",\"designated\":{\"supplierId\":" + coupangId + ",\"productRef\":\"P-1002\",\"outcome\":\"OK\"},\"candidates\":[]}")
                .andExpect(status().isBadRequest());
        validateRaw(job, plan("OK", "P-1002", candidate(coupangId, "\"saebyeok\"", "P-1002", "우유 1L x 10개", "OPT-DEFAULT", "가나다 유업",
                10, "10000", 26000, 0, TODAY.plusDays(1), checkedAt, null, null, null))).andExpect(status().isBadRequest());

        // 저장: 서버 계산과 다른 총액 · 검증 실패 후보는 400, 통과한 계획만 PENDING + 후보 번호
        save(job, payload(designatedCandidate(10, checkedAt, "260000", "259000"))).andExpect(status().isBadRequest());
        save(job, payload(designatedCandidate(9, checkedAt, "234000", "234000"))).andExpect(status().isBadRequest());
        long suggestion = savedId(save(job, payload(designatedCandidate(10, checkedAt, "260000", "260000"))));
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + suggestion)).andExpect(status().isOk())
                .andExpect(jsonPath("$.suggestionType").value("PURCHASE"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.payload.itemId").value(milkId))
                .andExpect(jsonPath("$.payload.designated.outcome").value("OK"))
                .andExpect(jsonPath("$.payload.candidates.length()").value(1))
                .andExpect(jsonPath("$.payload.candidates[0].candidateId").value("C1"))
                .andExpect(jsonPath("$.payload.candidates[0].productRef").value("P-1002"))
                // 옵션 이름은 Spring 이 조회 기록에서 채운다 (주문서 명령 optionName, #408)
                .andExpect(jsonPath("$.payload.candidates[0].optionName").value("기본"))
                .andExpect(jsonPath("$.payload.candidates[0].totalAmount").value(260000))
                .andExpect(jsonPath("$.evidence.designatedCheck").doesNotExist());   // 지정 상품을 쓴 제안에는 자동 대안 근거가 없다 (#615)
    }

    // ---- 대안 흐름 (같은 쇼핑몰 · 제휴몰) ----

    @Test
    void 지정_상품이_품절이면_같은_쇼핑몰과_제휴몰_후보를_저장하고_서버_총액_순으로_번호를_붙인다() throws Exception {
        MALL.on("/shop/v1/products/P-1002", 200, """
                {"productId":"P-1002","name":"우유 1L x 10개","sellerName":"가나다 유업","options":[{"optionId":"OPT-DEFAULT","optionName":"기본"}],
                 "packQty":10000,"packUnit":"ml","price":26000,"shippingFee":0,"expectedDeliveryDate":null,"inStock":false}""");
        MALL.on("/shop/v1/products/P-3001", 200, """
                {"productId":"P-3001","name":"냉장 우유 1L x 10개","sellerName":"마바사 유업","options":[{"optionId":"OPT-A","optionName":"기본"}],
                 "packQty":10,"packUnit":"L","price":27000,"shippingFee":0,"expectedDeliveryDate":"%s","inStock":true}""".formatted(TODAY.plusDays(2)));
        MALL.on("/shop/v1/products/B-3101", 200, """
                {"productId":"B-3101","name":"냉장 우유 1L x 10개 (새벽)","sellerName":"새벽곳간","options":[{"optionId":"OPT-B","optionName":"기본"}],
                 "packQty":10000,"packUnit":"ml","price":25000,"shippingFee":3000,"expectedDeliveryDate":"%s","inStock":true}""".formatted(TODAY.plusDays(1)));
        long job = startFor(milkId);

        lookup(job, "P-1002").andExpect(jsonPath("$.data.inStock").value(false));
        String mainAt = finishedAt(lookup(job, "P-3001"));
        String mallAt = finishedAt(lookupAt(job, null, "saebyeok", "B-3101"));
        String sameMall = candidate(coupangId, null, "P-3001", "냉장 우유 1L x 10개", "OPT-A", "마바사 유업", 10, "10000", 27000, 0,
                TODAY.plusDays(2), mainAt, "OUT_OF_STOCK", "270000", "270000");
        String partner = candidate(null, "\"saebyeok\"", "B-3101", "냉장 우유 1L x 10개 (새벽)", "OPT-B", "새벽곳간", 10, "10000", 25000, 3000,
                TODAY.plusDays(1), mallAt, "OUT_OF_STOCK", "250000", "253000");

        validate(job, plan("OUT_OF_STOCK", "P-1002", sameMall, partner)).andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.candidates[0].calculated.totalAmount").value(270000))
                .andExpect(jsonPath("$.candidates[1].calculated.totalAmount").value(253000));
        // 조회 기록은 쇼핑몰마다 따로: 주 거래처에서 조회한 적 없는 B-3101 을 주 거래처 후보로 내면 PRODUCT_MISMATCH
        validate(job, plan("OUT_OF_STOCK", "P-1002", candidate(coupangId, null, "B-3101", "냉장 우유 1L x 10개 (새벽)", "OPT-B", "새벽곳간",
                10, "10000", 25000, 3000, TODAY.plusDays(1), mallAt, "OUT_OF_STOCK", null, null)))
                .andExpect(jsonPath("$.candidates[0].issues[0].code").value("PRODUCT_MISMATCH"));

        // 비싼 후보를 먼저 보내도 서버 총액 순으로 놓고 C1 · C2 를 붙인다
        long suggestion = savedId(save(job, payload("OUT_OF_STOCK", "P-1002", sameMall, partner)));
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + suggestion)).andExpect(status().isOk())
                .andExpect(jsonPath("$.payload.candidates.length()").value(2))
                .andExpect(jsonPath("$.payload.candidates[0].candidateId").value("C1"))
                .andExpect(jsonPath("$.payload.candidates[0].mallKey").value("saebyeok"))
                .andExpect(jsonPath("$.payload.candidates[0].supplierId").isEmpty())
                .andExpect(jsonPath("$.payload.candidates[0].totalAmount").value(253000))
                .andExpect(jsonPath("$.payload.candidates[1].candidateId").value("C2"))
                .andExpect(jsonPath("$.payload.candidates[1].supplierId").value(coupangId));
    }

    @Test
    void 작업_도중_제휴몰이_거래처로_등록돼도_mallKey_로_조회한_후보를_검증_저장한다() throws Exception {
        // 예) 여러 품목을 발주 신청 → 먼저 나온 추천안에서 제휴몰 후보를 승인(DISCOVERED 거래처 생성) → 아직 돌던 다른 품목 작업
        MALL.on("/shop/v1/products/P-1002", 200, """
                {"productId":"P-1002","name":"우유 1L x 10개","sellerName":"가나다 유업","options":[{"optionId":"OPT-DEFAULT","optionName":"기본"}],
                 "packQty":10000,"packUnit":"ml","price":26000,"shippingFee":0,"expectedDeliveryDate":null,"inStock":false}""");
        MALL.on("/shop/v1/products/B-3101", 200, """
                {"productId":"B-3101","name":"냉장 우유 1L x 10개 (새벽)","sellerName":"새벽곳간","options":[{"optionId":"OPT-B","optionName":"기본"}],
                 "packQty":10000,"packUnit":"ml","price":25000,"shippingFee":3000,"expectedDeliveryDate":"%s","inStock":true}""".formatted(TODAY.plusDays(1)));
        long job = startFor(milkId);
        lookup(job, "P-1002").andExpect(jsonPath("$.data.inStock").value(false));
        String mallAt = finishedAt(lookupAt(job, null, "saebyeok", "B-3101"));   // 시작할 때는 등록 안 된 제휴몰

        purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.register(storeId, "새벽곳간", PurchaseOrderChannel.BROWSER, null, 1, "saebyeok"));
        // 등록 전에 mallKey 로 남긴 조회 기록 · mallKey 후보 그대로 검증 · 저장한다
        String partner = candidate(null, "\"saebyeok\"", "B-3101", "냉장 우유 1L x 10개 (새벽)", "OPT-B", "새벽곳간", 10, "10000", 25000, 3000,
                TODAY.plusDays(1), mallAt, "OUT_OF_STOCK", "250000", "253000");
        validate(job, plan("OUT_OF_STOCK", "P-1002", partner)).andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.issues.length()").value(0));
        long suggestion = savedId(save(job, payload("OUT_OF_STOCK", "P-1002", partner)));
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + suggestion)).andExpect(status().isOk())
                .andExpect(jsonPath("$.payload.candidates[0].mallKey").value("saebyeok"));
    }

    @Test
    void 조회할_쇼핑몰은_주_거래처와_맥락의_제휴몰뿐이고_등록한_제휴몰은_번호와_키_어느_쪽으로도_가리킨다() throws Exception {
        long job = startFor(milkId);
        lookupAt(job, null, "saebyeok", "P-1002").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"));
        lookupAt(job, null, "unknown-mall", "P-1002").andExpect(status().isBadRequest());
        lookupAt(job, hanbitId, null, "P-1002").andExpect(status().isBadRequest());           // 맥락에 없는 거래처
        lookupAt(job, coupangId, "saebyeok", "P-1002").andExpect(status().isBadRequest());     // 둘 다 보냄
        lookupAt(job, coupangId, null, "P-1002").andExpect(status().isOk());                   // 주 거래처 번호 = 주 거래처

        // 새벽곳간을 거래처로 등록하면 맥락에 그 번호가 붙는다. 조회는 그 번호로도, 쇼핑몰 키로도 할 수 있다 (같은 쇼핑몰)
        Long saebyeokId = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.register(storeId, "새벽곳간", PurchaseOrderChannel.BROWSER,
                null, 1, "saebyeok")).getId();
        internal(get("/internal/ai-jobs/" + job + "/purchase-context"))
                .andExpect(jsonPath("$.partnerMalls[0].supplierId").value(saebyeokId));
        lookupAt(job, saebyeokId, null, "P-1002").andExpect(status().isOk());
        lookupAt(job, null, "saebyeok", "P-1002").andExpect(status().isOk());

        // 주 거래처가 그 제휴몰이면 맥락의 제휴몰에서 뺀다
        jdbc.update("UPDATE supplier SET mall_key = 'hanbaguni' WHERE supplier_id = ?", coupangId);
        internal(get("/internal/ai-jobs/" + job + "/purchase-context"))
                .andExpect(jsonPath("$.partnerMalls.length()").value(1))
                .andExpect(jsonPath("$.partnerMalls[0].mallKey").value("saebyeok"));
    }

    @Test
    void 재생성_작업이_저장한_추천안은_기준_추천안을_부모로_한_REGENERATE_REQUESTED_새_버전이다() throws Exception {
        long job = startFor(milkId);
        String checkedAt = finishedAt(lookup(job, "P-1002"));
        long v1 = savedId(save(job, payload(designatedCandidate(10, checkedAt, "260000", "260000"))));
        finish(job);

        // #400 재생성: 같은 업무 키 · 같은 품목으로 새 작업
        String started = user(post("/api/stores/" + storeId + "/purchase-orders/suggestions/" + v1 + "/regenerations"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        long job2 = JsonPath.<Number>read(started, "$.jobId").longValue();
        assertThat(workflowKey(job2)).isEqualTo(workflowKey(job));
        internal(get("/internal/ai-jobs/" + job2 + "/purchase-context")).andExpect(status().isOk())   // request_params 에 baseSuggestionId 가 더 있어도 맥락은 같다
                .andExpect(jsonPath("$.item.itemId").value(milkId));
        String checkedAt2 = finishedAt(lookup(job2, "P-1002"));
        long v2 = savedId(save(job2, payload(designatedCandidate(10, checkedAt2, "260000", "260000"))));

        user(get("/api/stores/" + storeId + "/agent/suggestions/" + v2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.parentSuggestionId").value(v1))
                .andExpect(jsonPath("$.changeSource").value("REGENERATE_REQUESTED"));
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + v1)).andExpect(jsonPath("$.status").value("SUPERSEDED"));
    }

    @Test
    void 단골_가게_대안_탐색은_제휴몰_후보만_검증하고_저장할_때_단골_가게_줄을_맨_앞에_붙인_새_버전을_만든다() throws Exception {
        MALL.on("/shop/v1/products/B-7001", 200, """
                {"productId":"B-7001","name":"종이컵 1000개","sellerName":"새벽곳간","options":[{"optionId":"OPT-C","optionName":"기본"}],
                 "packQty":1000,"packUnit":"개","price":30000,"shippingFee":3000,"expectedDeliveryDate":"%s","inStock":true}""".formatted(TODAY.plusDays(1)));
        String orders = "/api/stores/" + storeId + "/purchase-orders";
        long v1 = JsonPath.<Number>read(startBody(cupId).andReturn().getResponse().getContentAsString(), "$.started[0].suggestionId").longValue();

        String started = user(post(orders + "/suggestions/" + v1 + "/alternative-jobs")).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        long job = JsonPath.<Number>read(started, "$.jobId").longValue();
        assertThat(AI.bodies.getLast()).contains("\"suggestionId\":" + v1).contains("\"baseVersion\":1");
        Map<String, Object> params = agentJobRepository.findById(job).orElseThrow().getRequestParams();
        assertThat(params.get("alternatives")).isEqualTo(true);
        assertThat(((Number) params.get("baseSuggestionId")).longValue()).isEqualTo(v1);
        // 작업 중에 다시 누르면 409
        user(post(orders + "/suggestions/" + v1 + "/alternative-jobs")).andExpect(status().isConflict());

        internal(get("/internal/ai-jobs/" + job + "/purchase-context")).andExpect(status().isOk())
                .andExpect(jsonPath("$.supplier.orderChannel").value("MANUAL"))
                .andExpect(jsonPath("$.partnerMalls[0].mallKey").value("saebyeok"));
        lookupAt(job, daonId, null, "B-7001").andExpect(status().isBadRequest());   // 단골 가게는 온라인 조회 불가
        String mallAt = finishedAt(lookupAt(job, null, "saebyeok", "B-7001").andExpect(status().isOk()));
        String partner = """
                {"supplierId": null, "mallKey": "saebyeok", "productRef": "B-7001", "productName": "종이컵 1000개", "optionId": "OPT-C",
                 "sellerName": "새벽곳간", "qty": 3, "unitsPerOrder": "1000", "unitPrice": 30000, "shippingFee": 3000,
                 "expectedArrival": "%s", "checkedAt": "%s", "alternative": {"reason": "OWNER_REQUESTED", "designatedProductRef": null}%s}""";
        String plan = """
                {"itemId": %d, "designated": {"supplierId": %d, "productRef": null, "outcome": "MANUAL_SUPPLIER"}, "candidates": [%s]}""";
        validate(job, plan.formatted(cupId, daonId, partner.formatted(TODAY.plusDays(1), mallAt, "")))
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.candidates[0].calculated.totalAmount").value(93000));
        // 대안 탐색 작업은 단골 가게 결과로만 받는다
        validate(job, """
                {"itemId": %d, "designated": {"supplierId": %d, "productRef": null, "outcome": "OK"}, "candidates": [%s]}"""
                .formatted(cupId, daonId, partner.formatted(TODAY.plusDays(1), mallAt, ""))).andExpect(jsonPath("$.valid").value(false));

        long v2 = savedId(save(job, plan.formatted(cupId, daonId,
                partner.formatted(TODAY.plusDays(1), mallAt, ", \"lineAmount\": \"90000\", \"totalAmount\": \"93000\""))));
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + v2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.parentSuggestionId").value(v1))
                .andExpect(jsonPath("$.changeSource").value("REGENERATE_REQUESTED"))
                .andExpect(jsonPath("$.payload.designated.outcome").value("MANUAL_SUPPLIER"))
                .andExpect(jsonPath("$.payload.candidates.length()").value(2))
                // 주 거래처(단골 가게) 줄이 C1, 대안이 그 뒤 (#615)
                .andExpect(jsonPath("$.payload.candidates[0].candidateId").value("C1"))
                .andExpect(jsonPath("$.payload.candidates[0].supplierId").value(daonId))
                .andExpect(jsonPath("$.payload.candidates[0].qty").value(3))
                .andExpect(jsonPath("$.payload.candidates[1].candidateId").value("C2"))
                .andExpect(jsonPath("$.payload.candidates[1].mallKey").value("saebyeok"))
                .andExpect(jsonPath("$.payload.candidates[1].alternative.reason").value("OWNER_REQUESTED"));
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + v1)).andExpect(jsonPath("$.status").value("SUPERSEDED"));
        finish(job);

        // 제휴몰 후보를 승인하면 쇼핑몰 주문 대기로 간다
        user(post(orders + "/suggestions/" + v2 + "/decisions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"APPROVED\",\"candidateId\":\"C2\"}")).andExpect(status().isCreated());
        user(get(orders + "/queues")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].orderMethod").value("BROWSER"))
                .andExpect(jsonPath("$[0].mallKey").value("saebyeok"));
    }

    @Test
    void 단골_가게_제안의_수량을_고치면_요약도_고친_수량으로_바뀐다() throws Exception {
        String orders = "/api/stores/" + storeId + "/purchase-orders";
        long v1 = JsonPath.<Number>read(startBody(cupId).andReturn().getResponse().getContentAsString(), "$.started[0].suggestionId").longValue();
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + v1))
                .andExpect(jsonPath("$.summary").value("다온베이커리포장에 3팩 주문 (산 적이 없어 금액은 주문 뒤 입력)"));

        String edited = user(post(orders + "/suggestions/" + v1 + "/edits").contentType(MediaType.APPLICATION_JSON).content("""
                {"candidates": [{"candidateId": "C1", "qty": 5}], "reason": "STOCK_SITUATION"}""")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.summary").value("다온베이커리포장에 5팩 주문 (산 적이 없어 금액은 주문 뒤 입력)"))
                .andReturn().getResponse().getContentAsString();

        // 가게가 단골 가게가 아니게 되면 이름 · 단위를 믿을 수 없어 요약을 비운다 (옛 수량이 남지 않게)
        jdbc.update("UPDATE supplier SET order_channel = 'API' WHERE supplier_id = ?", daonId);
        long v2 = JsonPath.<Number>read(edited, "$.suggestionId").longValue();
        user(post(orders + "/suggestions/" + v2 + "/edits").contentType(MediaType.APPLICATION_JSON).content("""
                {"candidates": [{"candidateId": "C1", "qty": 7}], "reason": "STOCK_SITUATION"}""")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.payload.candidates[0].qty").value(7))
                .andExpect(jsonPath("$.summary").isEmpty());
    }

    @Test
    void 대안_탐색은_지난_버전이면_409() throws Exception {
        String orders = "/api/stores/" + storeId + "/purchase-orders";
        long v1 = JsonPath.<Number>read(startBody(cupId).andReturn().getResponse().getContentAsString(), "$.started[0].suggestionId").longValue();
        user(post(orders + "/suggestions/" + v1 + "/regenerations")).andExpect(status().isCreated());   // 단골 가게 재생성 → v2
        user(post(orders + "/suggestions/" + v1 + "/alternative-jobs")).andExpect(status().isConflict());
    }

    // ---- 쇼핑몰 주 거래처 "대안 추천 받기" (#615) ----

    /** 쿠팡 우유: 주 거래처의 다른 상품 P-3001(270,000원) · 새벽곳간 B-3101(253,000원). 지정 상품 P-1002 는 260,000원 */
    private void mallAlternatives() {
        MALL.on("/shop/v1/products/P-3001", 200, """
                {"productId":"P-3001","name":"냉장 우유 1L x 10개","sellerName":"마바사 유업","options":[{"optionId":"OPT-A","optionName":"기본"}],
                 "packQty":10,"packUnit":"L","price":27000,"shippingFee":0,"expectedDeliveryDate":"%s","inStock":true}""".formatted(TODAY.plusDays(2)));
        MALL.on("/shop/v1/products/B-3101", 200, """
                {"productId":"B-3101","name":"냉장 우유 1L x 10개 (새벽)","sellerName":"새벽곳간","options":[{"optionId":"OPT-B","optionName":"기본"}],
                 "packQty":10000,"packUnit":"ml","price":25000,"shippingFee":3000,"expectedDeliveryDate":"%s","inStock":true}""".formatted(TODAY.plusDays(1)));
    }

    /** 우유 지정 상품 제안 v1 을 저장하고 작업을 끝낸다 */
    private long milkDesignatedSuggestion() throws Exception {
        long job = startFor(milkId);
        long v1 = savedId(save(job, payload(designatedCandidate(10, finishedAt(lookup(job, "P-1002")), "260000", "260000"))));
        finish(job);
        return v1;
    }

    private long startAlternatives(long suggestionId) throws Exception {
        String started = user(post("/api/stores/" + storeId + "/purchase-orders/suggestions/" + suggestionId + "/alternative-jobs"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        return JsonPath.<Number>read(started, "$.jobId").longValue();
    }

    @Test
    void 쇼핑몰_주_거래처_추천에서_대안_추천을_받으면_주_거래처_줄이_C1_인_새_버전이_된다() throws Exception {
        mallAlternatives();
        String orders = "/api/stores/" + storeId + "/purchase-orders";
        long v1 = milkDesignatedSuggestion();

        long job = startAlternatives(v1);
        assertThat(agentJobRepository.findById(job).orElseThrow().getRequestParams().get("alternatives")).isEqualTo(true);
        internal(get("/internal/ai-jobs/" + job + "/purchase-context")).andExpect(status().isOk())
                .andExpect(jsonPath("$.supplier.supplierId").value(coupangId))
                .andExpect(jsonPath("$.supplier.orderChannel").value("BROWSER"));
        // 주 거래처 쇼핑몰도 대안을 찾는 곳이다 (같은 쇼핑몰의 다른 상품)
        String mainAt = finishedAt(lookup(job, "P-3001").andExpect(status().isOk()));
        String mallAt = finishedAt(lookupAt(job, null, "saebyeok", "B-3101").andExpect(status().isOk()));
        String sameMall = candidate(coupangId, null, "P-3001", "냉장 우유 1L x 10개", "OPT-A", "마바사 유업", 10, "10000", 27000, 0,
                TODAY.plusDays(2), mainAt, "OWNER_REQUESTED", "270000", "270000");
        String partner = candidate(null, "\"saebyeok\"", "B-3101", "냉장 우유 1L x 10개 (새벽)", "OPT-B", "새벽곳간", 10, "10000", 25000, 3000,
                TODAY.plusDays(1), mallAt, "OWNER_REQUESTED", "250000", "253000");
        validate(job, plan("OK", "P-1002", sameMall, partner)).andExpect(jsonPath("$.valid").value(true));

        long v2 = savedId(save(job, payload("OK", "P-1002", sameMall, partner)));
        finish(job);
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + v2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.parentSuggestionId").value(v1))
                .andExpect(jsonPath("$.changeSource").value("REGENERATE_REQUESTED"))
                .andExpect(jsonPath("$.payload.designated.outcome").value("OK"))
                .andExpect(jsonPath("$.payload.candidates.length()").value(3))
                // 주 거래처 줄(지정 상품)이 더 비싸도 C1, 대안은 총액 순
                .andExpect(jsonPath("$.payload.candidates[0].candidateId").value("C1"))
                .andExpect(jsonPath("$.payload.candidates[0].productRef").value("P-1002"))
                .andExpect(jsonPath("$.payload.candidates[0].alternative").isEmpty())
                .andExpect(jsonPath("$.payload.candidates[1].candidateId").value("C2"))
                .andExpect(jsonPath("$.payload.candidates[1].mallKey").value("saebyeok"))
                .andExpect(jsonPath("$.payload.candidates[1].totalAmount").value(253000))
                .andExpect(jsonPath("$.payload.candidates[2].candidateId").value("C3"))
                .andExpect(jsonPath("$.payload.candidates[2].productRef").value("P-3001"))
                .andExpect(jsonPath("$.payload.candidates[2].alternative.reason").value("OWNER_REQUESTED"));
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + v1)).andExpect(jsonPath("$.status").value("SUPERSEDED"));
        // 대안이 있는 버전에서는 다시 대안 추천을 받을 수 없다
        user(post(orders + "/suggestions/" + v2 + "/alternative-jobs")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("이미 대안이 있는 추천이에요"));

        // 수량을 고쳐 주 거래처 줄이 가장 비싸져도 주 거래처 줄이 맨 앞이다.
        // 대안 개수 · 가장 싼 대안은 그대로라 AI 요약도 그대로 (주 거래처 줄은 대안이 아니어서 비교에서 뺀다)
        String summary = "요청하신 대로 대신 살 다른 상품 2개를 찾았어요. 대안 중 가장 싼 곳: 새벽곳간 (배송비 포함)";
        jdbc.update("UPDATE suggestion SET summary = ? WHERE suggestion_id = ?", summary, v2);
        String edited = user(post(orders + "/suggestions/" + v2 + "/edits").contentType(MediaType.APPLICATION_JSON).content("""
                {"candidates": [{"candidateId": "C1", "qty": 12}, {"candidateId": "C2", "qty": 10}, {"candidateId": "C3", "qty": 10}],
                 "reason": "STOCK_SITUATION"}""")).andExpect(status().isCreated()).andExpect(jsonPath("$.summary").value(summary))
                .andReturn().getResponse().getContentAsString();
        long v3 = JsonPath.<Number>read(edited, "$.suggestionId").longValue();
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + v3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.payload.candidates[0].productRef").value("P-1002"))
                .andExpect(jsonPath("$.payload.candidates[0].qty").value(12))
                .andExpect(jsonPath("$.payload.candidates[1].mallKey").value("saebyeok"))
                .andExpect(jsonPath("$.payload.candidates[2].productRef").value("P-3001"));

        // 대안을 승인하면 그 쇼핑몰 주문 대기로 간다
        user(post(orders + "/suggestions/" + v3 + "/decisions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"APPROVED\",\"candidateId\":\"C3\"}")).andExpect(status().isCreated());
        user(get(orders + "/queues")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].orderMethod").value("BROWSER"))
                .andExpect(jsonPath("$[0].lines[0].productRef").value("P-3001"));
    }

    @Test
    void AI_대안_요약은_수정으로_대안_개수나_가장_싼_대안이_바뀌면_비운다() throws Exception {
        mallAlternatives();
        MALL.on("/shop/v1/products/P-1002", 200, """
                {"productId":"P-1002","name":"우유 1L x 10개","sellerName":"가나다 유업","options":[{"optionId":"OPT-DEFAULT","optionName":"기본"}],
                 "packQty":10000,"packUnit":"ml","price":26000,"shippingFee":0,"expectedDeliveryDate":null,"inStock":false}""");
        long job = startFor(milkId);
        lookup(job, "P-1002");
        String mainAt = finishedAt(lookup(job, "P-3001"));
        String mallAt = finishedAt(lookupAt(job, null, "saebyeok", "B-3101"));
        String partner = candidate(null, "\"saebyeok\"", "B-3101", "냉장 우유 1L x 10개 (새벽)", "OPT-B", "새벽곳간", 10, "10000", 25000, 3000,
                TODAY.plusDays(1), mallAt, "OUT_OF_STOCK", "250000", "253000");
        String sameMall = candidate(coupangId, null, "P-3001", "냉장 우유 1L x 10개", "OPT-A", "마바사 유업", 10, "10000", 27000, 0,
                TODAY.plusDays(2), mainAt, "OUT_OF_STOCK", "270000", "270000");
        long v1 = savedId(save(job, payload("OUT_OF_STOCK", "P-1002", partner, sameMall)));
        finish(job);
        String summary = "지정 상품이 품절이라 대안 2개를 찾았어요. 추천: 새벽곳간 (배송비 포함 가장 쌈)";
        jdbc.update("UPDATE suggestion SET summary = ? WHERE suggestion_id = ?", summary, v1);

        // 가장 싼 대안(C1 새벽곳간)과 개수가 그대로면 요약도 그대로
        long v2 = editedId(editQty(v1, "{\"candidateId\": \"C1\", \"qty\": 10}, {\"candidateId\": \"C2\", \"qty\": 11}")
                .andExpect(jsonPath("$.payload.candidates[0].mallKey").value("saebyeok"))
                .andExpect(jsonPath("$.summary").value(summary)));
        // 수량을 늘려 C1 이 더 비싸지면 가장 싼 대안이 바뀌어 비운다
        long v3 = editedId(editQty(v2, "{\"candidateId\": \"C1\", \"qty\": 20}, {\"candidateId\": \"C2\", \"qty\": 11}")
                .andExpect(jsonPath("$.payload.candidates[0].productRef").value("P-3001"))
                .andExpect(jsonPath("$.summary").isEmpty()));
        // 대안을 빼 개수가 바뀌어도 비운다
        jdbc.update("UPDATE suggestion SET summary = ? WHERE suggestion_id = ?", summary, v3);
        editQty(v3, "{\"candidateId\": \"C2\", \"qty\": 11}").andExpect(jsonPath("$.summary").isEmpty());
    }

    private ResultActions editQty(long suggestionId, String lines) throws Exception {
        return user(post("/api/stores/" + storeId + "/purchase-orders/suggestions/" + suggestionId + "/edits").contentType(MediaType.APPLICATION_JSON)
                .content("{\"candidates\": [" + lines + "], \"reason\": \"STOCK_SITUATION\"}")).andExpect(status().isCreated());
    }

    private static long editedId(ResultActions edited) throws Exception {
        return JsonPath.<Number>read(edited.andReturn().getResponse().getContentAsString(), "$.suggestionId").longValue();
    }

    @Test
    void 지정_상품이_품절이면_자동_대안_제안_근거에_지정_상품_조회_결과를_남긴다() throws Exception {
        mallAlternatives();
        MALL.on("/shop/v1/products/P-1002", 200, """
                {"productId":"P-1002","name":"우유 1L x 10개","sellerName":"가나다 유업","options":[{"optionId":"OPT-DEFAULT","optionName":"기본"}],
                 "packQty":10000,"packUnit":"ml","price":26000,"shippingFee":0,"expectedDeliveryDate":null,"inStock":false}""");
        long job = startFor(milkId);
        lookup(job, "P-1002");
        String mallAt = finishedAt(lookupAt(job, null, "saebyeok", "B-3101"));
        long auto = savedId(save(job, payload("OUT_OF_STOCK", "P-1002", candidate(null, "\"saebyeok\"", "B-3101", "냉장 우유 1L x 10개 (새벽)",
                "OPT-B", "새벽곳간", 10, "10000", 25000, 3000, TODAY.plusDays(1), mallAt, "OUT_OF_STOCK", "250000", "253000"))));

        // 화면이 "설정한 상품 '…'이 품절이라 대안을 찾았어요"를 보여 줄 수 있게 Spring 조회 기록으로 남긴다 (#615)
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + auto)).andExpect(status().isOk())
                .andExpect(jsonPath("$.evidence.need").exists())
                .andExpect(jsonPath("$.evidence.designatedCheck.productName").value("우유 1L x 10개"))
                .andExpect(jsonPath("$.evidence.designatedCheck.price").value(26000))
                .andExpect(jsonPath("$.evidence.designatedCheck.inStock").value(false))
                .andExpect(jsonPath("$.evidence.designatedCheck.checkedAt").isNotEmpty());

    }

    @Test
    void 자동_대안_제안이_아니면_Python_이_보낸_지정_상품_조회_근거를_저장하지_않는다() throws Exception {
        long job = startFor(milkId);
        String checkedAt = finishedAt(lookup(job, "P-1002"));
        // designatedCheck 는 Spring 조회 기록만 쓴다 (#615). 지정 상품을 쓴 제안에 Python 이 보낸 값은 지운다
        long suggestion = savedId(save(job, payload(designatedCandidate(10, checkedAt, "260000", "260000")),
                "{\"need\": {}, \"designatedCheck\": {\"productName\": \"가짜 상품\", \"inStock\": false}}"));
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + suggestion)).andExpect(status().isOk())
                .andExpect(jsonPath("$.evidence.need").exists())
                .andExpect(jsonPath("$.evidence.designatedCheck").doesNotExist());
    }

    @Test
    void 자동_대안_제안에서는_대안_추천을_받을_수_없다() throws Exception {
        mallAlternatives();
        MALL.on("/shop/v1/products/P-1002", 200, """
                {"productId":"P-1002","name":"우유 1L x 10개","sellerName":"가나다 유업","options":[{"optionId":"OPT-DEFAULT","optionName":"기본"}],
                 "packQty":10000,"packUnit":"ml","price":26000,"shippingFee":0,"expectedDeliveryDate":null,"inStock":false}""");
        long job = startFor(milkId);
        lookup(job, "P-1002");
        String mallAt = finishedAt(lookupAt(job, null, "saebyeok", "B-3101"));
        long auto = savedId(save(job, payload("OUT_OF_STOCK", "P-1002", candidate(null, "\"saebyeok\"", "B-3101", "냉장 우유 1L x 10개 (새벽)",
                "OPT-B", "새벽곳간", 10, "10000", 25000, 3000, TODAY.plusDays(1), mallAt, "OUT_OF_STOCK", "250000", "253000"))));
        finish(job);

        user(post("/api/stores/" + storeId + "/purchase-orders/suggestions/" + auto + "/alternative-jobs"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("이미 대안이 있는 추천이에요"));
    }

    @Test
    void 추천_뒤_지정_상품을_바꿨으면_대안_추천을_시작하지_않는다() throws Exception {
        mallAlternatives();
        long v1 = milkDesignatedSuggestion();
        // 품목 수정에서 지정 상품을 P-2002 로 바꿈 → 기준 제안(P-1002)으로 찾으면 저장 때 409 거나 옛 상품이 대안으로 나온다
        jdbc.update("UPDATE item SET purchase_config = jsonb_set(purchase_config, '{productRef}', '\"P-2002\"') WHERE item_id = ?", milkId);

        user(post("/api/stores/" + storeId + "/purchase-orders/suggestions/" + v1 + "/alternative-jobs"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("품목의 지정 상품이 바뀌었어요. 새로 발주 추천을 받아 주세요"));
        assertThat(agentJobRepository.findAll()).noneMatch(job -> job.getStoreId().equals(storeId)
                && Boolean.TRUE.equals(job.getRequestParams().get("alternatives")));
    }

    @Test
    void 쇼핑몰_대안_탐색_중에는_기준을_고치거나_승인할_수_없다() throws Exception {
        mallAlternatives();
        long v1 = milkDesignatedSuggestion();
        long job = startAlternatives(v1);
        String mallAt = finishedAt(lookupAt(job, null, "saebyeok", "B-3101"));
        String orders = "/api/stores/" + storeId + "/purchase-orders/suggestions/" + v1;

        // AI 가 대안을 찾는 동안 기준 제안은 그대로다 (수량 고치기 · 승인 409). 저장 때 기준 확인은 이중 안전장치
        user(post(orders + "/edits").contentType(MediaType.APPLICATION_JSON)
                .content("{\"candidates\": [{\"candidateId\": \"C1\", \"qty\": 11}], \"reason\": \"STOCK_SITUATION\"}"))
                .andExpect(status().isConflict());
        user(post(orders + "/decisions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"APPROVED\",\"candidateId\":\"C1\"}")).andExpect(status().isConflict());

        long v2 = savedId(save(job, payload("OK", "P-1002", candidate(null, "\"saebyeok\"", "B-3101", "냉장 우유 1L x 10개 (새벽)", "OPT-B",
                "새벽곳간", 10, "10000", 25000, 3000, TODAY.plusDays(1), mallAt, "OWNER_REQUESTED", "250000", "253000"))));
        user(get("/api/stores/" + storeId + "/agent/suggestions/" + v2)).andExpect(jsonPath("$.payload.candidates.length()").value(2));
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
                {"itemId": %d, "designated": {"supplierId": %d, "productRef": "A-100", "outcome": "OK"}, "candidates": [%s]}"""
                .formatted(beanId, hanbitId, candidate(hanbitId, null, "A-100", "원두 (브라질 산토스)", null, "가나다 식자재", 10, "1000",
                        21000, 3000, TODAY.plusDays(2), JsonPath.read(result, "$.finishedAt"), null, null, null)))
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.candidates[0].calculated.totalAmount").value(213000));

        MALL.on("/supplier/v1/products", 500, "{}");
        lookup(job, "A-100").andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.errorCode").value("LOOKUP_ERROR"));
    }

    // ---- 맥락 때 다시 확인 ----

    @Test
    void 거래처가_단골_가게로_바뀌거나_주_거래처가_바뀌면_409_발주_제안_작업이_아니면_409() throws Exception {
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

    private ResultActions startBody(Long... itemIds) throws Exception {
        String ids = String.join(",", java.util.Arrays.stream(itemIds).map(String::valueOf).toList());
        return user(post(start).contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[" + ids + "]}"));
    }

    private long startFor(Long itemId) throws Exception {
        return jobIdAt(startBody(itemId).andReturn().getResponse().getContentAsString(), 0);
    }

    private static long jobIdAt(String body, int index) {
        return JsonPath.<Number>read(body, "$.started[" + index + "].job.jobId").longValue();
    }

    private String workflowKey(long jobId) {
        return agentJobRepository.findById(jobId).orElseThrow().getWorkflowKey();
    }

    private static String finishedAt(ResultActions lookup) throws Exception {
        return JsonPath.read(lookup.andReturn().getResponse().getContentAsString(), "$.finishedAt");
    }

    private static long savedId(ResultActions save) throws Exception {
        return JsonPath.<Number>read(save.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.suggestionId").longValue();
    }

    /**
     * 후보 JSON. mallKeyJson 은 JSON 값 그대로 ("\"saebyeok\"" 또는 null). altReason 이 있으면 대안(지정 상품 P-1002).
     * lineAmount · totalAmount 가 null 이면 그 칸을 넣지 않는다 (검증 요청용)
     */
    private static String candidate(Long supplierId, String mallKeyJson, String ref, String name, String option, String seller, int qty,
                                    String unitsPerOrder, long price, long shipping, LocalDate arrival, String checkedAt, String altReason,
                                    String lineAmount, String totalAmount) {
        String alternative = altReason == null ? "null" : "{\"reason\": \"" + altReason + "\", \"designatedProductRef\": \"P-1002\"}";
        String amounts = lineAmount == null ? "" : ", \"lineAmount\": \"" + lineAmount + "\", \"totalAmount\": \"" + totalAmount + "\"";
        return """
                {"supplierId": %s, "mallKey": %s, "productRef": "%s", "productName": "%s", "optionId": %s, "sellerName": "%s",
                 "qty": %d, "unitsPerOrder": "%s", "unitPrice": %d, "shippingFee": %d, "expectedArrival": "%s", "checkedAt": "%s",
                 "alternative": %s%s}""".formatted(supplierId, mallKeyJson, ref, name, option == null ? "null" : "\"" + option + "\"", seller,
                qty, unitsPerOrder, price, shipping, arrival, checkedAt, alternative, amounts);
    }

    /** 쿠팡 지정 상품 P-1002 후보 */
    private String designatedCandidate(int qty, String checkedAt, String lineAmount, String totalAmount) {
        return candidate(coupangId, null, "P-1002", "우유 1L x 10개", "OPT-DEFAULT", "가나다 유업", qty, "10000", 26000, 0,
                TODAY.plusDays(1), checkedAt, null, lineAmount, totalAmount);
    }

    private String plan(String outcome, String designatedRef, String... candidates) {
        return """
                {"itemId": %d, "designated": {"supplierId": %d, "productRef": "%s", "outcome": "%s"}, "candidates": [%s]}"""
                .formatted(milkId, coupangId, designatedRef, outcome, String.join(",", candidates));
    }

    private String payload(String candidate) {
        return plan("OK", "P-1002", candidate);
    }

    private String payload(String outcome, String designatedRef, String... candidates) {
        return plan(outcome, designatedRef, candidates);
    }

    private ResultActions lookup(long job, String productId) throws Exception {
        return lookupAt(job, null, null, productId);
    }

    private ResultActions lookupAt(long job, Long supplierId, String mallKey, String productId) throws Exception {
        return internal(post("/internal/ai-jobs/" + job + "/purchase-lookups").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"LOOKUP_PRODUCT\",\"supplierId\":" + supplierId + ",\"mallKey\":"
                        + (mallKey == null ? "null" : "\"" + mallKey + "\"") + ",\"payload\":{\"productId\":\"" + productId + "\"}}"));
    }

    private ResultActions search(long job, String keyword) throws Exception {
        return internal(post("/internal/ai-jobs/" + job + "/purchase-lookups").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"SEARCH_PRODUCTS\",\"payload\":{\"keyword\":\"" + keyword + "\"}}")).andExpect(status().isOk());
    }

    private ResultActions validate(long job, String plan) throws Exception {
        return validateRaw(job, plan).andExpect(status().isOk());
    }

    private ResultActions validateRaw(long job, String plan) throws Exception {
        return internal(post("/internal/ai-jobs/" + job + "/purchase-plans/validate").contentType(MediaType.APPLICATION_JSON).content(plan));
    }

    private ResultActions save(long job, String payload) throws Exception {
        return save(job, payload, "{\"need\": {}, \"dropped\": []}");
    }

    private ResultActions save(long job, String payload, String evidence) throws Exception {
        String key = workflowKey(job);
        return internal(post("/internal/ai-jobs/" + job + "/suggestions").contentType(MediaType.APPLICATION_JSON).content("""
                {"workflowKey": "%s", "suggestionType": "PURCHASE", "title": "우유 발주", "summary": null,
                 "payload": %s, "evidence": %s}""".formatted(key, payload, evidence)));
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
