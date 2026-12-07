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
import com.nansogong.service.PurchaseOrderService;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 쇼핑몰별 주문 대기 흐름 (#464 · #457 결정 6): 쇼핑몰 후보를 승인 → 쇼핑몰별 주문 대기에 줄로 모임 → 조회 → 품목 빼기.
 * 추천안은 발주 제안 저장(#463)이 남기는 모양 그대로 DB 에 넣고 시작한다. AI · 쇼핑몰은 부르지 않는다.
 *
 * 매장: 한빛커피유통(API, 주 거래처). 제휴몰은 application.yml 의 새벽곳간(saebyeok) · 한바구니(hanbaguni).
 * 후보 (배송비 3,000): 우유 새벽곳간 9개 × 25,000 = 225,000 / 원두 새벽곳간 10개 × 20,000 = 200,000 / 시럽 한바구니 4개 × 12,000 = 48,000
 * / 우유 한빛 90개 × 2,600 = 234,000
 */
@SpringBootTest(properties = "app.inventory.deduct-job-enabled=false")
@Import(TestcontainersConfig.class)
class PurchaseQueueFlowTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired InventoryStockCountRepository inventoryStockCountRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired SuggestionRepository suggestionRepository;
    @Autowired PurchaseOrderService purchaseOrderService;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    MockMvc mvc;
    Long memberId, storeId, hanbitId, milkId, beanId, syrupId;
    String orders;
    final LocalDate arrival = LocalDate.now(KST).plusDays(1);

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = member();
        storeId = storeRepository.save(Store.create(memberId, "%09d7".formatted(memberId), "주문대기카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        hanbitId = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.register(storeId, "한빛커피유통", PurchaseOrderChannel.API, "02-000-0000", 1)).getId();
        milkId = item("우유", ItemUnit.ML, "팩");
        beanId = item("원두", ItemUnit.G, "봉");
        syrupId = item("바닐라시럽", ItemUnit.ML, "병");
        orders = "/api/stores/" + storeId + "/purchase-orders";
    }

    @Test
    void 쇼핑몰_후보를_승인하면_쇼핑몰별_주문_대기에_줄로_모이고_보내기_실행_요청은_없다() throws Exception {
        String milk = approve(suggestion(milkId, mall("saebyeok", "B-3101", "냉장 우유 1L x 10개", 9, "10000", 25000), null))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.purchaseOrder.status").value("READY_TO_SEND"))
                .andExpect(jsonPath("$.purchaseOrder.orderMethod").value("BROWSER"))
                .andExpect(jsonPath("$.purchaseOrder.totalAmount").value(228000))
                .andReturn().getResponse().getContentAsString();
        long queueId = JsonPath.<Number>read(milk, "$.purchaseOrder.id").longValue();
        long milkApproval = JsonPath.<Number>read(milk, "$.approvalId").longValue();

        // 같은 쇼핑몰의 다른 품목 → 같은 주문 대기에 줄 하나 더, 금액 상한 = 후보 금액(단독 배송비 포함)의 합
        approve(suggestion(beanId, mall("saebyeok", "B-5001", "원두 1kg", 10, "1000", 20000), null)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.purchaseOrder.id").value(queueId))
                .andExpect(jsonPath("$.purchaseOrder.lines.length()").value(2))
                .andExpect(jsonPath("$.purchaseOrder.subtotal").value(425000))
                .andExpect(jsonPath("$.purchaseOrder.shippingFee").value(6000))
                .andExpect(jsonPath("$.purchaseOrder.totalAmount").value(431000));
        // 다른 쇼핑몰 → 따로
        approve(suggestion(syrupId, mall("hanbaguni", "H-7001", "바닐라시럽 1L", 4, "1000", 12000), null)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.purchaseOrder.supplierName").value("한바구니"));

        // 주문 대기 발주에는 승인이 없고 줄마다 있다. 보내기 실행 요청은 만들지 않는다 ([주문서 만들기], #408)
        assertThat(jdbc.queryForObject("SELECT approval_id FROM purchase_order WHERE purchase_order_id = ?", Long.class, queueId)).isNull();
        Map<String, Object> line = jdbc.queryForMap("SELECT approval_id, shipping_fee FROM purchase_order_item WHERE purchase_order_id = ? AND item_id = ?",
                queueId, milkId);
        assertThat(((Number) line.get("approval_id")).longValue()).isEqualTo(milkApproval);
        assertThat((BigDecimal) line.get("shipping_fee")).isEqualByComparingTo("3000");
        // 주문서 명령(optionName)의 재료: 줄의 옵션 사본에 옵션 이름도 둔다 (#408)
        assertThat(jdbc.queryForObject("SELECT product_options->>'optionName' FROM purchase_order_item WHERE purchase_order_id = ? AND item_id = ?",
                String.class, queueId, milkId)).isEqualTo("기본");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM execution WHERE store_id = ?", Integer.class, storeId)).isZero();

        // 주문 대기 목록: 쇼핑몰별, 먼저 만든 순
        user(get(orders + "/queues")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].purchaseOrderId").value(queueId))
                .andExpect(jsonPath("$[0].supplierName").value("새벽곳간"))
                .andExpect(jsonPath("$[0].mallKey").value("saebyeok"))
                .andExpect(jsonPath("$[0].lines.length()").value(2))
                .andExpect(jsonPath("$[0].lines[0].itemName").value("우유"))
                .andExpect(jsonPath("$[0].lines[0].approvalId").value(milkApproval))
                .andExpect(jsonPath("$[0].lines[0].optionId").value("OPT-B"))
                .andExpect(jsonPath("$[0].lines[0].lineAmount").value(225000))
                .andExpect(jsonPath("$[0].lines[0].shippingFee").value(3000))
                .andExpect(jsonPath("$[0].itemsAmount").value(425000))
                .andExpect(jsonPath("$[0].maxTotalAmount").value(431000))
                .andExpect(jsonPath("$[1].mallKey").value("hanbaguni"))
                .andExpect(jsonPath("$[1].maxTotalAmount").value(51000));

        // 주문 대기에 들어간 순간부터 입고 예정 (우유 9팩 × 10,000ml)
        assertThat(purchaseOrderService.incomingQtyOf(storeId, List.of(milkId)).get(milkId)).isEqualByComparingTo("90000");
    }

    @Test
    void 승인이_잠금을_기다리는_사이_주문_대기가_취소되면_취소는_그대로고_새_주문_대기에_넣는다() throws Exception {
        long queueId = JsonPath.<Number>read(approve(suggestion(milkId, mall("saebyeok", "B-3101", "냉장 우유 1L x 10개", 9, "10000", 25000), null))
                .andReturn().getResponse().getContentAsString(), "$.purchaseOrder.id").longValue();
        long bean = suggestion(beanId, mall("saebyeok", "B-5001", "원두 1kg", 10, "1000", 20000), null);

        // 다른 요청이 주문 대기를 잠근 채 취소하는 중: 원두 승인이 그 잠금을 기다리는 사이 취소를 커밋한다
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch approvalWaiting = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> canceling = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                jdbc.queryForObject("SELECT purchase_order_id FROM purchase_order WHERE purchase_order_id = ? FOR UPDATE", Long.class, queueId);
                locked.countDown();
                await(approvalWaiting);
                jdbc.update("UPDATE purchase_order_item SET line_status = 'CLOSED_REMAINING', close_reason = '발주 취소' WHERE purchase_order_id = ?", queueId);
                jdbc.update("UPDATE purchase_order SET status = 'CANCELED' WHERE purchase_order_id = ?", queueId);
            }));
            await(locked);
            Future<String> approving = pool.submit(() -> approve(bean).andReturn().getResponse().getContentAsString());
            waitUntilBlockedOnLock();
            approvalWaiting.countDown();
            canceling.get();

            long newQueue = JsonPath.<Number>read(approving.get(), "$.purchaseOrder.id").longValue();
            assertThat(newQueue).isNotEqualTo(queueId);
        } finally {
            pool.shutdownNow();
        }
        // 취소한 주문 대기는 취소 그대로, 원두 줄은 붙지 않았다
        assertThat(jdbc.queryForObject("SELECT status FROM purchase_order WHERE purchase_order_id = ?", String.class, queueId)).isEqualTo("CANCELED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM purchase_order_item WHERE purchase_order_id = ?", Integer.class, queueId)).isEqualTo(1);
        user(get(orders + "/queues")).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].lines[0].itemName").value("원두"));
    }

    @Test
    void 같은_결정을_다시_보내거나_동시에_승인해도_줄은_승인마다_하나_주문_대기는_쇼핑몰마다_하나다() throws Exception {
        long milk = suggestion(milkId, mall("saebyeok", "B-3101", "냉장 우유 1L x 10개", 9, "10000", 25000), null);
        long bean = suggestion(beanId, mall("saebyeok", "B-5001", "원두 1kg", 10, "1000", 20000), null);

        // 두 품목을 동시에 승인
        CountDownLatch ready = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<Integer>> calls = List.of(milk, bean).stream().<Callable<Integer>>map(id -> () -> {
                ready.await();
                return approve(id).andReturn().getResponse().getStatus();
            }).toList();
            List<Future<Integer>> results = new ArrayList<>();
            for (Callable<Integer> call : calls) {
                results.add(pool.submit(call));
            }
            ready.countDown();
            for (Future<Integer> result : results) {
                assertThat(result.get()).isEqualTo(201);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM purchase_order WHERE store_id = ?", Integer.class, storeId)).isEqualTo(1);

        // 같은 결정을 다시: 200 + 같은 주문 대기, 줄은 그대로 둘
        long queueId = jdbc.queryForObject("SELECT purchase_order_id FROM purchase_order WHERE store_id = ?", Long.class, storeId);
        approve(milk).andExpect(status().isOk()).andExpect(jsonPath("$.purchaseOrder.id").value(queueId));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM purchase_order_item WHERE purchase_order_id = ?", Integer.class, queueId)).isEqualTo(2);
    }

    @Test
    void 품목을_빼면_입고_예정과_금액이_줄고_마지막_품목을_빼면_발주가_취소되고_다음_승인은_새_주문_대기다() throws Exception {
        long milkSuggestion = suggestion(milkId, mall("saebyeok", "B-3101", "냉장 우유 1L x 10개", 9, "10000", 25000), null);
        long queueId = JsonPath.<Number>read(approve(milkSuggestion).andReturn().getResponse().getContentAsString(), "$.purchaseOrder.id").longValue();
        approve(suggestion(beanId, mall("saebyeok", "B-5001", "원두 1kg", 10, "1000", 20000), null)).andExpect(status().isCreated());
        long milkLine = lineOf(queueId, milkId);
        long beanLine = lineOf(queueId, beanId);

        remove(queueId, milkLine).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY_TO_SEND"))
                .andExpect(jsonPath("$.subtotal").value(200000))
                .andExpect(jsonPath("$.shippingFee").value(3000))
                .andExpect(jsonPath("$.totalAmount").value(203000))
                .andExpect(jsonPath("$.lines[0].lineStatus").value("CLOSED_REMAINING"))
                .andExpect(jsonPath("$.lines[0].closeReason").value("주문 대기에서 뺌"));
        assertThat(purchaseOrderService.incomingQtyOf(storeId, List.of(milkId))).doesNotContainKey(milkId);
        user(get(orders + "/queues")).andExpect(jsonPath("$[0].lines.length()").value(1))
                .andExpect(jsonPath("$[0].maxTotalAmount").value(203000));
        // 이미 뺀 품목을 다시 빼면 그대로
        remove(queueId, milkLine).andExpect(status().isOk()).andExpect(jsonPath("$.totalAmount").value(203000));
        // 승인 기록은 그대로 둔다 (다음 발주 신청은 새 업무 키)
        assertThat(jdbc.queryForObject("SELECT status FROM suggestion WHERE suggestion_id = ?", String.class, milkSuggestion)).isEqualTo("APPROVED");

        // 마지막 품목을 빼면 발주 취소, 주문 대기 목록에서 사라진다
        remove(queueId, beanLine).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));
        user(get(orders + "/queues")).andExpect(jsonPath("$.length()").value(0));
        remove(queueId, beanLine).andExpect(status().isOk());

        // 그 뒤 같은 쇼핑몰 승인은 새 주문 대기를 만든다
        String key = "purchase:store:" + storeId + ":item:" + milkId + ":" + milkSuggestion;
        approve(suggestion(milkId, mall("saebyeok", "B-3101", "냉장 우유 1L x 10개", 9, "10000", 25000), key)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.purchaseOrder.id").value(org.hamcrest.Matchers.not((int) queueId)))
                .andExpect(jsonPath("$.purchaseOrder.totalAmount").value(228000));
    }

    @Test
    void 연동_거래처_후보는_지금처럼_승인_발주와_보내기_실행_요청을_만들고_주문_대기에_넣지_않는다() throws Exception {
        String body = approve(suggestion(milkId, hanbit(), null)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.purchaseOrder.orderMethod").value("API"))
                .andReturn().getResponse().getContentAsString();
        long orderId = JsonPath.<Number>read(body, "$.purchaseOrder.id").longValue();
        long approvalId = JsonPath.<Number>read(body, "$.approvalId").longValue();

        assertThat(jdbc.queryForObject("SELECT approval_id FROM purchase_order WHERE purchase_order_id = ?", Long.class, orderId)).isEqualTo(approvalId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM execution WHERE purchase_order_id = ?", Integer.class, orderId)).isEqualTo(1);
        user(get(orders + "/queues")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        // 주문 대기가 아닌 발주에서는 품목을 뺄 수 없다
        remove(orderId, lineOf(orderId, milkId)).andExpect(status().isConflict());
    }

    @Test
    void 다른_매장은_403_다른_발주의_줄은_404() throws Exception {
        long queueId = JsonPath.<Number>read(approve(suggestion(milkId, mall("saebyeok", "B-3101", "냉장 우유 1L x 10개", 9, "10000", 25000), null))
                .andReturn().getResponse().getContentAsString(), "$.purchaseOrder.id").longValue();
        long hanbaguni = JsonPath.<Number>read(approve(suggestion(syrupId, mall("hanbaguni", "H-7001", "바닐라시럽 1L", 4, "1000", 12000), null))
                .andReturn().getResponse().getContentAsString(), "$.purchaseOrder.id").longValue();
        long milkLine = lineOf(queueId, milkId);

        Long stranger = member();
        as(stranger, get(orders + "/queues")).andExpect(status().isForbidden());
        as(stranger, post(orders + "/" + queueId + "/lines/" + milkLine + "/removal")).andExpect(status().isForbidden());
        remove(hanbaguni, milkLine).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT line_status FROM purchase_order_item WHERE purchase_order_item_id = ?", String.class, milkLine))
                .isEqualTo("ORDERED");
    }

    // ---- 도우미 ----

    /** 제휴몰 후보 (등록 안 된 제휴몰 → 승인 때 DISCOVERED 거래처를 만든다) */
    private Map<String, Object> mall(String mallKey, String ref, String name, int qty, String units, long price) {
        return candidate(null, mallKey, ref, name, "OPT-B", mallKey.equals("saebyeok") ? "새벽곳간" : "한바구니", qty, units, price);
    }

    /** 연동 거래처(한빛) 후보 */
    private Map<String, Object> hanbit() {
        return candidate(hanbitId, null, "A-200", "우유 1L", null, "가나다 식자재", 90, "1000", 2600);
    }

    private Map<String, Object> candidate(Long supplierId, String mallKey, String ref, String name, String option, String seller,
                                          int qty, String units, long price) {
        long line = qty * price;
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("candidateId", "C1");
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
        c.put("checkedAt", OffsetDateTime.now(KST).toString());
        c.put("alternative", Map.of("reason", "OUT_OF_STOCK", "designatedProductRef", "A-900"));
        c.put("lineAmount", String.valueOf(line));
        c.put("totalAmount", String.valueOf(line + 3000));
        return c;
    }

    /** 발주 제안 저장이 남기는 추천안 (후보 하나 C1). workflowKey 가 null 이면 그 품목의 첫 업무 키 */
    private long suggestion(Long itemId, Map<String, Object> candidate, String workflowKey) {
        Map<String, Object> designated = new LinkedHashMap<>();
        designated.put("supplierId", hanbitId);
        designated.put("productRef", "A-900");
        designated.put("outcome", "OUT_OF_STOCK");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("itemId", itemId);
        payload.put("designated", designated);
        payload.put("candidates", List.of(candidate));
        String key = workflowKey == null ? "purchase:store:" + storeId + ":item:" + itemId + ":0" : workflowKey;
        return suggestionRepository.saveAndFlush(Suggestion.createByAi(storeId, key, 1, null, SuggestionType.PURCHASE, 50, "발주", null,
                payload, Map.of("need", Map.of("itemId", itemId), "dropped", List.of()), Map.of(), LocalDate.now(), null)).getId();
    }

    /** 다른 연결이 행 잠금을 기다릴 때까지 (최대 10초) */
    private void waitUntilBlockedOnLock() throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            Integer waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND datname = current_database()",
                    Integer.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("승인이 잠금을 기다리지 않았어요");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new AssertionError("기다림 시간 초과");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private long lineOf(long purchaseOrderId, long itemId) {
        return jdbc.queryForObject("SELECT purchase_order_item_id FROM purchase_order_item WHERE purchase_order_id = ? AND item_id = ?",
                Long.class, purchaseOrderId, itemId);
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

    private Long member() {
        return memberRepository.save(Member.create("q" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
    }

    private ResultActions approve(long suggestionId) throws Exception {
        return user(post(orders + "/suggestions/" + suggestionId + "/decisions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"APPROVED\",\"candidateId\":\"C1\"}"));
    }

    private ResultActions remove(long purchaseOrderId, long lineId) throws Exception {
        return user(post(orders + "/" + purchaseOrderId + "/lines/" + lineId + "/removal"));
    }

    private ResultActions user(MockHttpServletRequestBuilder request) throws Exception {
        return as(memberId, request);
    }

    private ResultActions as(Long member, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(member)))));
    }
}
