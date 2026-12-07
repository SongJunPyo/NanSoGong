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
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.StoreRepository;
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
 * 단골 가게 발주 흐름 (#423 · #552): 발주 신청 → Spring 이 AI 없이 제안 → 승인 → 그 가게의 주문 대기 → 연락 뒤 주문 결과 입력.
 * AI · 쇼핑몰은 부르지 않는다.
 *
 * 매장: 동네우유상회(MANUAL, 배송 1일). 우유 · 원두 (1팩 = 1,000, 목표 116,000, 재고 20,000 → 필요 96,000 → 96팩)
 */
@SpringBootTest(properties = "app.inventory.deduct-job-enabled=false")
@Import(TestcontainersConfig.class)
class PurchaseManualSupplierFlowTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired InventoryStockCountRepository inventoryStockCountRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired PurchaseOrderService purchaseOrderService;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId, shopId, milkId, beanId;
    String orders;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = member();
        storeId = storeRepository.save(Store.create(memberId, "%09d8".formatted(memberId), "단골가게카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        shopId = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.register(storeId, "동네우유상회", PurchaseOrderChannel.MANUAL, "010-1234-5678", 1)).getId();
        milkId = item("우유", ItemUnit.ML);
        beanId = item("원두", ItemUnit.G);
        orders = "/api/stores/" + storeId + "/purchase-orders";
    }

    @Test
    void 단골_가게_품목은_AI_없이_제안되고_승인하면_주문_대기에_모였다가_결과를_입력하면_주문이_된다() throws Exception {
        // 1. 발주 신청 → AI 작업 없이 제안 (산 적이 없어 단가 · 금액 없음)
        String started = start(milkId).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.started[0].created").value(true))
                .andExpect(jsonPath("$.started[0].job").isEmpty())
                .andExpect(jsonPath("$.skipped.length()").value(0))
                .andReturn().getResponse().getContentAsString();
        long suggestionId = JsonPath.<Number>read(started, "$.started[0].suggestionId").longValue();
        Map<String, Object> saved = jdbc.queryForMap("SELECT change_source, payload->'designated'->>'outcome' AS outcome, "
                + "payload->'candidates'->0->>'qty' AS qty, payload->'candidates'->0->>'unitPrice' AS price, "
                + "payload->'candidates'->0->>'totalAmount' AS total, payload->'candidates'->0->>'expectedArrival' AS arrival "
                + "FROM suggestion WHERE suggestion_id = ?", suggestionId);
        assertThat(saved.get("change_source")).isEqualTo("SYSTEM_GENERATED");
        assertThat(saved.get("outcome")).isEqualTo("MANUAL_SUPPLIER");
        assertThat(saved.get("qty")).isEqualTo("96");
        assertThat(saved.get("price")).isNull();
        assertThat(saved.get("total")).isNull();
        assertThat(saved.get("arrival")).isEqualTo(LocalDate.now(KST).plusDays(1).toString());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_job WHERE store_id = ?", Integer.class, storeId)).isZero();

        // 다시 눌러도 열린 제안 하나
        start(milkId).andExpect(status().isOk()).andExpect(jsonPath("$.started[0].suggestionId").value(suggestionId));

        // 2. 승인 → 그 가게의 주문 대기 (단가를 몰라 금액 null), 실행 요청은 없다
        String approved = approve(suggestionId).andExpect(status().isCreated())
                .andExpect(jsonPath("$.purchaseOrder.status").value("READY_TO_SEND"))
                .andExpect(jsonPath("$.purchaseOrder.orderMethod").value("MANUAL"))
                .andExpect(jsonPath("$.purchaseOrder.totalAmount").isEmpty())
                .andReturn().getResponse().getContentAsString();
        long queueId = JsonPath.<Number>read(approved, "$.purchaseOrder.id").longValue();
        long lineId = JsonPath.<Number>read(approved, "$.purchaseOrder.lines[0].id").longValue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM execution WHERE store_id = ?", Integer.class, storeId)).isZero();
        assertThat(purchaseOrderService.incomingQtyOf(storeId, List.of(milkId)).get(milkId)).isEqualByComparingTo("96000");

        user(get(orders + "/queues")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].purchaseOrderId").value(queueId))
                .andExpect(jsonPath("$[0].orderMethod").value("MANUAL"))
                .andExpect(jsonPath("$[0].supplierContact").value("010-1234-5678"))
                .andExpect(jsonPath("$[0].itemsAmount").isEmpty())
                .andExpect(jsonPath("$[0].pricedAmount").value(0));

        // 결과 입력 전에는 입고 확정할 수 없다 (단가가 없을 수 있다)
        user(post(orders + "/" + queueId + "/receipts").contentType(MediaType.APPLICATION_JSON)
                .content("{\"lines\":[{\"purchaseOrderItemId\":" + lineId + ",\"normalQty\":1}]}"))
                .andExpect(status().is4xxClientError());

        // 3. 결과 입력: 단가 없음 · 모두 0 은 400
        result(queueId, "[{\"purchaseOrderItemId\":" + lineId + ",\"qty\":80}]", null).andExpect(status().isBadRequest());
        result(queueId, "[{\"purchaseOrderItemId\":" + lineId + ",\"qty\":0}]", null).andExpect(status().isBadRequest());

        // 가게 사정으로 80팩만 주문 → REQUESTED · 결제 UNKNOWN, 금액은 서버 계산
        String body = "[{\"purchaseOrderItemId\":" + lineId + ",\"qty\":80,\"unitPrice\":2600}]";
        result(queueId, body, "3000").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.paymentStatus").value("UNKNOWN"))
                .andExpect(jsonPath("$.subtotal").value(208000))
                .andExpect(jsonPath("$.totalAmount").value(211000))
                .andExpect(jsonPath("$.lines[0].quantity").value(80));
        assertThat(purchaseOrderService.incomingQtyOf(storeId, List.of(milkId)).get(milkId)).isEqualByComparingTo("80000");

        // 같은 내용 재요청은 그대로, 다른 내용은 409
        result(queueId, body, "3000").andExpect(status().isOk()).andExpect(jsonPath("$.totalAmount").value(211000));
        result(queueId, "[{\"purchaseOrderItemId\":" + lineId + ",\"qty\":81,\"unitPrice\":2600}]", "3000").andExpect(status().isConflict());
        // 승인 범위는 승인한 수량 그대로
        assertThat(jdbc.queryForObject("SELECT approved_scope->'items'->0->>'qty' FROM approval WHERE store_id = ? AND decision = 'APPROVED'",
                String.class, storeId)).isEqualTo("96");

        // 4. 다음 제안의 예상 단가 = 이번에 산 단가
        assertThat(purchaseOrderService.lastUnitPricesOf(storeId, shopId, List.of(milkId)).get(milkId)).isEqualByComparingTo("2.6");
    }

    @Test
    void 주문하지_않은_품목은_qty_0_으로_닫히고_빠진_품목은_400() throws Exception {
        long milkQueue = approvedQueue(milkId);
        long beanQueue = approvedQueue(beanId);
        assertThat(beanQueue).isEqualTo(milkQueue);   // 같은 가게 → 같은 주문 대기
        long milkLine = lineOf(milkQueue, milkId);
        long beanLine = lineOf(milkQueue, beanId);

        result(milkQueue, "[{\"purchaseOrderItemId\":" + milkLine + ",\"qty\":96,\"unitPrice\":2600}]", null)
                .andExpect(status().isBadRequest());   // 원두가 빠짐
        result(milkQueue, "[{\"purchaseOrderItemId\":" + milkLine + ",\"qty\":96,\"unitPrice\":2600},"
                + "{\"purchaseOrderItemId\":" + milkLine + ",\"qty\":0}]", null).andExpect(status().isBadRequest());   // 같은 줄 두 번

        result(milkQueue, "[{\"purchaseOrderItemId\":" + milkLine + ",\"qty\":96,\"unitPrice\":2600},"
                + "{\"purchaseOrderItemId\":" + beanLine + ",\"qty\":0}]", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalAmount").value(249600));
        Map<String, Object> bean = jdbc.queryForMap("SELECT line_status, close_reason, quantity FROM purchase_order_item WHERE purchase_order_item_id = ?", beanLine);
        assertThat(bean.get("line_status")).isEqualTo("CLOSED_REMAINING");
        assertThat(bean.get("close_reason")).isEqualTo("주문 안 함");
        assertThat((BigDecimal) bean.get("quantity")).isEqualByComparingTo("96");   // 수량은 승인 값 그대로 (quantity > 0)
        assertThat(purchaseOrderService.incomingQtyOf(storeId, List.of(beanId)).getOrDefault(beanId, BigDecimal.ZERO)).isEqualByComparingTo("0");
        // 사지 않은 원두 줄은 지난 단가가 아니다
        assertThat(purchaseOrderService.lastUnitPricesOf(storeId, shopId, List.of(beanId))).doesNotContainKey(beanId);
    }

    @Test
    void 단골_가게_추천안을_다시_계산하면_새_버전이_REGENERATE_REQUESTED_로_생긴다() throws Exception {
        long v1 = JsonPath.<Number>read(start(milkId).andReturn().getResponse().getContentAsString(), "$.started[0].suggestionId").longValue();

        String body = user(post(orders + "/suggestions/" + v1 + "/regenerations")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(2))
                .andReturn().getResponse().getContentAsString();
        long v2 = JsonPath.<Number>read(body, "$.suggestionId").longValue();
        assertThat(jdbc.queryForObject("SELECT change_source FROM suggestion WHERE suggestion_id = ?", String.class, v2)).isEqualTo("REGENERATE_REQUESTED");
        assertThat(jdbc.queryForObject("SELECT status FROM suggestion WHERE suggestion_id = ?", String.class, v1)).isEqualTo("SUPERSEDED");
        user(post(orders + "/suggestions/" + v1 + "/regenerations")).andExpect(status().isConflict());   // 옛 버전
    }

    @Test
    void 다른_매장의_단골_가게_주문_대기에는_결과를_입력할_수_없다() throws Exception {
        long queueId = approvedQueue(milkId);
        Long other = member();
        as(other, post(orders + "/" + queueId + "/manual-result").contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":[{\"purchaseOrderItemId\":" + lineOf(queueId, milkId) + ",\"qty\":1,\"unitPrice\":100}]}"))
                .andExpect(status().isForbidden());
        as(other, post(orders + "/suggestion-jobs").contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[" + milkId + "]}"))
                .andExpect(status().isForbidden());
    }

    private long approvedQueue(Long itemId) throws Exception {
        long suggestionId = JsonPath.<Number>read(start(itemId).andReturn().getResponse().getContentAsString(), "$.started[0].suggestionId").longValue();
        String approved = approve(suggestionId).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.<Number>read(approved, "$.purchaseOrder.id").longValue();
    }

    private long lineOf(long purchaseOrderId, long itemId) {
        return jdbc.queryForObject("SELECT purchase_order_item_id FROM purchase_order_item WHERE purchase_order_id = ? AND item_id = ?",
                Long.class, purchaseOrderId, itemId);
    }

    private Long item(String name, ItemUnit unit) {
        InventoryItem item = inventoryItemRepository.save(InventoryItem.create(storeId, name, ItemType.INGREDIENT, null, unit, "팩",
                new BigDecimal("1000")));
        item.applyPolicy(new BigDecimal("30000"), new BigDecimal("116000"), Map.of());
        item.changePurchaseSetting(shopId, null);
        Long id = inventoryItemRepository.saveAndFlush(item).getId();
        inventoryStockCountRepository.save(InventoryStockCount.initial(storeId, id, new BigDecimal("20000"),
                Instant.now().minus(Duration.ofDays(1)).truncatedTo(ChronoUnit.HOURS), null));
        return id;
    }

    private Long member() {
        return memberRepository.save(Member.create("m" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
    }

    private ResultActions start(Long itemId) throws Exception {
        return user(post(orders + "/suggestion-jobs").contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[" + itemId + "]}"));
    }

    private ResultActions approve(long suggestionId) throws Exception {
        return user(post(orders + "/suggestions/" + suggestionId + "/decisions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"APPROVED\",\"candidateId\":\"C1\"}"));
    }

    private ResultActions result(long purchaseOrderId, String items, String shippingFee) throws Exception {
        String body = "{\"items\":" + items + (shippingFee == null ? "" : ",\"shippingFee\":" + shippingFee) + "}";
        return user(post(orders + "/" + purchaseOrderId + "/manual-result").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions user(MockHttpServletRequestBuilder request) throws Exception {
        return as(memberId, request);
    }

    private ResultActions as(Long member, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(member)))));
    }
}
