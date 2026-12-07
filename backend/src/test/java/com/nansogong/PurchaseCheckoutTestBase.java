package com.nansogong;

import java.util.ArrayList;
import tools.jackson.databind.JsonNode;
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
import org.junit.jupiter.api.BeforeEach;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 쇼핑몰 주문서 만들기 · 결제 확인 테스트 공통 (#408). 매장 · 한빛커피유통(API 주 거래처) · 품목 3개를 만들고,
 * 발주 제안 저장(#463)이 남기는 모양의 추천안을 승인해 새벽곳간 주문 대기를 만든다. AI · 쇼핑몰은 부르지 않는다.
 * 후보 (배송비 3,000): 우유 9개 × 25,000 = 225,000 (B-3101 · OPT-B "기본") / 원두 10개 × 20,000 = 200,000 (B-5001 · OPT-A "홀빈")
 * → 새벽곳간 주문 대기 상한 431,000
 */
@SpringBootTest(properties = {"app.inventory.deduct-job-enabled=false", "app.purchase.send-job-enabled=false",
        "app.purchase.checkout-job-enabled=false", "app.internal.token=test-internal-token"})
@Import(TestcontainersConfig.class)
abstract class PurchaseCheckoutTestBase {

    protected static final ZoneId KST = ZoneId.of("Asia/Seoul");
    protected static final JsonMapper JSON = JsonMapper.builder().build();
    /** 새벽곳간 연결 토큰 교환을 받는 가짜 쇼핑몰 · 명령을 받는 가짜 실행기. 모든 주문서 테스트가 같은 서버 · 같은 Spring 문맥을 쓴다 */
    protected static final FakeMallConnect MALL = new FakeMallConnect();
    protected static final FakeExecutor EXECUTOR = new FakeExecutor();
    protected static final FakeAiService AI = new FakeAiService();

    @DynamicPropertySource
    static void checkoutProperties(DynamicPropertyRegistry registry) {
        MALL.register(registry);
        // 목록 설정은 한 칸만 덮어도 목록 전체가 바뀐다 → 한바구니도 다시 넣는다
        registry.add("app.purchase.partner-malls[1].key", () -> "hanbaguni");
        registry.add("app.purchase.partner-malls[1].name", () -> "한바구니");
        registry.add("app.purchase.partner-malls[1].base-url", () -> "http://hanbaguni.test");
        EXECUTOR.register(registry);
        registry.add("app.ai-service.base-url", AI::baseUrl);
        registry.add("app.ai-service.token", () -> "checkout-ai-token");
    }

    @Autowired protected WebApplicationContext context;
    @Autowired protected MemberRepository memberRepository;
    @Autowired protected StoreRepository storeRepository;
    @Autowired protected InventoryItemRepository inventoryItemRepository;
    @Autowired protected InventoryStockCountRepository inventoryStockCountRepository;
    @Autowired protected PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired protected SuggestionRepository suggestionRepository;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected PlatformTransactionManager transactionManager;

    protected MockMvc mvc;
    protected TransactionTemplate tx;
    protected Long memberId, storeId, hanbitId, milkId, beanId, syrupId;
    protected String orders;
    protected final LocalDate arrival = LocalDate.now(KST).plusDays(1);

    @BeforeEach
    void setUpStore() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        tx = new TransactionTemplate(transactionManager);
        memberId = member();
        storeId = storeRepository.save(Store.create(memberId, "%09d8".formatted(memberId), "주문서카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        hanbitId = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.register(storeId, "한빛커피유통", PurchaseOrderChannel.API, "02-000-0000", 1)).getId();
        milkId = item("우유", ItemUnit.ML, "팩");
        beanId = item("원두", ItemUnit.G, "봉");
        syrupId = item("바닐라시럽", ItemUnit.ML, "병");
        orders = "/api/stores/" + storeId + "/purchase-orders";
        EXECUTOR.reset();
        AI.reset();
    }

    /** 새벽곳간을 '난소공과 연결하기'로 연결한다 (#465 흐름 그대로, 가짜 쇼핑몰이 토큰을 준다) */
    protected void connectSaebyeok() throws Exception {
        ObjectNode body = (ObjectNode) JSON.readTree(Files.readString(Path.of("../contracts/mall-connect/token.response.json")));
        body.put("accessToken", "mall-token-" + storeId);
        body.put("expiresAt", Instant.now().plus(7, ChronoUnit.DAYS).toString());
        MALL.reply(200, JSON.writeValueAsString(body));
        String base = "/api/stores/" + storeId + "/integrations/malls/saebyeok";
        String started = user(post(base + "/connect-requests")).andReturn().getResponse().getContentAsString();
        String url = JSON.readTree(started).get("authorizeUrl").asString();
        String state = URLDecoder.decode(UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst("state"), StandardCharsets.UTF_8);
        user(post(base + "/connections").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("state", state, "code", "c-" + storeId))));
    }

    /** 새벽곳간 주문 대기 (우유 · 원두 두 줄). @return 주문 대기 발주 번호 */
    protected long saebyeokQueue() throws Exception {
        long queueId = JsonPath.<Number>read(approve(suggestion(milkId, mall("saebyeok", "B-3101", "냉장 우유 1L x 10개", "OPT-B", "기본", 9, "10000", 25000)))
                .andReturn().getResponse().getContentAsString(), "$.purchaseOrder.id").longValue();
        approve(suggestion(beanId, mall("saebyeok", "B-5001", "원두 1kg", "OPT-A", "홀빈", 10, "1000", 20000)));
        return queueId;
    }

    /** 승인 하나로 주문 대기에 줄 하나를 더한다. @return 그 줄의 발주 번호 */
    protected long approveMall(Long itemId, String mallKey, String ref, String optionId, String optionName) throws Exception {
        return JsonPath.<Number>read(approve(suggestion(itemId, mall(mallKey, ref, "상품 " + ref, optionId, optionName, 2, "1000", 10000)))
                .andReturn().getResponse().getContentAsString(), "$.purchaseOrder.id").longValue();
    }

    protected Map<String, Object> mall(String mallKey, String ref, String name, String optionId, String optionName, int qty, String units, long price) {
        long line = qty * price;
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("candidateId", "C1");
        c.put("supplierId", null);
        c.put("mallKey", mallKey);
        c.put("productRef", ref);
        c.put("productName", name);
        c.put("optionId", optionId);
        c.put("optionName", optionName);
        c.put("sellerName", mallKey.equals("saebyeok") ? "새벽곳간" : "한바구니");
        c.put("qty", qty);
        c.put("unitsPerOrder", units);
        c.put("unitPrice", price);
        c.put("shippingFee", 3000);
        c.put("expectedArrival", arrival.toString());
        c.put("checkedAt", OffsetDateTime.now(KST).toString());
        c.put("alternative", Map.of("reason", "OUT_OF_STOCK", "designatedProductRef", "A-900"));
        c.put("lineAmount", String.valueOf(line));
        c.put("totalAmount", String.valueOf(line + 3000));
        return c;
    }

    /** 발주 제안 저장이 남기는 추천안 (후보 하나 C1) */
    protected long suggestion(Long itemId, Map<String, Object> candidate) {
        Map<String, Object> designated = new LinkedHashMap<>();
        designated.put("supplierId", hanbitId);
        designated.put("productRef", "A-900");
        designated.put("outcome", "OUT_OF_STOCK");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("itemId", itemId);
        payload.put("designated", designated);
        payload.put("candidates", List.of(candidate));
        String key = "purchase:store:" + storeId + ":item:" + itemId + ":" + UUID.randomUUID().toString().substring(0, 8);
        return suggestionRepository.saveAndFlush(Suggestion.createByAi(storeId, key, 1, null, SuggestionType.PURCHASE, 50, "발주", null,
                payload, Map.of("need", Map.of("itemId", itemId), "dropped", List.of()), Map.of(), LocalDate.now(), null)).getId();
    }

    protected ResultActions approve(long suggestionId) throws Exception {
        return user(post(orders + "/suggestions/" + suggestionId + "/decisions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"APPROVED\",\"candidateId\":\"C1\"}"));
    }

    protected long lineOf(long purchaseOrderId, long itemId) {
        return jdbc.queryForObject("SELECT purchase_order_item_id FROM purchase_order_item WHERE purchase_order_id = ? AND item_id = ?",
                Long.class, purchaseOrderId, itemId);
    }

    protected String orderStatus(long purchaseOrderId) {
        return jdbc.queryForObject("SELECT status FROM purchase_order WHERE purchase_order_id = ?", String.class, purchaseOrderId);
    }

    protected Long item(String name, ItemUnit unit, String purchaseUnit) {
        InventoryItem item = inventoryItemRepository.save(InventoryItem.create(storeId, name, ItemType.INGREDIENT, null, unit, purchaseUnit,
                new BigDecimal("1000")));
        item.applyPolicy(new BigDecimal("30000"), new BigDecimal("116000"), Map.of());
        item.changePurchaseSetting(hanbitId, null);
        Long id = inventoryItemRepository.saveAndFlush(item).getId();
        inventoryStockCountRepository.save(InventoryStockCount.initial(storeId, id, new BigDecimal("20000"),
                Instant.now().minus(Duration.ofDays(1)).truncatedTo(ChronoUnit.HOURS), null));
        return id;
    }

    protected Long member() {
        return memberRepository.save(Member.create("c" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
    }

    protected ResultActions user(MockHttpServletRequestBuilder request) throws Exception {
        return as(memberId, request);
    }

    protected ResultActions as(Long member, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(member)))));
    }
    // ---- 주문서 결과 도우미 (#408) ----

    protected record Sent(long queueId, JsonNode command, String token) {}


    /** 이 매장으로 보낸 마지막 명령 (30초 작업이 다른 테스트 매장의 명령도 보낼 수 있어 매장으로 거른다) */
    protected Sent lastSent(long queueId) {
        List<FakeExecutor.Received> mine = receivedFor(storeId);
        FakeExecutor.Received received = mine.get(mine.size() - 1);
        return new Sent(queueId, JSON.readTree(received.body()), received.token());
    }

    protected List<FakeExecutor.Received> receivedFor(Long store) {
        return EXECUTOR.received.stream().filter(r -> JSON.readTree(r.body()).get("storeId").asLong() == store).toList();
    }

    protected Map<String, Object> paidResult(Sent list, String checkoutId, long paid) {
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("orderNo", "ORD-" + checkoutId);
        order.put("checkoutId", checkoutId);
        order.put("orderStatus", "ORDERED");
        order.put("paymentStatus", "PAID");
        order.put("deliveryStatus", "PREPARING");
        order.put("orderedAt", java.time.OffsetDateTime.now(KST).withNano(0).toString());
        order.put("paidAmount", paid);
        order.put("items", List.of());
        Map<String, Object> other = new LinkedHashMap<>(order);
        other.put("orderNo", "ORD-OTHER");
        other.put("checkoutId", "CK-OTHER");
        return resultOf(list, "SUCCEEDED", null, Map.of("orders", List.of(other, order)));
    }

    protected Sent checkout() throws Exception {
        connectSaebyeok();
        long queueId = saebyeokQueue();
        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isCreated());
        return lastSent(queueId);
    }

    protected ResultActions result(Sent sent, Map<String, Object> body) throws Exception {
        return mvc.perform(post("/executor/commands/" + sent.command().get("commandId").asString() + "/result")
                .header("X-Command-Token", sent.token())
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body)));
    }

    /** 주문서 만듦. excludedProduct 가 있으면 그 상품은 EXCLUDED(품절) */
    protected Map<String, Object> checkoutResult(Sent sent, long totalAmount, String excludedProduct) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (JsonNode item : sent.command().get("payload").get("items")) {
            Map<String, Object> line = new LinkedHashMap<>();
            boolean excluded = item.get("productId").asString().equals(excludedProduct);
            line.put("productId", item.get("productId").asString());
            line.put("optionId", item.get("optionId").asString());
            line.put("qty", item.get("qty").asInt());
            line.put("status", excluded ? "EXCLUDED" : "INCLUDED");
            line.put("reason", excluded ? "OUT_OF_STOCK" : null);
            items.add(line);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("checkoutId", "CK-" + sent.queueId());
        data.put("checkoutUrl", FakeMallConnect.BROWSER_BASE_URL + "/order/checkout/CK-" + sent.queueId());
        data.put("checkoutExpiresAt", java.time.OffsetDateTime.now(KST).plusMinutes(30).withNano(0).toString());
        data.put("totalAmount", totalAmount);
        data.put("shippingFee", 3000);
        data.put("items", items);
        return resultOf(sent, "SUCCEEDED", null, data);
    }

    protected Map<String, Object> failure(Sent sent, String status, String errorCode) {
        return resultOf(sent, status, errorCode, null);
    }

    protected Map<String, Object> resultOf(Sent sent, String status, String errorCode, Map<String, Object> data) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("commandId", sent.command().get("commandId").asString());
        body.put("storeId", storeId);
        body.put("type", sent.command().get("type").asString());
        body.put("status", status);
        body.put("errorCode", errorCode);
        body.put("finishedAt", java.time.OffsetDateTime.now(KST).withNano(0).toString());
        body.put("data", data);
        return body;
    }

    protected String ctx(long queueId) {
        return jdbc.queryForObject("SELECT runtime_context::text FROM execution WHERE purchase_order_id = ? ORDER BY execution_id DESC LIMIT 1", String.class, queueId);
    }

    protected static Object read(String json, String path) {
        return JsonPath.read(json, path);
    }
}
