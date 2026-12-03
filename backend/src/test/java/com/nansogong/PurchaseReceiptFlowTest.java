package com.nansogong;

import com.jayway.jsonpath.JsonPath;
import com.nansogong.dto.PosOrder;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryStockCount;
import com.nansogong.model.InventoryTransaction;
import com.nansogong.model.InventoryTransactionType;
import com.nansogong.model.ItemCost;
import com.nansogong.model.ItemCostSource;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.model.PurchaseReceiptItem;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.RecipeItem;
import com.nansogong.model.RecipeSource;
import com.nansogong.model.SalesDeductStatus;
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.InventoryTransactionRepository;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.PurchaseOrderRepository;
import com.nansogong.repository.PurchaseReceiptItemRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.RecipeItemRepository;
import com.nansogong.repository.SalesOrderItemRepository;
import com.nansogong.repository.SalesOrderRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.InventoryDeductService;
import com.nansogong.service.SalesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 발주 → 입고 확정 → 재고 입고 반영 흐름 (UF-13 직접 주문 등록, UF-14 1 ~ 3): 실제 DB(Testcontainers)로
 * 발주 · 줄 상태, 입고 확인, 재고 장부, 추정 재고를 함께 확인한다.
 *
 * 품목: 우유 (ML, 1팩 = 1000ml, 초기 재고 2000ml), 원두 (G, 1봉 = 1000g, 초기 재고 없음)
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PurchaseReceiptFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired InventoryStockCountRepository inventoryStockCountRepository;
    @Autowired InventoryTransactionRepository inventoryTransactionRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired PurchaseOrderRepository purchaseOrderRepository;
    @Autowired PurchaseReceiptItemRepository purchaseReceiptItemRepository;

    MockMvc mockMvc;
    Long memberId, storeId, milkId, beanId;
    String ordersUrl;

    /** 초기 재고 기준 시각: 사흘 전 정각 */
    final Instant t0 = Instant.now().minus(Duration.ofDays(3)).truncatedTo(ChronoUnit.HOURS);

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId);
        milkId = newItem(storeId, "우유", ItemUnit.ML, "팩");
        beanId = newItem(storeId, "원두", ItemUnit.G, "봉");
        inventoryStockCountRepository.save(InventoryStockCount.initial(storeId, milkId, new BigDecimal("2000"), t0, null));
        ordersUrl = "/api/stores/" + storeId + "/purchase-orders";
    }

    // ---- 준비 도우미 ----

    private Long newMember() {
        return memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner) {
        return storeRepository.save(Store.create(owner, "%09d1".formatted(owner), "테스트카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    private Long newItem(Long store, String name, ItemUnit unit, String purchaseUnit) {
        return inventoryItemRepository.save(
                InventoryItem.create(store, name, ItemType.INGREDIENT, null, unit, purchaseUnit, new BigDecimal("1000"))).getId();
    }

    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }

    private String kst(Instant at) {
        return at.atOffset(ZoneOffset.ofHours(9)).toString();
    }

    private ResultActions postOrder(String key, String body) throws Exception {
        return call(post(ordersUrl).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** ○○유통에 우유 qty 팩 (2,500원) 직접 발주 → 발주 번호 */
    private Long milkOrder(String qty) throws Exception {
        String body = postOrder(UUID.randomUUID().toString(), """
                {"supplierName": "○○유통", "orderedAt": "%s",
                 "lines": [{"itemId": %d, "quantity": %s, "unitPrice": 2500, "productName": "서울우유 1L"}]}
                """.formatted(kst(t0), milkId, qty)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private Long lineId(Long orderId, int index) throws Exception {
        String body = call(get(ordersUrl + "/" + orderId)).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.lines[" + index + "].id")).longValue();
    }

    private ResultActions postReceipt(Long orderId, String key, String linesJson) throws Exception {
        return call(post(ordersUrl + "/" + orderId + "/receipts").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"lines\": " + linesJson + "}"));
    }

    /** 줄 하나 입고 JSON. 도착 = 정상 + 파손 + 오배송 */
    private String receiptLine(Long lineId, String arrived, String normal, String damaged, String wrong, Instant arrivedAt) {
        return """
                {"purchaseOrderItemId": %d, "arrivedQty": %s, "normalQty": %s, "damagedQty": %s, "wrongQty": %s, "arrivedAt": "%s"}
                """.formatted(lineId, arrived, normal, damaged, wrong, kst(arrivedAt));
    }

    private BigDecimal stock(Long itemId) throws Exception {
        String body = call(get("/api/stores/" + storeId + "/inventory-items/" + itemId + "/stock"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        Object qty = JsonPath.read(body, "$.estimatedQty");
        return qty == null ? null : new BigDecimal(qty.toString());
    }

    private List<InventoryTransaction> receiptLedger(Long itemId) {
        return inventoryTransactionRepository.findAll().stream()
                .filter(t -> t.getItemId().equals(itemId) && t.getTxnType() == InventoryTransactionType.RECEIPT).toList();
    }

    private List<PurchaseReceiptItem> receipts(Long lineId) {
        return purchaseReceiptItemRepository.findAll().stream().filter(r -> r.getPurchaseOrderItemId().equals(lineId)).toList();
    }

    // ---- 흐름 ----

    @Test
    void 직접_발주를_등록하면_REQUESTED_결제_UNKNOWN_이고_금액은_서버가_계산한다() throws Exception {
        postOrder(UUID.randomUUID().toString(), """
                {"supplierName": " ○○유통 ", "shippingFee": 3000, "orderedAt": "%s", "expectedArrival": "2026-12-01",
                 "externalOrderRef": "CP-123",
                 "lines": [{"itemId": %d, "quantity": 12, "unitPrice": 2500, "productName": "서울우유 1L"},
                           {"itemId": %d, "quantity": 1.5, "unitsPerOrder": 500, "unitPrice": 33333.33,
                            "productName": "원두 500g", "purchaseUnit": "팩", "productRef": "https://example.com/bean"}]}
                """.formatted(kst(t0), milkId, beanId))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderMethod").value("MANUAL"))
                .andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.paymentStatus").value("UNKNOWN"))
                .andExpect(jsonPath("$.supplierName").value("○○유통"))
                .andExpect(jsonPath("$.subtotal").value(80000.00))       // 12 × 2500 + 1.5 × 33333.33 (= 49999.995 → 50000.00)
                .andExpect(jsonPath("$.shippingFee").value(3000))
                .andExpect(jsonPath("$.totalAmount").value(83000.00))
                .andExpect(jsonPath("$.expectedArrival").value("2026-12-01"))
                .andExpect(jsonPath("$.externalOrderRef").value("CP-123"))
                .andExpect(jsonPath("$.lines[0].lineStatus").value("ORDERED"))
                .andExpect(jsonPath("$.lines[0].unitsPerOrder").value(1000))   // 품목의 포장 크기 사본
                .andExpect(jsonPath("$.lines[0].purchaseUnit").value("팩"))     // 품목의 구매 단위 사본
                .andExpect(jsonPath("$.lines[0].unit").value("ML"))
                .andExpect(jsonPath("$.lines[0].remainingQty").value(12))
                .andExpect(jsonPath("$.lines[1].unitsPerOrder").value(500))    // 요청 값이 우선
                .andExpect(jsonPath("$.lines[1].purchaseUnit").value("팩"));

        // 이름으로 다시 발주하면 같은 거래처를 쓴다
        milkOrder("1");
        assertThat(purchaseSupplierRepository.findAll().stream().filter(s -> s.getStoreId().equals(storeId)).map(PurchaseSupplier::getName))
                .containsExactly("○○유통");
        assertThat(purchaseOrderRepository.findByStoreId(storeId, org.springframework.data.domain.Pageable.unpaged()).getContent())
                .allSatisfy(o -> assertThat(o.getWorkflowKey()).startsWith("MANUAL:" + storeId + ":"));
    }

    @Test
    void 부분_입고_뒤_나머지를_받으면_정상_수량만_재고에_더하고_발주가_입고_완료된다() throws Exception {
        Long orderId = milkOrder("12");
        Long lineId = lineId(orderId, 0);
        Instant firstArrival = t0.plus(Duration.ofHours(2));

        // 1차: 10팩 도착 (정상 8, 파손 2) → 우유 +8000ml
        postReceipt(orderId, UUID.randomUUID().toString(), "[" + receiptLine(lineId, "10", "8", "2", "0", firstArrival) + "]")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PARTIALLY_RECEIVED"))
                .andExpect(jsonPath("$.replayed").value(false))
                .andExpect(jsonPath("$.lines[0].stockQty").value(8000))
                .andExpect(jsonPath("$.lines[0].unit").value("ML"))
                .andExpect(jsonPath("$.lines[0].lineStatus").value("PARTIALLY_RECEIVED"))
                .andExpect(jsonPath("$.lines[0].remainingQty").value(2));
        assertThat(stock(milkId)).isEqualByComparingTo("10000");
        List<InventoryTransaction> ledger = receiptLedger(milkId);
        assertThat(ledger).hasSize(1);
        assertThat(ledger.getFirst().getQtyDelta()).isEqualByComparingTo("8000");
        assertThat(ledger.getFirst().getOccurredAt()).isEqualTo(firstArrival);   // 장부 발생 시각 = 실제 도착 시각
        assertThat(ledger.getFirst().getReceiptItemId()).isEqualTo(receipts(lineId).getFirst().getId());
        assertThat(ledger.getFirst().getUnitCost()).isEqualByComparingTo("2.5");   // 팩 2,500원 ÷ 1000ml

        // 2차: 나머지 2팩 (정상 1, 오배송 1) → +1000ml, 발주 입고 완료
        postReceipt(orderId, UUID.randomUUID().toString(), "[" + receiptLine(lineId, "2", "1", "0", "1", firstArrival.plusSeconds(3600)) + "]")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("RECEIVED"))
                .andExpect(jsonPath("$.lines[0].lineStatus").value("RECEIVED"))
                .andExpect(jsonPath("$.lines[0].remainingQty").value(0));
        assertThat(stock(milkId)).isEqualByComparingTo("11000");

        call(get(ordersUrl + "/" + orderId))
                .andExpect(jsonPath("$.status").value("RECEIVED"))
                .andExpect(jsonPath("$.lines[0].arrivedQty").value(12))
                .andExpect(jsonPath("$.lines[0].normalQty").value(9))
                .andExpect(jsonPath("$.lines[0].damagedQty").value(2))
                .andExpect(jsonPath("$.lines[0].wrongQty").value(1))
                .andExpect(jsonPath("$.lines[0].remainingQty").value(0));

        // 다 받은 발주는 더 받을 수 없다
        postReceipt(orderId, UUID.randomUUID().toString(), "[" + receiptLine(lineId, "1", "1", "0", "0", firstArrival) + "]")
                .andExpect(status().isBadRequest());
    }

    @Test
    void 파손_오배송만_도착하면_입고_기록만_남고_재고는_그대로다() throws Exception {
        Long orderId = milkOrder("5");
        Long lineId = lineId(orderId, 0);

        postReceipt(orderId, UUID.randomUUID().toString(), "[" + receiptLine(lineId, "3", "0", "2", "1", t0.plusSeconds(3600)) + "]")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.lines[0].stockQty").value(0))
                .andExpect(jsonPath("$.lines[0].lineStatus").value("PARTIALLY_RECEIVED"));

        assertThat(receipts(lineId)).hasSize(1);
        assertThat(receiptLedger(milkId)).isEmpty();
        assertThat(stock(milkId)).isEqualByComparingTo("2000");
    }

    @Test
    void 같은_키로_다시_보내면_한_번만_반영하고_처음_결과를_돌려준다() throws Exception {
        // 발주 등록 재요청 → 같은 발주
        String orderKey = UUID.randomUUID().toString();
        String orderBody = """
                {"supplierName": "○○유통", "lines": [{"itemId": %d, "quantity": 12, "unitPrice": 2500, "productName": "서울우유 1L"}]}
                """.formatted(milkId);
        String first = postOrder(orderKey, orderBody).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String again = postOrder(orderKey, orderBody).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        Long orderId = ((Number) JsonPath.read(first, "$.id")).longValue();
        assertThat(((Number) JsonPath.read(again, "$.id")).longValue()).isEqualTo(orderId);
        assertThat(purchaseOrderRepository.findByStoreId(storeId, org.springframework.data.domain.Pageable.unpaged()).getTotalElements()).isEqualTo(1);

        // 입고 확정 재요청 → 한 번만 반영
        Long lineId = lineId(orderId, 0);
        String receiptKey = UUID.randomUUID().toString();
        String lines = "[" + receiptLine(lineId, "10", "10", "0", "0", t0.plusSeconds(3600)) + "]";
        String firstReceipt = postReceipt(orderId, receiptKey, lines).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        postReceipt(orderId, receiptKey, lines)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.replayed").value(true))
                .andExpect(jsonPath("$.lines[0].receiptItemId").value((Object) JsonPath.read(firstReceipt, "$.lines[0].receiptItemId")))
                .andExpect(jsonPath("$.lines[0].stockQty").value(10000));

        assertThat(receipts(lineId)).hasSize(1);
        assertThat(receiptLedger(milkId)).hasSize(1);
        assertThat(stock(milkId)).isEqualByComparingTo("12000");
    }

    @Test
    void 같은_키를_다른_줄_구성으로_쓰면_409() throws Exception {
        Long orderId = twoLineOrder();
        Long milkLine = lineId(orderId, 0);
        Long beanLine = lineId(orderId, 1);
        String key = UUID.randomUUID().toString();
        postReceipt(orderId, key, "[" + receiptLine(milkLine, "1", "1", "0", "0", t0.plusSeconds(60)) + "]")
                .andExpect(status().isCreated());

        postReceipt(orderId, key, "[" + receiptLine(milkLine, "1", "1", "0", "0", t0.plusSeconds(60)) + ","
                + receiptLine(beanLine, "1", "1", "0", "0", t0.plusSeconds(60)) + "]")
                .andExpect(status().isConflict());
        assertThat(receipts(beanLine)).isEmpty();
    }

    @Test
    void 같은_키로_확정한_줄보다_적거나_다른_줄을_보내도_409() throws Exception {
        Long orderId = twoLineOrder();
        Long milkLine = lineId(orderId, 0);
        Long beanLine = lineId(orderId, 1);
        String milk = receiptLine(milkLine, "1", "1", "0", "0", t0.plusSeconds(60));
        String bean = receiptLine(beanLine, "1", "1", "0", "0", t0.plusSeconds(60));

        // [우유, 원두] 확정 뒤 같은 키로 [우유] → 재요청이 아니다
        String both = UUID.randomUUID().toString();
        postReceipt(orderId, both, "[" + milk + "," + bean + "]").andExpect(status().isCreated());
        postReceipt(orderId, both, "[" + milk + "]").andExpect(status().isConflict());

        // [우유] 확정 뒤 같은 키로 [원두] → 새 입고로 저장하지 않는다
        String milkOnly = UUID.randomUUID().toString();
        postReceipt(orderId, milkOnly, "[" + milk + "]").andExpect(status().isCreated());
        postReceipt(orderId, milkOnly, "[" + bean + "]").andExpect(status().isConflict());

        assertThat(receipts(milkLine)).hasSize(2);
        assertThat(receipts(beanLine)).hasSize(1);
        assertThat(receiptLedger(beanId)).singleElement()   // 원두 1봉(1000g)만 장부에 더해졌다
                .satisfies(t -> assertThat(t.getQtyDelta()).isEqualByComparingTo("1000"));
    }

    @Test
    void 같은_키_같은_줄이어도_수량이_다르면_409_도착_시각만_다르면_재요청() throws Exception {
        Long orderId = milkOrder("12");
        Long lineId = lineId(orderId, 0);
        String key = UUID.randomUUID().toString();
        postReceipt(orderId, key, "[" + receiptLine(lineId, "10", "8", "2", "0", t0.plusSeconds(3600)) + "]")
                .andExpect(status().isCreated());

        // 정상 8 → 9 로 고쳐서 같은 키로 → 처음 결과(정상 8)를 돌려주지 않고 409
        postReceipt(orderId, key, "[" + receiptLine(lineId, "10", "9", "1", "0", t0.plusSeconds(3600)) + "]")
                .andExpect(status().isConflict());
        // 도착 수량만 다름 → 409
        postReceipt(orderId, key, "[" + receiptLine(lineId, "11", "9", "2", "0", t0.plusSeconds(3600)) + "]")
                .andExpect(status().isConflict());
        // 수량은 같고 도착 시각만 다름 → 재요청
        postReceipt(orderId, key, "[" + receiptLine(lineId, "10", "8", "2", "0", t0.plusSeconds(7200)) + "]")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.replayed").value(true));

        assertThat(receipts(lineId)).singleElement().satisfies(r -> assertThat(r.getNormalQty()).isEqualByComparingTo("8"));
        assertThat(stock(milkId)).isEqualByComparingTo("10000");   // 2000 + 8팩 × 1000ml
    }

    /** 우유 12팩 + 원두 2봉 → 발주 번호 */
    private Long twoLineOrder() throws Exception {
        String body = postOrder(UUID.randomUUID().toString(), """
                {"supplierName": "○○유통",
                 "lines": [{"itemId": %d, "quantity": 12, "unitPrice": 2500, "productName": "서울우유 1L"},
                           {"itemId": %d, "quantity": 2, "unitPrice": 20000, "productName": "원두 1kg"}]}
                """.formatted(milkId, beanId)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    @Test
    void 한_줄이라도_틀리면_400_이고_아무것도_저장하지_않는다() throws Exception {
        Long orderId = twoLineOrder();
        Long milkLine = lineId(orderId, 0);
        Long beanLine = lineId(orderId, 1);
        Instant at = t0.plusSeconds(3600);
        String okMilk = receiptLine(milkLine, "12", "12", "0", "0", at);

        // 남은 수량 초과 (원두 2봉 주문에 3봉)
        postReceipt(orderId, UUID.randomUUID().toString(), "[" + okMilk + "," + receiptLine(beanLine, "3", "3", "0", "0", at) + "]")
                .andExpect(status().isBadRequest());
        // 합계 불일치 (도착 2 ≠ 정상 1 + 파손 0 + 오배송 0)
        postReceipt(orderId, UUID.randomUUID().toString(), "[" + okMilk + "," + receiptLine(beanLine, "2", "1", "0", "0", at) + "]")
                .andExpect(status().isBadRequest());
        // 같은 줄 두 번
        postReceipt(orderId, UUID.randomUUID().toString(), "[" + okMilk + "," + okMilk + "]")
                .andExpect(status().isBadRequest());
        // 다른 발주의 줄
        Long otherLine = lineId(milkOrder("1"), 0);
        postReceipt(orderId, UUID.randomUUID().toString(), "[" + okMilk + "," + receiptLine(otherLine, "1", "1", "0", "0", at) + "]")
                .andExpect(status().isBadRequest());
        // 미래 도착 시각
        postReceipt(orderId, UUID.randomUUID().toString(), "[" + receiptLine(milkLine, "1", "1", "0", "0", Instant.now().plusSeconds(3600)) + "]")
                .andExpect(status().isBadRequest());
        // 음수 수량 (요청 검증)
        postReceipt(orderId, UUID.randomUUID().toString(), "[" + receiptLine(milkLine, "1", "2", "-1", "0", at) + "]")
                .andExpect(status().isBadRequest());

        assertThat(receipts(milkLine)).isEmpty();
        assertThat(receipts(beanLine)).isEmpty();
        assertThat(receiptLedger(milkId)).isEmpty();
        call(get(ordersUrl + "/" + orderId))
                .andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.lines[0].lineStatus").value("ORDERED"))
                .andExpect(jsonPath("$.lines[1].lineStatus").value("ORDERED"));
    }

    @Test
    void 같은_발주에_동시에_확정해도_남은_수량을_넘지_않는다() throws Exception {
        Long orderId = milkOrder("12");
        Long lineId = lineId(orderId, 0);
        String lines = "[" + receiptLine(lineId, "10", "10", "0", "0", t0.plusSeconds(3600)) + "]";

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> results = List.of(1, 2).stream().map(i -> pool.submit(() -> {
                start.await();
                return postReceipt(orderId, UUID.randomUUID().toString(), lines).andReturn().getResponse().getStatus();
            })).toList();
            start.countDown();
            List<Integer> statuses = List.of(results.get(0).get(), results.get(1).get());
            assertThat(statuses).containsExactlyInAnyOrder(201, 400);   // 둘 중 하나만 10팩을 받는다
        } finally {
            pool.shutdownNow();
        }
        assertThat(receipts(lineId)).hasSize(1);
        assertThat(stock(milkId)).isEqualByComparingTo("12000");
    }

    @Test
    void 상태로_발주_목록을_거른다() throws Exception {
        Long done = milkOrder("1");
        postReceipt(done, UUID.randomUUID().toString(), "[" + receiptLine(lineId(done, 0), "1", "1", "0", "0", t0.plusSeconds(60)) + "]")
                .andExpect(status().isCreated());
        Long open = milkOrder("2");

        call(get(ordersUrl).param("status", "REQUESTED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(open))
                .andExpect(jsonPath("$.content[0].supplierName").value("○○유통"));
        call(get(ordersUrl))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].id").value(open));   // 최근 등록순
    }

    @Test
    void 다른_매장은_403_다른_매장_품목_거래처는_400() throws Exception {
        Long orderId = milkOrder("12");
        Long lineId = lineId(orderId, 0);

        // 다른 사람의 매장 경로
        Long otherOwner = newMember();
        Long otherStore = newStore(otherOwner);
        Long otherItem = newItem(otherStore, "남의 우유", ItemUnit.ML, "팩");
        String otherUrl = "/api/stores/" + otherStore + "/purchase-orders";
        String body = """
                {"supplierName": "○○유통", "lines": [{"itemId": %d, "quantity": 1, "unitPrice": 1, "productName": "우유"}]}
                """.formatted(otherItem);
        call(post(otherUrl).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        call(get(otherUrl)).andExpect(status().isForbidden());
        call(get(otherUrl + "/" + orderId)).andExpect(status().isForbidden());
        call(post(otherUrl + "/" + orderId + "/receipts").contentType(MediaType.APPLICATION_JSON)
                .content("{\"lines\": [" + receiptLine(lineId, "1", "1", "0", "0", t0.plusSeconds(60)) + "]}"))
                .andExpect(status().isForbidden());

        // 내 매장 경로에 다른 매장 품목 · 거래처
        postOrder(UUID.randomUUID().toString(), body).andExpect(status().isBadRequest());
        Long otherSupplier = purchaseSupplierRepository.save(PurchaseSupplier.manual(otherStore, "남의 거래처")).getId();
        postOrder(UUID.randomUUID().toString(), """
                {"supplierId": %d, "lines": [{"itemId": %d, "quantity": 1, "unitPrice": 1, "productName": "우유"}]}
                """.formatted(otherSupplier, milkId)).andExpect(status().isBadRequest());
        // 다른 매장 발주를 내 매장 경로로 → 404
        mockMvc.perform(get(otherUrl + "/" + orderId).with(jwt().jwt(j -> j.subject(String.valueOf(otherOwner)))))
                .andExpect(status().isNotFound());
    }

    @Test
    void 거래처_없거나_포장_환산을_정할_수_없으면_400() throws Exception {
        postOrder(UUID.randomUUID().toString(), """
                {"lines": [{"itemId": %d, "quantity": 1, "unitPrice": 1, "productName": "우유"}]}
                """.formatted(milkId)).andExpect(status().isBadRequest());

        Long noPack = inventoryItemRepository.save(
                InventoryItem.create(storeId, "시럽", ItemType.INGREDIENT, null, ItemUnit.ML, null, null)).getId();
        postOrder(UUID.randomUUID().toString(), """
                {"supplierName": "○○유통", "lines": [{"itemId": %d, "quantity": 1, "unitPrice": 1, "productName": "시럽"}]}
                """.formatted(noPack)).andExpect(status().isBadRequest());
        postOrder(UUID.randomUUID().toString(), """
                {"supplierName": "○○유통", "lines": [{"itemId": %d, "quantity": 1, "unitPrice": 1, "productName": "시럽", "unitsPerOrder": 750, "purchaseUnit": "병"}]}
                """.formatted(noPack)).andExpect(status().isCreated());

        postOrder(UUID.randomUUID().toString(), """
                {"supplierName": "○○유통", "orderedAt": "%s", "lines": [{"itemId": %d, "quantity": 1, "unitPrice": 1, "productName": "우유"}]}
                """.formatted(kst(Instant.now().plusSeconds(3600)), milkId)).andExpect(status().isBadRequest());   // 미래 주문 시각
    }

    // ---- 판매 차감과 함께 (상위 이슈 "품목 · 재고 백엔드" 완료 기준) ----

    @Autowired SalesService salesService;
    @Autowired InventoryDeductService inventoryDeductService;
    @Autowired IntegrationRepository integrationRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired PosMenuMappingRepository mappingRepository;
    @Autowired RecipeItemRepository recipeItemRepository;
    @Autowired SalesOrderRepository salesOrderRepository;
    @Autowired SalesOrderItemRepository salesOrderItemRepository;

    @Autowired ItemCostRepository itemCostRepository;

    @Test
    void 입고_확정하면_그_뒤_메뉴_원가에_입고_단가가_쓰이고_지난_시점은_그대로다() throws Exception {
        // 라떼 1잔 = 우유 200ml. 사장님이 우유 1팩(1000ml) 2,000원 입력 → 2.0/ml
        Long latteId = menuRepository.save(Menu.create(storeId, "카페라떼", "커피", new BigDecimal("5000"), MenuSource.POS)).getId();
        recipeItemRepository.save(RecipeItem.create(storeId, latteId, milkId, new BigDecimal("200"), RecipeAppliesTo.ALL,
                RecipeSource.OWNER, Instant.parse("2025-01-01T00:00:00Z")));
        putMilkPackPrice("2000");
        Instant beforeReceipt = Instant.now();
        assertThat(latteCost(null)).isEqualByComparingTo("400");

        // 2,500원 팩 3개 입고 (도착은 이틀 전으로 입력) → 2.5/ml
        Instant arrivedAt = t0.plus(Duration.ofHours(2));
        String key = UUID.randomUUID().toString();
        Long orderId = milkOrder("3");
        String lines = "[" + receiptLine(lineId(orderId, 0), "3", "3", "0", "0", arrivedAt) + "]";
        postReceipt(orderId, key, lines).andExpect(status().isCreated());

        assertThat(latteCost(null)).isEqualByComparingTo("500");               // 확정 뒤: 200 × 2.5
        assertThat(latteCost(beforeReceipt)).isEqualByComparingTo("400");      // 확정 전 시점은 그대로
        assertThat(receiptCosts(milkId)).singleElement().satisfies(c -> {
            assertThat(c.getUnitCost()).isEqualByComparingTo("2.5");
            assertThat(c.getRefId()).isEqualTo(receipts(lineId(orderId, 0)).getFirst().getId());
            assertThat(c.getEffectiveFrom()).isAfter(beforeReceipt);          // 도착 시각이 아니라 확정 시각부터
        });
        assertThat(inventoryItemRepository.findById(milkId).orElseThrow().getUnitCost()).isEqualByComparingTo("2.5");   // 사본도 맞춘다

        // 같은 키 재요청은 단가 이력을 늘리지 않는다
        postReceipt(orderId, key, lines).andExpect(jsonPath("$.replayed").value(true));
        assertThat(receiptCosts(milkId)).hasSize(1);

        // 사장님이 다시 2,000원을 넣으면 직접 입력 단가가 다시 쓰인다 (사본이 2.5 라 이력이 남는다)
        putMilkPackPrice("2000");
        assertThat(latteCost(null)).isEqualByComparingTo("400");
    }

    private void putMilkPackPrice(String packPrice) throws Exception {
        call(put("/api/stores/" + storeId + "/inventory-items/" + milkId).contentType(MediaType.APPLICATION_JSON).content("""
                {"name": "우유", "itemType": "INGREDIENT", "purchaseUnit": "팩", "packSize": 1000, "packPrice": %s}
                """.formatted(packPrice))).andExpect(status().isOk());
    }

    /** 라떼 원가 (at 이 없으면 지금) */
    private BigDecimal latteCost(Instant at) throws Exception {
        Long latteId = menuRepository.findAll().stream().filter(m -> m.getStoreId().equals(storeId)).findFirst().orElseThrow().getId();
        MockHttpServletRequestBuilder request = get("/api/stores/" + storeId + "/menus/" + latteId + "/cost");
        if (at != null) {
            request.param("at", kst(at));
        }
        String body = call(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return new BigDecimal(JsonPath.read(body, "$.cost").toString());
    }

    private List<ItemCost> receiptCosts(Long itemId) {
        return itemCostRepository.findAll().stream()
                .filter(c -> c.getItemId().equals(itemId) && c.getSource() == ItemCostSource.RECEIPT_PRICE).toList();
    }

    @Test
    void 초기_재고_판매_차감_입고를_거치면_재고_현황에_모두_반영된다() throws Exception {
        // 라떼 1잔 = 우유 200ml. 라떼 3잔 판매 → −600ml
        Long integrationId = integrationRepository.save(
                Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-" + UUID.randomUUID(), "test/ref")).getId();
        Long latteId = menuRepository.save(Menu.create(storeId, "카페라떼", "커피", new BigDecimal("5000"), MenuSource.POS)).getId();
        recipeItemRepository.save(RecipeItem.create(storeId, latteId, milkId, new BigDecimal("200"), RecipeAppliesTo.ALL,
                RecipeSource.OWNER, Instant.parse("2025-01-01T00:00:00Z")));
        PosMenuMapping mapping = PosMenuMapping.unmapped(storeId, integrationId, "M001", "", "카페라떼");
        mapping.mapTo(latteId);
        mappingRepository.save(mapping);

        Instant soldAt = t0.plus(Duration.ofHours(1));
        salesService.saveOrders(storeId, integrationId, List.of(new PosOrder("S-1", soldAt, null, SalesOrderStatus.COMPLETED,
                new BigDecimal("15000"), null, null, null, Map.of("posOrderId", "S-1"),
                List.of(new PosOrder.Line("M001", "카페라떼", 3, 0, new BigDecimal("5000"), BigDecimal.ZERO, List.of())))));
        Long salesOrderId = salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, "S-1").orElseThrow().getId();
        Long salesItemId = salesOrderItemRepository.findBySalesOrderIdOrderByLineNo(salesOrderId).getFirst().getId();
        assertThat(inventoryDeductService.deductForSale(salesItemId)).isEqualTo(SalesDeductStatus.DONE);

        // 우유 5팩 정상 입고 → +5000ml
        Long orderId = milkOrder("5");
        postReceipt(orderId, UUID.randomUUID().toString(), "[" + receiptLine(lineId(orderId, 0), "5", "5", "0", "0", t0.plus(Duration.ofHours(2))) + "]")
                .andExpect(status().isCreated());

        // 2000 − 600 + 5000
        call(get("/api/stores/" + storeId + "/inventory-items/stocks").param("name", "우유"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].itemId").value(milkId))
                .andExpect(jsonPath("$.content[0].estimatedQty").value(6400))
                .andExpect(jsonPath("$.content[0].baseType").value("INITIAL"));
        call(get("/api/stores/" + storeId + "/inventory-items/" + milkId + "/transactions"))
                .andExpect(jsonPath("$.content[0].txnType").value("RECEIPT"))
                .andExpect(jsonPath("$.content[0].qtyDelta").value(5000))
                .andExpect(jsonPath("$.content[1].txnType").value("SALE"))
                .andExpect(jsonPath("$.content[1].qtyDelta").value(-600));
    }
}
