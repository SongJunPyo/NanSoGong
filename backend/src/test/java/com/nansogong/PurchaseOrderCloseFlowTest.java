package com.nansogong;

import com.jayway.jsonpath.JsonPath;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryStockCount;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.PurchaseOrder;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseOrderStatus;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PurchaseOrderRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.PurchaseOrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.sql.Timestamp;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 발주 줄 잔량 닫기 · 발주 취소 흐름 (#244, UF-14 미입고 잔량): 실제 DB(Testcontainers)로 줄 · 발주 상태,
 * 입고 예정 · 발주 필요량, 재고 장부를 함께 확인한다.
 *
 * 우유 (ML, 1팩 = 1000ml): 초기 재고 20,000 · 발주 검토 기준 30,000 · 목표 116,000 / 원두 (G, 1봉 = 1000g): 초기 재고 1,000
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PurchaseOrderCloseFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired InventoryStockCountRepository inventoryStockCountRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired PurchaseOrderRepository purchaseOrderRepository;
    @Autowired PurchaseOrderService purchaseOrderService;
    @Autowired JdbcTemplate jdbc;

    MockMvc mockMvc;
    Long memberId, storeId, supplierId, milkId, beanId;
    String ordersUrl;

    /** 초기 재고 기준 시각: 사흘 전 정각 */
    final Instant t0 = Instant.now().minus(Duration.ofDays(3)).truncatedTo(ChronoUnit.HOURS);

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId, 1);
        supplierId = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(storeId, "○○유통", PurchaseOrderChannel.MANUAL, null, 1)).getId();
        milkId = item("우유", ItemUnit.ML, "30000", "116000", "20000");
        beanId = item("원두", ItemUnit.G, null, null, "1000");
        ordersUrl = "/api/stores/" + storeId + "/purchase-orders";
    }

    // ---- 준비 도우미 ----

    private Long newMember() {
        return memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner, int seq) {
        return storeRepository.save(Store.create(owner, "%09d%d".formatted(owner, seq), "잔량카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    /** 품목 (1 구매 단위 = 1000) + 기준(없으면 null) + 주 거래처 + 초기 재고 */
    private Long item(String name, ItemUnit unit, String reorderPoint, String targetQty, String initial) {
        InventoryItem item = inventoryItemRepository.save(InventoryItem.create(storeId, name, ItemType.INGREDIENT, null, unit, "팩",
                new BigDecimal("1000")));
        // 운영 기준 칸은 등록(INSERT) 때 저장하지 않는다 → 저장한 뒤 바꾼다
        item.applyPolicy(reorderPoint == null ? null : new BigDecimal(reorderPoint), targetQty == null ? null : new BigDecimal(targetQty), Map.of());
        item.changePurchaseSetting(supplierId, null);
        Long id = inventoryItemRepository.saveAndFlush(item).getId();
        inventoryStockCountRepository.save(InventoryStockCount.initial(storeId, id, new BigDecimal(initial), t0, null));
        return id;
    }

    private ResultActions call(Long member, MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(member)))));
    }

    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception {
        return call(memberId, request);
    }

    private String kst(Instant at) {
        return at.atOffset(ZoneOffset.ofHours(9)).toString();
    }

    /** 직접 발주. lines = {품목, 수량} 쌍 → 발주 번호 */
    private Long order(Object... itemAndQty) throws Exception {
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < itemAndQty.length; i += 2) {
            if (!lines.isEmpty()) lines.append(',');
            lines.append("{\"itemId\": %d, \"quantity\": %s, \"unitPrice\": 2500, \"productName\": \"상품\"}".formatted(itemAndQty[i], itemAndQty[i + 1]));
        }
        String body = call(post(ordersUrl).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"supplierId\": %d, \"orderedAt\": \"%s\", \"lines\": [%s]}".formatted(supplierId, kst(t0.plusSeconds(60)), lines)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private Long lineOf(Long orderId, Long itemId) {
        return jdbc.queryForObject("select purchase_order_item_id from purchase_order_item where purchase_order_id = ? and item_id = ?",
                Long.class, orderId, itemId);
    }

    private ResultActions receive(Long orderId, Long lineId, int normal, int damaged, int wrong) throws Exception {
        return call(post(ordersUrl + "/" + orderId + "/receipts").header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"lines": [{"purchaseOrderItemId": %d, "arrivedQty": %d, "normalQty": %d, "damagedQty": %d, "wrongQty": %d,
                                    "arrivedAt": "%s"}]}""".formatted(lineId, normal + damaged + wrong, normal, damaged, wrong,
                        kst(t0.plusSeconds(3600)))));
    }

    private ResultActions close(Long orderId, Long lineId, String reason) throws Exception {
        return call(post(ordersUrl + "/" + orderId + "/lines/" + lineId + "/close").contentType(MediaType.APPLICATION_JSON)
                .content(reason == null ? "{}" : "{\"reason\": \"" + reason + "\"}"));
    }

    private ResultActions cancel(Long orderId, String body) throws Exception {
        MockHttpServletRequestBuilder request = post(ordersUrl + "/" + orderId + "/cancel");
        return call(body == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String orderStatus(Long orderId) {
        return jdbc.queryForObject("select status from purchase_order where purchase_order_id = ?", String.class, orderId);
    }

    private Instant orderChangedAt(Long orderId) {
        return jdbc.queryForObject("select updated_at from purchase_order where purchase_order_id = ?",
                Timestamp.class, orderId).toInstant();
    }

    private String lineStatus(Long lineId) {
        return jdbc.queryForObject("select line_status from purchase_order_item where purchase_order_item_id = ?", String.class, lineId);
    }

    /** 발주 필요 목록의 우유 줄 */
    private Map<String, Object> milkNeed() throws Exception {
        String body = call(get(ordersUrl + "/needs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> rows = JsonPath.read(body, "$[?(@.itemId == " + milkId + ")]");
        return rows.get(0);
    }

    private static BigDecimal num(Object value) {
        return new BigDecimal(value.toString());
    }

    private int ledgerRows() {
        return jdbc.queryForObject("select count(*) from inventory_transaction where store_id = ?", Integer.class, storeId);
    }

    // ---- 흐름 ----

    @Test
    void 발주가_없으면_마지막_변경_시각은_null이다() {
        assertThat(purchaseOrderService.lastChangedAt(storeId)).isNull();
        assertThat(purchaseOrderService.lastChangedAt(-1L)).isNull();
    }

    @Test
    void 마지막_변경_시각은_등록순서가_아닌_매장별_updated_at_최댓값이다() throws Exception {
        Long first = order(milkId, 1);
        Long second = order(beanId, 1);
        Instant latest = t0.plusSeconds(7200);
        jdbc.update("update purchase_order set updated_at = ? where purchase_order_id = ?", Timestamp.from(latest), first);
        jdbc.update("update purchase_order set updated_at = ? where purchase_order_id = ?", Timestamp.from(t0), second);
        jdbc.update("update purchase_order_item set updated_at = ? where store_id = ?", Timestamp.from(t0), storeId);

        Long otherStore = newStore(newMember(), 1);
        Long otherSupplier = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.manual(otherStore, "다른 거래처")).getId();
        Long otherOrder = purchaseOrderRepository.saveAndFlush(PurchaseOrder.manual(otherStore, otherSupplier,
                BigDecimal.ONE, BigDecimal.ZERO, t0, null, null, "test-" + UUID.randomUUID())).getId();
        assertThat(orderChangedAt(otherOrder)).isAfter(latest);

        assertThat(purchaseOrderService.lastChangedAt(storeId)).isEqualTo(latest);
        assertThat(purchaseOrderService.lastChangedAt(storeId)).isEqualTo(latest);
        assertThat(orderChangedAt(first)).isEqualTo(latest); // 조회가 변경 시각을 갱신하지 않는다
        assertThat(purchaseOrderService.lastChangedAt(otherStore)).isEqualTo(orderChangedAt(otherOrder));
    }

    @Test
    void 취소로_미입고_목록에서_빠져도_마지막_변경_시각에_반영한다() throws Exception {
        Long orderId = order(milkId, 1);
        jdbc.update("update purchase_order set updated_at = ? where purchase_order_id = ?", Timestamp.from(t0), orderId);

        cancel(orderId, null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));

        Instant canceledAt = orderChangedAt(orderId);
        assertThat(canceledAt).isAfter(t0);
        assertThat(purchaseOrderService.getOrders(memberId, storeId, List.of(PurchaseOrderStatus.REQUESTED), Pageable.unpaged()))
                .isEmpty();
        Instant changedAt = purchaseOrderService.lastChangedAt(storeId);
        assertThat(changedAt).isAfterOrEqualTo(canceledAt);

        cancel(orderId, null).andExpect(status().isOk());
        assertThat(purchaseOrderService.lastChangedAt(storeId)).isEqualTo(changedAt); // 중복 취소는 변경으로 세지 않는다
    }

    @Test
    void 입고가_완료된_발주의_상태_변경도_마지막_변경_시각에_반영한다() throws Exception {
        Long orderId = order(milkId, 1);
        jdbc.update("update purchase_order set updated_at = ? where purchase_order_id = ?", Timestamp.from(t0), orderId);

        receive(orderId, lineOf(orderId, milkId), 1, 0, 0).andExpect(status().isCreated());

        assertThat(orderStatus(orderId)).isEqualTo("RECEIVED");
        assertThat(orderChangedAt(orderId)).isAfter(t0);
        assertThat(purchaseOrderService.lastChangedAt(storeId)).isAfterOrEqualTo(orderChangedAt(orderId));
    }

    @Test
    void 품목_하나만_정리해_발주_상태가_같아도_마지막_변경_시각에_반영한다() throws Exception {
        Long orderId = order(milkId, 2, beanId, 3);
        Long milkLine = lineOf(orderId, milkId);
        jdbc.update("update purchase_order set updated_at = ? where purchase_order_id = ?", Timestamp.from(t0), orderId);
        jdbc.update("update purchase_order_item set updated_at = ? where purchase_order_id = ?", Timestamp.from(t0), orderId);
        Instant before = purchaseOrderService.lastChangedAt(storeId);
        int ledgerBefore = ledgerRows();

        close(orderId, milkLine, "품절").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REQUESTED"));

        assertThat(orderChangedAt(orderId)).isEqualTo(t0); // 발주 행은 갱신되지 않는다
        Instant lineAt = jdbc.queryForObject("select updated_at from purchase_order_item where purchase_order_item_id = ?",
                Timestamp.class, milkLine).toInstant();
        assertThat(purchaseOrderService.lastChangedAt(storeId)).isEqualTo(lineAt).isAfter(before);
        assertThat(purchaseOrderService.incomingQtyOf(storeId, List.of(milkId, beanId)))
                .doesNotContainKey(milkId).containsEntry(beanId, new BigDecimal("3000.000"));
        assertThat(ledgerRows()).isEqualTo(ledgerBefore);

        close(orderId, milkLine, "재요청").andExpect(status().isOk());
        assertThat(purchaseOrderService.lastChangedAt(storeId)).isEqualTo(lineAt);
    }

    @Test
    void 부분_입고_뒤_잔량을_닫으면_입고_예정에서_빠지고_필요량에_다시_잡힌다() throws Exception {
        Long orderId = order(milkId, 12);
        Long lineId = lineOf(orderId, milkId);
        receive(orderId, lineId, 8, 1, 1).andExpect(status().isCreated());   // 10팩 도착 (정상 8 → 재고 +8,000), 2팩 남음
        assertThat(num(milkNeed().get("incomingQty"))).isEqualByComparingTo("2000");
        assertThat(num(milkNeed().get("orderQty"))).isEqualByComparingTo("86");
        int ledgerBefore = ledgerRows();

        close(orderId, lineId, " 품절 ")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.lines[0].lineStatus").value("CLOSED_REMAINING"))
                .andExpect(jsonPath("$.lines[0].closeReason").value("품절"))      // 앞뒤 공백은 지운다
                .andExpect(jsonPath("$.lines[0].closedAt").isNotEmpty())
                .andExpect(jsonPath("$.lines[0].arrivedQty").value(10))
                .andExpect(jsonPath("$.lines[0].remainingQty").value(0));

        Map<String, Object> milk = milkNeed();
        assertThat(num(milk.get("incomingQty"))).isEqualByComparingTo("0");
        assertThat(num(milk.get("estimatedQty"))).isEqualByComparingTo("28000");   // 재고는 그대로
        assertThat(num(milk.get("needQty"))).isEqualByComparingTo("88000");        // 116,000 − 28,000 − 0
        assertThat(num(milk.get("orderQty"))).isEqualByComparingTo("88");
        assertThat(ledgerRows()).isEqualTo(ledgerBefore);                           // 장부 변화 없음
    }

    @Test
    void 줄_하나를_닫은_뒤_나머지를_다_받으면_발주는_CLOSED_모두_받으면_RECEIVED() throws Exception {
        Long orderId = order(milkId, 5, beanId, 3);
        Long milkLine = lineOf(orderId, milkId);
        Long beanLine = lineOf(orderId, beanId);

        close(orderId, milkLine, "다른 곳에서 샀음").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REQUESTED"));                // 아무것도 안 받았고 남은 줄이 있다
        receive(orderId, beanLine, 3, 0, 0).andExpect(status().isCreated());
        assertThat(orderStatus(orderId)).isEqualTo("CLOSED");                       // 전에는 PARTIALLY_RECEIVED 로 남았다

        // 일부만 받은 줄이 남아 있으면 PARTIALLY_RECEIVED 유지
        Long partial = order(milkId, 5, beanId, 3);
        receive(partial, lineOf(partial, milkId), 2, 0, 0).andExpect(status().isCreated());
        close(partial, lineOf(partial, beanId), "거래처 사정").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PARTIALLY_RECEIVED"));

        // 닫은 줄 없이 모두 받으면 그대로 RECEIVED
        Long full = order(milkId, 1, beanId, 1);
        receive(full, lineOf(full, milkId), 1, 0, 0).andExpect(status().isCreated());
        receive(full, lineOf(full, beanId), 1, 0, 0).andExpect(status().isCreated());
        assertThat(orderStatus(full)).isEqualTo("RECEIVED");
    }

    @Test
    void 닫힌_줄은_더_받지_않고_다시_닫으면_그대로_다_받은_줄은_409() throws Exception {
        Long orderId = order(milkId, 5, beanId, 3);
        Long milkLine = lineOf(orderId, milkId);
        Long beanLine = lineOf(orderId, beanId);
        close(orderId, milkLine, "품절").andExpect(status().isOk());
        String firstClosedAt = jdbc.queryForObject("select closed_at::text from purchase_order_item where purchase_order_item_id = ?",
                String.class, milkLine);

        receive(orderId, milkLine, 1, 0, 0).andExpect(status().isBadRequest());   // 닫힌 줄은 입고 확정 400
        close(orderId, milkLine, "다른 이유").andExpect(status().isOk())            // 두 번 눌러도 같은 결과, 처음 값 유지
                .andExpect(jsonPath("$.lines[0].closeReason").value("품절"));
        assertThat(jdbc.queryForObject("select closed_at::text from purchase_order_item where purchase_order_item_id = ?",
                String.class, milkLine)).isEqualTo(firstClosedAt);

        receive(orderId, beanLine, 3, 0, 0).andExpect(status().isCreated());
        close(orderId, beanLine, "품절").andExpect(status().isConflict())            // 다 받은 줄
                .andExpect(jsonPath("$.code").value("CONFLICT"));
    }

    @Test
    void 입고_확정_재요청_응답도_정리한_품목은_남은_수량_0() throws Exception {
        Long orderId = order(milkId, 12);
        Long milkLine = lineOf(orderId, milkId);
        String key = UUID.randomUUID().toString();
        String body = """
                {"lines": [{"purchaseOrderItemId": %d, "arrivedQty": 10, "normalQty": 10, "arrivedAt": "%s"}]}"""
                .formatted(milkLine, kst(t0.plusSeconds(3600)));
        call(post(ordersUrl + "/" + orderId + "/receipts").header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.lines[0].remainingQty").value(2));
        close(orderId, milkLine, "품절").andExpect(status().isOk());

        // 같은 키로 다시 보내면 처음 입고 확인 + 지금 상태. 남은 수량은 상세와 같이 0
        call(post(ordersUrl + "/" + orderId + "/receipts").header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is2xxSuccessful())
                .andExpect(jsonPath("$.replayed").value(true))
                .andExpect(jsonPath("$.lines[0].lineStatus").value("CLOSED_REMAINING"))
                .andExpect(jsonPath("$.lines[0].remainingQty").value(0));
        call(get(ordersUrl + "/" + orderId)).andExpect(jsonPath("$.lines[0].remainingQty").value(0));
    }

    @Test
    void 전송_전_발주는_품목을_정리할_수_없고_취소만_된다() throws Exception {
        Long orderId = order(milkId, 5, beanId, 3);
        jdbc.update("update purchase_order set order_method = 'API', status = 'READY_TO_SEND' where purchase_order_id = ?", orderId);

        close(orderId, lineOf(orderId, milkId), "품절").andExpect(status().isConflict());
        assertThat(lineStatus(lineOf(orderId, milkId))).isEqualTo("ORDERED");
        assertThat(orderStatus(orderId)).isEqualTo("READY_TO_SEND");
        cancel(orderId, null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));
    }

    @Test
    void 아무것도_안_온_발주의_품목을_모두_정리하면_CANCELED_가_아니라_CLOSED() throws Exception {
        Long orderId = order(milkId, 5);
        close(orderId, lineOf(orderId, milkId), "거래처 사정").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"));
        cancel(orderId, null).andExpect(status().isConflict());                      // 끝난 발주
        assertThat(orderStatus(orderId)).isEqualTo("CLOSED");
    }

    @Test
    void 결과_불명_발주는_닫거나_취소할_수_없다() throws Exception {
        Long orderId = order(milkId, 5);
        jdbc.update("update purchase_order set status = 'NEEDS_CHECK' where purchase_order_id = ?", orderId);

        close(orderId, lineOf(orderId, milkId), "품절").andExpect(status().isConflict());
        cancel(orderId, null).andExpect(status().isConflict());
        assertThat(lineStatus(lineOf(orderId, milkId))).isEqualTo("ORDERED");
        assertThat(num(milkNeed().get("incomingQty"))).isEqualByComparingTo("5000");   // 그대로 입고 예정
    }

    @Test
    void 잘못_등록한_직접_발주를_취소하면_CANCELED_이고_줄이_모두_닫힌다() throws Exception {
        Long orderId = order(milkId, 12, beanId, 2);
        int ledgerBefore = ledgerRows();

        cancel(orderId, "{\"reason\": \" 잘못 등록 \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELED"))
                .andExpect(jsonPath("$.lines[0].lineStatus").value("CLOSED_REMAINING"))
                .andExpect(jsonPath("$.lines[0].closeReason").value("발주 취소: 잘못 등록"))
                .andExpect(jsonPath("$.lines[1].lineStatus").value("CLOSED_REMAINING"));
        assertThat(num(milkNeed().get("incomingQty"))).isEqualByComparingTo("0");
        assertThat(ledgerRows()).isEqualTo(ledgerBefore);

        cancel(orderId, null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));   // 다시 눌러도 그대로
        receive(orderId, lineOf(orderId, milkId), 1, 0, 0).andExpect(status().isBadRequest());

        // 이유 없이 취소 (본문 없음)
        Long noReason = order(milkId, 1);
        cancel(noReason, null).andExpect(status().isOk()).andExpect(jsonPath("$.lines[0].closeReason").value("발주 취소"));
    }

    @Test
    void 도착이_있거나_이미_보낸_주문은_취소할_수_없고_전송_전이면_된다() throws Exception {
        Long arrived = order(milkId, 5);
        receive(arrived, lineOf(arrived, milkId), 1, 0, 0).andExpect(status().isCreated());
        cancel(arrived, null).andExpect(status().isConflict());

        Long sent = order(milkId, 5);
        jdbc.update("update purchase_order set order_method = 'BROWSER' where purchase_order_id = ?", sent);
        cancel(sent, null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertThat(orderStatus(sent)).isEqualTo("REQUESTED");

        Long notSent = order(milkId, 5);
        jdbc.update("update purchase_order set order_method = 'API', status = 'READY_TO_SEND' where purchase_order_id = ?", notSent);
        cancel(notSent, null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));

        Long received = order(milkId, 1);
        receive(received, lineOf(received, milkId), 1, 0, 0).andExpect(status().isCreated());
        cancel(received, null).andExpect(status().isConflict());                     // 끝난 발주
    }

    @Test
    void 다른_매장_403_없는_발주_다른_발주의_줄_404_잘못된_이유_400() throws Exception {
        Long orderId = order(milkId, 5);
        Long lineId = lineOf(orderId, milkId);
        Long other = order(beanId, 1);

        Long stranger = newMember();
        call(stranger, post(ordersUrl + "/" + orderId + "/lines/" + lineId + "/close").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\": \"품절\"}")).andExpect(status().isForbidden());
        call(stranger, post(ordersUrl + "/" + orderId + "/cancel")).andExpect(status().isForbidden());

        close(999_999_999L, lineId, "품절").andExpect(status().isNotFound());
        close(other, lineId, "품절").andExpect(status().isNotFound());               // 다른 발주의 줄
        cancel(999_999_999L, null).andExpect(status().isNotFound());
        // 같은 회원의 다른 매장 번호로 부르면 그 매장에 이 발주가 없다
        Long otherStore = newStore(memberId, 2);
        call(post("/api/stores/" + otherStore + "/purchase-orders/" + orderId + "/cancel")).andExpect(status().isNotFound());

        close(orderId, lineId, null).andExpect(status().isBadRequest());
        close(orderId, lineId, "  ").andExpect(status().isBadRequest());
        close(orderId, lineId, "가".repeat(256)).andExpect(status().isBadRequest());
        cancel(orderId, "{\"reason\": \"" + "가".repeat(241) + "\"}").andExpect(status().isBadRequest());
        assertThat(lineStatus(lineId)).isEqualTo("ORDERED");
    }

    @Test
    void 닫기와_입고_확정이_동시에_와도_하나만_반영되고_남은_수량을_넘지_않는다() throws Exception {
        Long orderId = order(milkId, 12);
        Long lineId = lineOf(orderId, milkId);
        receive(orderId, lineId, 10, 0, 0).andExpect(status().isCreated());   // 2팩 남음

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> receiving = pool.submit(() -> {
                start.await();
                return receive(orderId, lineId, 2, 0, 0).andReturn().getResponse().getStatus();
            });
            Future<Integer> closing = pool.submit(() -> {
                start.await();
                return close(orderId, lineId, "품절").andReturn().getResponse().getStatus();
            });
            start.countDown();
            int receiptStatus = receiving.get();
            int closeStatus = closing.get();

            BigDecimal arrived = jdbc.queryForObject("select coalesce(sum(arrived_qty), 0) from receipt_item where purchase_order_item_id = ?",
                    BigDecimal.class, lineId);
            if (receiptStatus == 201) {          // 입고가 먼저: 다 받아서 닫기는 409
                assertThat(closeStatus).isEqualTo(409);
                assertThat(lineStatus(lineId)).isEqualTo("RECEIVED");
                assertThat(arrived).isEqualByComparingTo("12");
            } else {                             // 닫기가 먼저: 닫힌 줄이라 입고는 400
                assertThat(receiptStatus).isEqualTo(400);
                assertThat(closeStatus).isEqualTo(200);
                assertThat(lineStatus(lineId)).isEqualTo("CLOSED_REMAINING");
                assertThat(arrived).isEqualByComparingTo("10");
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
