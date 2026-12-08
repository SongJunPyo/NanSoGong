package com.nansogong;

import com.jayway.jsonpath.JsonPath;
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
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.repository.SuggestionRepository;
import com.nansogong.service.PurchaseOrderSendService;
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
import java.time.OffsetDateTime;
import java.time.ZoneId;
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
 * 승인한 발주를 연동 거래처(API)에 보내고 결과를 반영하는 흐름 (#408). 거래처 서버는 가짜(FakeMall), 다시 추천의 AI 접수는 가짜(FakeAiService)라
 * 실제 거래처 · 모델 호출은 없다. 보내기 작업(PurchaseOrderSendJob)은 테스트 설정에서 꺼져 있어 PurchaseOrderSendService.runOnce 를 직접 부른다.
 *
 * 우유 추천안(품목 단위, #463): 후보 C1 = 한빛커피유통(API) A-200 90개(2,600원, 배송 3,000) = 237,000원, 판매자 "가나다 식자재"
 */
@SpringBootTest(properties = {"app.inventory.deduct-job-enabled=false", "app.external.read-timeout=1s"})
@Import(TestcontainersConfig.class)
class PurchaseOrderSendFlowTest {

    private static final FakeMall MALL = new FakeMall();
    private static final FakeAiService AI = new FakeAiService();
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final String ORDERS = "/supplier/v1/orders";
    private static final String CATALOG = "/supplier/v1/products";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.external.supplier-base-url", () -> MALL.baseUrl() + "/supplier/v1");
        registry.add("app.external.shop-base-url", () -> MALL.baseUrl() + "/shop/v1");
        registry.add("app.ai-service.base-url", AI::baseUrl);
        registry.add("app.ai-service.token", () -> "purchase-send-ai-token");
    }

    @AfterAll
    static void stop() {
        MALL.stop();
        AI.stop();
    }

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired InventoryStockCountRepository inventoryStockCountRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired SuggestionRepository suggestionRepository;
    @Autowired PurchaseOrderSendService sendService;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId, hanbitId, milkId, beanId;
    final LocalDate today = LocalDate.now(KST);

    @BeforeEach
    void setUp() {
        MALL.reset();
        AI.reset();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("s" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d7".formatted(memberId), "보내기카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        hanbitId = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.register(storeId, "한빛커피유통", PurchaseOrderChannel.API, "02-000-0000", 1)).getId();
        milkId = item("우유", ItemUnit.ML, "팩", hanbitId);
        beanId = item("원두", ItemUnit.G, "봉", hanbitId);
        catalog(2600, 21000);
    }

    // ---- 보내기 · 접수 ----

    @Test
    void 승인하면_보내기_요청이_생기고_보내면_거래처가_접수한_발주가_되며_다시_돌려도_한_번만_보낸다() throws Exception {
        long orderId = approve(suggestion(hanbitId, workflowKey()));
        String key = "PURCHASE_ORDER_SEND:" + workflowKey();
        Map<String, Object> pending = jdbc.queryForMap("SELECT exec_status, idempotency_key, operation FROM execution WHERE purchase_order_id = ?", orderId);
        assertThat(pending.get("exec_status")).isEqualTo("PENDING");
        assertThat(pending.get("idempotency_key")).isEqualTo(key);
        assertThat(pending.get("operation")).isEqualTo("PURCHASE_ORDER_SEND");
        sending(orderId).andExpect(status().isOk()).andExpect(jsonPath("$.sendStatus").value("PENDING"));

        MALL.on("POST", ORDERS, 202, accepted("SO-1", key));
        sendService.runOnce(Instant.now());

        assertThat(posts()).isEqualTo(1);
        assertThat(MALL.idempotencyKeys.stream().filter(k -> k.contains("store:" + storeId + ":")).toList()).containsExactly(key);
        Map<String, Object> order = jdbc.queryForMap("SELECT status, external_order_ref, ordered_at, expected_arrival FROM purchase_order WHERE purchase_order_id = ?", orderId);
        assertThat(order.get("status")).isEqualTo("ACCEPTED");
        assertThat(order.get("external_order_ref")).isEqualTo("SO-1");
        assertThat(order.get("ordered_at")).isNotNull();
        assertThat(order.get("expected_arrival").toString()).isEqualTo(today.plusDays(2).toString());
        assertThat(jdbc.queryForList("SELECT line_status FROM purchase_order_item WHERE purchase_order_id = ?", String.class, orderId))
                .containsOnly("ACCEPTED");
        sending(orderId).andExpect(status().isOk())
                .andExpect(jsonPath("$.orderStatus").value("ACCEPTED"))
                .andExpect(jsonPath("$.sendStatus").value("SUCCEEDED"))
                .andExpect(jsonPath("$.externalOrderRef").value("SO-1"))
                .andExpect(jsonPath("$.scopeCheck.valid").value(true));

        // 다시 돌려도 다시 보내지 않는다. 접수된 발주는 입고 예정에 남는다
        sendService.runOnce(Instant.now().plus(Duration.ofMinutes(2)));
        assertThat(posts()).isEqualTo(1);
        user(get("/api/stores/" + storeId + "/purchase-orders/needs")).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.itemId == " + milkId + ")].incomingQty").value(90000.0));
        // 이미 보낸 주문은 앱에서 취소할 수 없다 (#244)
        user(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/cancel")).andExpect(status().isBadRequest());
    }

    @Test
    void 쇼핑몰_발주는_승인하면_주문_대기에_모이고_보내기_실행_요청이_없다() throws Exception {
        Long coupangId = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.register(storeId, "쿠팡", PurchaseOrderChannel.BROWSER, null, 1)).getId();
        long orderId = approve(suggestion(coupangId, workflowKey()));

        sendService.runOnce(Instant.now());

        // 쇼핑몰은 주문 대기에서 [주문서 만들기](#408)로 보낸다 (#464)
        assertThat(posts()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM execution WHERE purchase_order_id = ?", Integer.class, orderId)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM purchase_order WHERE purchase_order_id = ?", String.class, orderId)).isEqualTo("READY_TO_SEND");
    }

    // ---- 보내기 직전 대조 ----

    @Test
    void 승인_뒤_가격이_오르면_보내지_않고_발주를_취소한_뒤_다시_추천을_시작한다() throws Exception {
        long orderId = approve(suggestion(hanbitId, workflowKey()));
        catalog(2700, 21000);   // 우유 2,600 → 2,700 (90 × 2,700 + 3,000 = 246,000 > 승인 237,000)

        sendService.runOnce(Instant.now());

        assertThat(posts()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM purchase_order WHERE purchase_order_id = ?", String.class, orderId)).isEqualTo("CANCELED");
        assertThat(jdbc.queryForList("SELECT line_status FROM purchase_order_item WHERE purchase_order_id = ?", String.class, orderId))
                .containsOnly("CLOSED_REMAINING");
        String scope = jdbc.queryForObject("SELECT scope_check::text FROM execution WHERE purchase_order_id = ?", String.class, orderId);
        assertThat(JsonPath.<Boolean>read(scope, "$.valid")).isFalse();
        assertThat(JsonPath.<List<String>>read(scope, "$.issues[*].code")).contains("PRICE_INCREASED", "TOTAL_EXCEEDED");
        sending(orderId).andExpect(status().isOk())
                .andExpect(jsonPath("$.sendStatus").value("FAILED"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("2,700원")));
        // 취소로 입고 예정에서 빠져 같은 품목으로 다시 추천을 시작했다 (새 버전 → 다시 승인)
        assertThat(AI.calls.get()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_job WHERE store_id = ? AND job_type = 'PURCHASE_SUGGEST'", Integer.class, storeId)).isEqualTo(1);
        user(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/sending/retries")).andExpect(status().isConflict());
    }

    @Test
    void 거래처_상품을_확인하지_못하면_다시_보낼_수_있고_보내기_전에_취소하면_보내지_않는다() throws Exception {
        long orderId = approve(suggestion(hanbitId, workflowKey()));
        MALL.on("GET", CATALOG, 503, "{\"code\":\"UNAVAILABLE\"}");

        sendService.runOnce(Instant.now());

        assertThat(posts()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM purchase_order WHERE purchase_order_id = ?", String.class, orderId)).isEqualTo("READY_TO_SEND");
        sending(orderId).andExpect(jsonPath("$.sendStatus").value("FAILED")).andExpect(jsonPath("$.retryable").value(true));
        // 발주 목록에도 보내기 실패가 실린다 (발주 현황의 '실패·확인 필요')
        user(get("/api/stores/" + storeId + "/purchase-orders?status=READY_TO_SEND")).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[?(@.id == %s)].sendStatus", orderId).value(org.hamcrest.Matchers.contains("FAILED")))
                .andExpect(jsonPath("$.content[?(@.id == %s)].checkoutState", orderId).value(org.hamcrest.Matchers.contains((Object) null)));

        user(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/sending/retries")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.sendStatus").value("PENDING"));
        // 보내기 전에 사장님이 취소: 보내기를 멈춘다
        user(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/cancel")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELED"));
        catalog(2600, 21000);
        sendService.runOnce(Instant.now());
        assertThat(posts()).isZero();
        sending(orderId).andExpect(jsonPath("$.sendStatus").value("FAILED")).andExpect(jsonPath("$.retryable").value(false));
        user(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/sending/retries")).andExpect(status().isConflict());
    }

    // ---- 결과 ----

    @Test
    void 일부만_접수되면_받은_줄은_두고_거절된_줄은_입고_예정에서_뺀다() throws Exception {
        long orderId = approve(suggestion(hanbitId, workflowKey()));
        // 품목 단위 승인은 발주 하나에 줄 하나다. 여러 품목을 한 주문에 모으는 주문 대기(#457 결정 6)를 흉내 내 원두 줄을 DB 로 더한다
        jdbc.update("INSERT INTO purchase_order_item (store_id, purchase_order_id, item_id, quantity, units_per_order, unit_price, product_name, "
                + "product_ref, purchase_unit) VALUES (?, ?, ?, 20, 1000, 21000, '원두 (브라질 산토스)', 'A-100', '봉')", storeId, orderId, beanId);
        jdbc.update("UPDATE execution SET request_body = jsonb_set(jsonb_set(request_body, '{items}', request_body->'items' || ?::jsonb), "
                + "'{maxTotalAmount}', '660000') WHERE purchase_order_id = ?",
                "[{\"itemId\":" + beanId + ",\"sku\":\"A-100\",\"optionId\":null,\"qty\":20,\"sellerName\":\"가나다 식자재\",\"unitPrice\":21000,"
                        + "\"shippingFee\":3000,\"deliverBy\":\"" + today.plusDays(2) + "\"}]", orderId);
        MALL.on("POST", ORDERS, 207, "{\"supplierOrderId\":\"SO-P\",\"status\":\"PARTIALLY_ACCEPTED\",\"accepted\":[\"A-200\"],"
                + "\"rejected\":[{\"sku\":\"A-100\",\"reason\":\"OUT_OF_STOCK\"}]}");

        sendService.runOnce(Instant.now());

        assertThat(jdbc.queryForObject("SELECT status FROM purchase_order WHERE purchase_order_id = ?", String.class, orderId)).isEqualTo("ACCEPTED");
        assertThat(jdbc.queryForObject("SELECT line_status FROM purchase_order_item WHERE purchase_order_id = ? AND item_id = ?", String.class, orderId, milkId))
                .isEqualTo("ACCEPTED");
        assertThat(jdbc.queryForObject("SELECT line_status FROM purchase_order_item WHERE purchase_order_id = ? AND item_id = ?", String.class, orderId, beanId))
                .isEqualTo("REJECTED");
        sending(orderId).andExpect(jsonPath("$.sendStatus").value("PARTIALLY_SUCCEEDED"))
                .andExpect(jsonPath("$.result.rejected[0].sku").value("A-100"));
        user(get("/api/stores/" + storeId + "/purchase-orders/needs")).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.itemId == " + milkId + ")].incomingQty").value(90000.0))
                .andExpect(jsonPath("$[?(@.itemId == " + beanId + ")].incomingQty").value(0));
    }

    @Test
    void 응답이_늦으면_결과_확인으로_두고_다시_보내지_않으며_조회로_접수를_확인한다() throws Exception {
        long orderId = approve(suggestion(hanbitId, workflowKey()));
        String key = "PURCHASE_ORDER_SEND:" + workflowKey();
        MALL.on("POST", ORDERS, 202, accepted("SO-LATE", key));
        MALL.delay("POST", ORDERS, 1300);                  // 응답 제한 1초보다 늦다
        MALL.on("GET", ORDERS, 200, "{\"orders\":[]}");    // 아직 거래처에서 못 찾음

        Instant now = Instant.now();
        sendService.runOnce(now);

        assertThat(jdbc.queryForObject("SELECT status FROM purchase_order WHERE purchase_order_id = ?", String.class, orderId)).isEqualTo("NEEDS_CHECK");
        sending(orderId).andExpect(jsonPath("$.sendStatus").value("CHECKING")).andExpect(jsonPath("$.checkCount").value(1))
                .andExpect(jsonPath("$.needsOwnerCheck").value(false));
        // 결과를 모르는 발주는 취소 · 다시 보내기를 하지 않는다
        user(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/cancel")).andExpect(status().isConflict());
        user(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/sending/retries")).andExpect(status().isConflict());
        // 결과 불명 발주도 입고 예정에 남는다 (같은 부족분으로 또 주문하지 않게)
        user(get("/api/stores/" + storeId + "/purchase-orders/needs")).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.itemId == " + milkId + ")].incomingQty").value(90000.0));

        // 다음 확인에서 거래처가 그 키로 접수한 주문을 찾음
        MALL.on("GET", ORDERS, 200, "{\"orders\":[" + accepted("SO-LATE", key) + "]}");
        sendService.runOnce(now.plus(Duration.ofMinutes(2)));

        assertThat(posts()).isEqualTo(1);   // 다시 보내지 않았다
        assertThat(lookups()).isPositive();
        assertThat(jdbc.queryForObject("SELECT status FROM purchase_order WHERE purchase_order_id = ?", String.class, orderId)).isEqualTo("ACCEPTED");
        sending(orderId).andExpect(jsonPath("$.sendStatus").value("SUCCEEDED")).andExpect(jsonPath("$.externalOrderRef").value("SO-LATE"));
    }

    @Test
    void 끝내_결과를_모르면_자동_확인을_멈추고_사장님이_주문_안_됨으로_정하면_발주를_취소한다() throws Exception {
        long orderId = approve(suggestion(hanbitId, workflowKey()));
        MALL.on("POST", ORDERS, 503, "{\"code\":\"UNAVAILABLE\"}");
        MALL.on("GET", ORDERS, 200, "{\"orders\":[]}");

        Instant now = Instant.now();
        for (int round = 0; round < 12; round++) {
            sendService.runOnce(now.plus(Duration.ofMinutes(2L * round)));
        }
        assertThat(posts()).isEqualTo(1);
        assertThat(lookups()).isEqualTo(10);   // 최대 10번만 조회한다
        sending(orderId).andExpect(jsonPath("$.sendStatus").value("CHECKING"))
                .andExpect(jsonPath("$.needsOwnerCheck").value(true))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("직접 확인")));
        // 다시 확인을 누르면 "직접 확인" 안내도 되돌린다
        user(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/sending/rechecks")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.needsOwnerCheck").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("확인하고 있어요")));

        // 다른 매장 사장님은 못 정한다
        Long other = memberRepository.save(Member.create("o" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        mvc.perform(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/sending/resolution")
                        .with(jwt().jwt(j -> j.subject(String.valueOf(other))))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"ordered\":false}"))
                .andExpect(status().isForbidden());

        resolve(orderId, "{\"ordered\":false}").andExpect(status().isOk())
                .andExpect(jsonPath("$.sendStatus").value("MANUALLY_CLOSED"))
                .andExpect(jsonPath("$.orderStatus").value("CANCELED"));
        resolve(orderId, "{\"ordered\":true}").andExpect(status().isConflict());   // 이미 정함
        assertThat(posts()).isEqualTo(1);
    }

    @Test
    void 결과를_모르는_주문을_사장님이_주문됨으로_정하면_주문한_발주가_된다() throws Exception {
        long orderId = approve(suggestion(hanbitId, workflowKey()));
        MALL.on("POST", ORDERS, 500, "{}");
        MALL.on("GET", ORDERS, 200, "{\"orders\":[]}");
        sendService.runOnce(Instant.now());

        user(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/sending/rechecks")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.checkCount").value(0));
        resolve(orderId, "{\"ordered\":true,\"externalOrderRef\":\"SO-PHONE\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.sendStatus").value("MANUALLY_CLOSED"))
                .andExpect(jsonPath("$.orderStatus").value("REQUESTED"))
                .andExpect(jsonPath("$.externalOrderRef").value("SO-PHONE"));
        assertThat(jdbc.queryForObject("SELECT external_order_ref FROM purchase_order WHERE purchase_order_id = ?", String.class, orderId))
                .isEqualTo("SO-PHONE");
    }

    @Test
    void 보내는_중_서버가_멈춘_발주는_실패가_아니라_결과_확인으로_돌린다() throws Exception {
        long orderId = approve(suggestion(hanbitId, workflowKey()));
        jdbc.update("UPDATE execution SET exec_status = 'RUNNING', executed_at = now() - interval '20 minutes' WHERE purchase_order_id = ?", orderId);
        MALL.on("GET", ORDERS, 200, "{\"orders\":[]}");

        sendService.runOnce(Instant.now());

        assertThat(posts()).isZero();   // 이미 나갔을 수 있어 다시 보내지 않는다
        assertThat(jdbc.queryForObject("SELECT exec_status FROM execution WHERE purchase_order_id = ?", String.class, orderId)).isEqualTo("CHECKING");
        assertThat(jdbc.queryForObject("SELECT status FROM purchase_order WHERE purchase_order_id = ?", String.class, orderId)).isEqualTo("NEEDS_CHECK");
    }

    @Test
    void 승인_발주가_아니면_보내기_상태가_없다() throws Exception {
        String body = user(post("/api/stores/" + storeId + "/purchase-orders").contentType(MediaType.APPLICATION_JSON)
                .content("{\"supplierName\":\"동네상회\",\"lines\":[{\"itemId\":" + milkId + ",\"quantity\":1,\"unitsPerOrder\":1000,\"unitPrice\":2600,\"productName\":\"우유 1L\"}]}"))
                .andReturn().getResponse().getContentAsString();
        Number manualId = JsonPath.read(body, "$.id");
        sending(manualId.longValue()).andExpect(status().isNotFound());
    }

    // ---- #411 리뷰 보완 ----

    @Test
    void 상품을_확인한_다음_날_승인해도_그만큼_도착_기한을_미뤄_보낸다() throws Exception {
        // 어제 확인: 우유 오늘 도착. 오늘 승인하면 도착 기한은 내일 (오늘 + 배송 기간)
        LocalDate yesterday = today.minusDays(1);
        long orderId = approve(suggestion(hanbitId, workflowKey(), yesterday, yesterday.atTime(10, 0).atZone(KST).toOffsetDateTime()));
        String request = jdbc.queryForObject("SELECT request_body::text FROM execution WHERE purchase_order_id = ?", String.class, orderId);
        assertThat(JsonPath.<String>read(request, "$.items[0].deliverBy")).isEqualTo(today.plusDays(1).toString());
        assertThat(JsonPath.<String>read(request, "$.orderMethod")).isEqualTo("API");
        assertThat(jdbc.queryForObject("SELECT expected_arrival::text FROM purchase_order WHERE purchase_order_id = ?", String.class, orderId))
                .isEqualTo(today.plusDays(1).toString());

        MALL.on("POST", ORDERS, 202, accepted("SO-NEXT", "PURCHASE_ORDER_SEND:" + workflowKey()));
        sendService.runOnce(Instant.now());

        assertThat(posts()).isEqualTo(1);   // 늦은 도착(ARRIVAL_LATE)으로 막지 않았다
        assertThat(jdbc.queryForObject("SELECT status FROM purchase_order WHERE purchase_order_id = ?", String.class, orderId)).isEqualTo("ACCEPTED");
    }

    @Test
    void 거래처가_429면_다시_보낼_수_있고_408이면_결과를_확인한다() throws Exception {
        long orderId = approve(suggestion(hanbitId, workflowKey()));
        MALL.on("POST", ORDERS, 429, "{\"code\":\"TOO_MANY_REQUESTS\"}");
        sendService.runOnce(Instant.now());
        sending(orderId).andExpect(jsonPath("$.sendStatus").value("FAILED")).andExpect(jsonPath("$.retryable").value(true))
                .andExpect(jsonPath("$.orderStatus").value("READY_TO_SEND"));

        user(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/sending/retries")).andExpect(status().isAccepted());
        MALL.on("POST", ORDERS, 408, "{\"code\":\"REQUEST_TIMEOUT\"}");
        MALL.on("GET", ORDERS, 200, "{\"orders\":[]}");
        sendService.runOnce(Instant.now());
        sending(orderId).andExpect(jsonPath("$.sendStatus").value("CHECKING")).andExpect(jsonPath("$.orderStatus").value("NEEDS_CHECK"));
        assertThat(posts()).isEqualTo(2);   // 429 한 번 + 다시 보내기 한 번. 408 뒤에는 다시 보내지 않는다
    }

    @Test
    void 보내는_중에는_취소할_수_없고_작업이_끝낸_뒤의_결과_정하기는_409() throws Exception {
        long orderId = approve(suggestion(hanbitId, workflowKey()));
        jdbc.update("UPDATE execution SET exec_status = 'RUNNING', executed_at = now() WHERE purchase_order_id = ?", orderId);
        user(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/cancel")).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT exec_status FROM execution WHERE purchase_order_id = ?", String.class, orderId)).isEqualTo("RUNNING");

        // 작업이 접수를 반영해 끝낸 실행에는 사장님 결과 정하기가 덮어쓰지 않는다
        jdbc.update("UPDATE execution SET exec_status = 'SUCCEEDED' WHERE purchase_order_id = ?", orderId);
        resolve(orderId, "{\"ordered\":false}").andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT status FROM purchase_order WHERE purchase_order_id = ?", String.class, orderId)).isEqualTo("READY_TO_SEND");
    }

    @Test
    void 결과_확인_중_입고를_먼저_확정했으면_접수를_찾아도_실행만_성공으로_남기지_않는다() throws Exception {
        long orderId = approve(suggestion(hanbitId, workflowKey()));
        String key = "PURCHASE_ORDER_SEND:" + workflowKey();
        MALL.on("POST", ORDERS, 503, "{}");
        MALL.on("GET", ORDERS, 200, "{\"orders\":[]}");
        Instant now = Instant.now();
        sendService.runOnce(now);
        // 결과를 모르는 사이 물건 일부가 와서 우유 50팩을 입고 확정 → 발주 PARTIALLY_RECEIVED
        Long milkLine = jdbc.queryForObject("SELECT purchase_order_item_id FROM purchase_order_item WHERE purchase_order_id = ? AND item_id = ?",
                Long.class, orderId, milkId);
        user(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/receipts").contentType(MediaType.APPLICATION_JSON)
                .content("{\"lines\":[{\"purchaseOrderItemId\":" + milkLine + ",\"arrivedQty\":50,\"normalQty\":50}]}"))
                .andExpect(status().isCreated());

        MALL.on("GET", ORDERS, 200, "{\"orders\":[" + accepted("SO-FOUND", key) + "]}");
        sendService.runOnce(now.plus(Duration.ofMinutes(2)));

        sending(orderId).andExpect(jsonPath("$.sendStatus").value("CHECKING"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("SO-FOUND")));
        assertThat(jdbc.queryForObject("SELECT status FROM purchase_order WHERE purchase_order_id = ?", String.class, orderId)).isEqualTo("PARTIALLY_RECEIVED");
        assertThat(jdbc.queryForObject("SELECT external_ref FROM execution WHERE purchase_order_id = ?", String.class, orderId)).isNull();
    }

    // ---- 도우미 ----

    /**
     * 이 매장 발주를 거래처에 보낸 횟수 · 키로 찾은 횟수. 보내기 · 확인 작업은 매장을 가리지 않아 다른 테스트가 남긴 실행도 같은 가짜 서버에 보내므로
     * 이 매장 키(PURCHASE_ORDER_SEND:purchase:store:{storeId}:…)로만 센다
     */
    private long posts() {
        return MALL.idempotencyKeys.stream().filter(k -> k.contains("store:" + storeId + ":")).count();   // Idempotency-Key 는 보내기에만 붙는다
    }

    private long lookups() {
        return MALL.calls.stream().filter(c -> c.startsWith("GET " + ORDERS + "?"))
                .filter(c -> c.contains("store:" + storeId + ":") || c.contains("store%3A" + storeId + "%3A")).count();
    }

    /** 우유 발주 제안의 업무 키 (품목 단위, #463) */
    private String workflowKey() {
        return "purchase:store:" + storeId + ":item:" + milkId + ":0";
    }

    private void catalog(long milkPrice, long beanPrice) {
        MALL.on("GET", CATALOG, 200, "{\"supplierId\":\"SUP-A\",\"supplierName\":\"가나다 식자재\",\"products\":["
                + "{\"sku\":\"A-100\",\"name\":\"원두 (브라질 산토스)\",\"unit\":\"g\",\"packSize\":1000,\"unitPrice\":" + beanPrice + ",\"leadTimeDays\":2,\"shippingFee\":3000,\"inStock\":true},"
                + "{\"sku\":\"A-200\",\"name\":\"우유 1L\",\"unit\":\"ml\",\"packSize\":1000,\"unitPrice\":" + milkPrice + ",\"leadTimeDays\":1,\"shippingFee\":3000,\"inStock\":true}]}");
    }

    private String accepted(String orderNo, String key) {
        return "{\"supplierOrderId\":\"" + orderNo + "\",\"status\":\"ACCEPTED\",\"idempotencyKey\":\"" + key + "\",\"expectedArrivalDate\":\"" + today.plusDays(2) + "\"}";
    }

    /** 발주 제안 저장이 남기는 모양의 우유 추천안 (contracts/purchase-suggest/suggestion.request.json + 후보 번호): 그 거래처 지정 상품 A-200 90개 */
    private long suggestion(Long supplierId, String workflowKey) {
        return suggestion(supplierId, workflowKey, today, OffsetDateTime.now(KST));
    }

    /** checkedOn 에 상품을 확인한 추천안 (도착 예정일 = 확인한 날 + 배송 기간 1일) */
    private long suggestion(Long supplierId, String workflowKey, LocalDate checkedOn, OffsetDateTime checkedAt) {
        Map<String, Object> candidate = new LinkedHashMap<>();
        candidate.put("candidateId", "C1");
        candidate.put("supplierId", supplierId);
        candidate.put("mallKey", null);
        candidate.put("productRef", "A-200");
        candidate.put("productName", "우유 1L");
        candidate.put("optionId", null);
        candidate.put("sellerName", "가나다 식자재");
        candidate.put("qty", 90);
        candidate.put("unitsPerOrder", "1000");
        candidate.put("unitPrice", 2600);
        candidate.put("shippingFee", 3000);
        candidate.put("expectedArrival", checkedOn.plusDays(1).toString());
        candidate.put("checkedAt", checkedAt.toString());
        candidate.put("alternative", null);
        candidate.put("lineAmount", "234000");
        candidate.put("totalAmount", "237000");
        Map<String, Object> designated = new LinkedHashMap<>();
        designated.put("supplierId", supplierId);
        designated.put("productRef", "A-200");
        designated.put("outcome", "OK");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("itemId", milkId);
        payload.put("designated", designated);
        payload.put("candidates", List.of(candidate));
        Map<String, Object> evidence = Map.of("need", Map.of("itemId", milkId), "dropped", List.of());
        return suggestionRepository.saveAndFlush(Suggestion.createByAi(storeId, workflowKey, 1, null, SuggestionType.PURCHASE, 50,
                "우유 발주", null, payload, evidence, Map.of(), today, null)).getId();
    }

    /** 승인 → 만든 발주 번호 */
    private long approve(long suggestionId) throws Exception {
        String body = user(post("/api/stores/" + storeId + "/purchase-orders/suggestions/" + suggestionId + "/decisions")
                .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVED\",\"candidateId\":\"C1\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.<Number>read(body, "$.purchaseOrder.id").longValue();
    }

    private Long item(String name, ItemUnit unit, String purchaseUnit, Long supplierId) {
        InventoryItem item = inventoryItemRepository.save(InventoryItem.create(storeId, name, ItemType.INGREDIENT, null, unit, purchaseUnit,
                new BigDecimal("1000")));
        item.applyPolicy(new BigDecimal("30000"), new BigDecimal("116000"), Map.of());
        item.changePurchaseSetting(supplierId, null);
        Long id = inventoryItemRepository.saveAndFlush(item).getId();
        inventoryStockCountRepository.save(InventoryStockCount.initial(storeId, id, new BigDecimal("20000"),
                Instant.now().minus(Duration.ofDays(1)).truncatedTo(ChronoUnit.HOURS), null));
        return id;
    }

    private ResultActions sending(long orderId) throws Exception {
        return user(get("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/sending"));
    }

    private ResultActions resolve(long orderId, String body) throws Exception {
        return user(post("/api/stores/" + storeId + "/purchase-orders/" + orderId + "/sending/resolution")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions user(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }
}
