package com.nansogong;

import com.jayway.jsonpath.JsonPath;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryStockCount;
import com.nansogong.model.InventoryTransaction;
import com.nansogong.model.InventoryTransactionType;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.InventoryTransactionRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.PurchaseNeedService;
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
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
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
 * 발주 필요량 흐름 (#222): 실제 DB(Testcontainers)에 품목 · 초기 재고 · 발주 · 입고를 넣고
 * 필요 목록(GET /purchase-orders/needs) · 재고 현황의 입고 예정 · 계약 메서드를 확인한다.
 *
 * 우유 (ML, 1팩 = 1000ml): 초기 재고 20,000 · 발주 검토 기준 30,000 · 목표 116,000 · 주 거래처 ○○유통(배송 1일)
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PurchaseNeedFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired InventoryStockCountRepository inventoryStockCountRepository;
    @Autowired InventoryTransactionRepository inventoryTransactionRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired PurchaseNeedService purchaseNeedService;
    @Autowired PurchaseOrderService purchaseOrderService;
    @Autowired JdbcTemplate jdbc;

    MockMvc mockMvc;
    Long memberId, storeId, supplierId, milkId;
    String ordersUrl;

    /** 초기 재고 기준 시각: 사흘 전 정각 */
    final Instant t0 = Instant.now().minus(Duration.ofDays(3)).truncatedTo(ChronoUnit.HOURS);

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId, 1);
        supplierId = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(storeId, "○○유통", PurchaseOrderChannel.MANUAL, "02-123-4567", 1)).getId();
        milkId = item("우유", ItemUnit.ML, "1000", "30000", "116000", supplierId, "20000");
        ordersUrl = "/api/stores/" + storeId + "/purchase-orders";
    }

    // ---- 준비 도우미 ----

    private Long newMember() {
        return memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner, int seq) {
        return storeRepository.save(Store.create(owner, "%09d%d".formatted(owner, seq), "필요량카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    /** 품목 + 기준(없으면 null) + 주 거래처 + 초기 재고(없으면 null) */
    private Long item(String name, ItemUnit unit, String packSize, String reorderPoint, String targetQty, Long supplier, String initial) {
        InventoryItem item = inventoryItemRepository.save(InventoryItem.create(storeId, name, ItemType.INGREDIENT, null, unit,
                packSize == null ? null : "팩", packSize == null ? null : new BigDecimal(packSize)));
        // 운영 기준 칸은 등록(INSERT) 때 저장하지 않는다 (산정 작업만 바꾼다) → 저장한 뒤 바꾼다
        item.applyPolicy(reorderPoint == null ? null : new BigDecimal(reorderPoint), targetQty == null ? null : new BigDecimal(targetQty), Map.of());
        item.changePurchaseSetting(supplier, null);
        Long id = inventoryItemRepository.saveAndFlush(item).getId();
        if (initial != null) {
            inventoryStockCountRepository.save(InventoryStockCount.initial(storeId, id, new BigDecimal(initial), t0, null));
        }
        return id;
    }

    private ResultActions call(Long member, MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(member)))));
    }

    private String kst(Instant at) {
        return at.atOffset(ZoneOffset.ofHours(9)).toString();
    }

    /** ○○유통에 품목 qty 팩 직접 발주 → 발주 번호 */
    private Long order(Long itemId, String qty) throws Exception {
        return order(itemId, qty, null);
    }

    /** expectedArrival: 도착 예정일 (없으면 null) */
    private Long order(Long itemId, String qty, LocalDate expectedArrival) throws Exception {
        String arrival = expectedArrival == null ? "null" : "\"" + expectedArrival + "\"";
        String body = call(memberId, post(ordersUrl).header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"supplierId": %d, "orderedAt": "%s", "expectedArrival": %s,
                         "lines": [{"itemId": %d, "quantity": %s, "unitPrice": 2500, "productName": "서울우유 1L"}]}
                        """.formatted(supplierId, kst(t0.plusSeconds(60)), arrival, itemId, qty)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private Long lineOf(Long orderId) {
        return jdbc.queryForObject("select purchase_order_item_id from purchase_order_item where purchase_order_id = ?", Long.class, orderId);
    }

    /** 발주의 한 줄에 도착 (정상 · 파손 · 오배송) */
    private void receive(Long orderId, int normal, int damaged, int wrong) throws Exception {
        call(memberId, post(ordersUrl + "/" + orderId + "/receipts").header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"lines": [{"purchaseOrderItemId": %d, "arrivedQty": %d, "normalQty": %d, "damagedQty": %d, "wrongQty": %d,
                                    "arrivedAt": "%s"}]}""".formatted(lineOf(orderId), normal + damaged + wrong, normal, damaged, wrong,
                        kst(t0.plusSeconds(3600)))))
                .andExpect(status().isCreated());
    }

    private ResultActions needs() throws Exception {
        return call(memberId, get(ordersUrl + "/needs")).andExpect(status().isOk());
    }

    /** 목록에서 그 품목 줄 */
    private Map<String, Object> needOf(Long itemId) throws Exception {
        String body = needs().andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> rows = JsonPath.read(body, "$[?(@.itemId == " + itemId + ")]");
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static BigDecimal num(Object value) {
        return value == null ? null : new BigDecimal(value.toString());
    }

    // ---- 흐름 ----

    @Test
    void 부족_품목의_필요량과_구매_수량_주_거래처를_돌려준다() throws Exception {
        order(milkId, "12");   // 12팩 = 12,000ml 입고 예정

        needs()
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].itemId").value(milkId))
                .andExpect(jsonPath("$[0].status").value("SHORTAGE"))
                .andExpect(jsonPath("$[0].estimatedQty").value(20000))
                .andExpect(jsonPath("$[0].incomingQty").value(12000))
                .andExpect(jsonPath("$[0].targetQty").value(116000))
                .andExpect(jsonPath("$[0].needQty").value(84000))          // 116,000 − 20,000 − 12,000
                .andExpect(jsonPath("$[0].orderQty").value(84))
                .andExpect(jsonPath("$[0].purchaseUnit").value("팩"))
                .andExpect(jsonPath("$[0].supplierId").value(supplierId))
                .andExpect(jsonPath("$[0].supplierName").value("○○유통"))
                .andExpect(jsonPath("$[0].orderChannel").value("MANUAL"))
                .andExpect(jsonPath("$[0].leadTimeDays").value(1))
                .andExpect(jsonPath("$[0].reasons.length()").value(0));

        // 재고 현황에도 입고 예정이 보인다 (추정 재고에는 들어가지 않는다)
        call(memberId, get("/api/stores/" + storeId + "/inventory-items/stocks")).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].estimatedQty").value(20000))
                .andExpect(jsonPath("$.content[0].incomingQty").value(12000));
    }

    @Test
    void 부분_입고_뒤에는_남은_수량만_입고_예정이고_파손_오배송도_도착으로_센다() throws Exception {
        Long orderId = order(milkId, "12");
        receive(orderId, 8, 1, 1);   // 10팩 도착 (정상 8 → 재고 +8,000), 2팩 남음

        Map<String, Object> milk = needOf(milkId);
        assertThat(num(milk.get("estimatedQty"))).isEqualByComparingTo("28000");
        assertThat(num(milk.get("incomingQty"))).isEqualByComparingTo("2000");
        assertThat(num(milk.get("needQty"))).isEqualByComparingTo("86000");   // 116,000 − 28,000 − 2,000
        assertThat(num(milk.get("orderQty"))).isEqualByComparingTo("86");

        receive(orderId, 2, 0, 0);   // 다 도착 → 줄 RECEIVED → 입고 예정 0
        assertThat(num(needOf(milkId).get("incomingQty"))).isEqualByComparingTo("0");
    }

    @Test
    void 닫힌_줄과_취소_발주는_빼고_결과_불명_발주는_넣는다() throws Exception {
        Long closedLine = order(milkId, "5");
        Long canceled = order(milkId, "7");
        Long unknown = order(milkId, "3");
        jdbc.update("update purchase_order_item set line_status = 'CLOSED_REMAINING' where purchase_order_id = ?", closedLine);
        jdbc.update("update purchase_order set status = 'CANCELED' where purchase_order_id = ?", canceled);
        jdbc.update("update purchase_order set status = 'NEEDS_CHECK' where purchase_order_id = ?", unknown);

        assertThat(num(needOf(milkId).get("incomingQty"))).isEqualByComparingTo("3000");   // 결과 불명 3팩만
        assertThat(purchaseOrderService.incomingQtyOf(storeId, List.of(milkId))).containsEntry(milkId, new BigDecimal("3000.000"));
        // 다른 매장 번호로 물으면 이 매장 발주는 보이지 않는다
        Long otherStore = newStore(memberId, 2);
        assertThat(purchaseOrderService.incomingQtyOf(otherStore, List.of(milkId))).isEmpty();
    }

    @Test
    void 도착_예정일이_지난_입고_예정은_INCOMING_OVERDUE_로_알린다() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        Long late = order(milkId, "100", today.minusDays(1));    // 어제 오기로 했는데 안 옴 → 목표를 채워 필요량 0
        order(milkId, "3", today);                               // 오늘 도착 예정은 아직 지난 것이 아니다
        order(milkId, "2", null);                                // 도착 예정일이 없으면 판단하지 않는다

        Map<String, Object> milk = needOf(milkId);
        assertThat(num(milk.get("incomingQty"))).isEqualByComparingTo("105000");
        assertThat(num(milk.get("overdueIncomingQty"))).isEqualByComparingTo("100000");
        assertThat(num(milk.get("needQty"))).isEqualByComparingTo("0");
        assertThat(milk.get("reasons")).isEqualTo(List.of("COVERED_BY_INCOMING", "INCOMING_OVERDUE"));

        // 일부가 도착하면 남은 양만 지난 양으로 센다
        receive(late, 5, 0, 0);                                   // 5팩 도착 → 재고 25,000 (아직 부족)
        milk = needOf(milkId);
        assertThat(num(milk.get("overdueIncomingQty"))).isEqualByComparingTo("95000");
        assertThat(purchaseOrderService.overdueIncomingQtyOf(storeId, List.of(milkId))).containsEntry(milkId, new BigDecimal("95000.000"));

        // 끝난 줄은 입고 예정에서도 지난 양에서도 빠진다 (정리 API 흐름은 PurchaseOrderCloseFlowTest, 여기서는 DB 로 끝낸다)
        jdbc.update("update purchase_order_item set line_status = 'CLOSED_REMAINING' where purchase_order_id = ?", late);
        milk = needOf(milkId);
        assertThat(num(milk.get("overdueIncomingQty"))).isEqualByComparingTo("0");
        assertThat(num(milk.get("incomingQty"))).isEqualByComparingTo("5000");      // 오늘 3팩 + 날짜 없음 2팩
        assertThat(num(milk.get("needQty"))).isEqualByComparingTo("86000");         // 116,000 − 25,000 − 5,000 → 다시 필요량으로 잡힘
        assertThat(milk.get("reasons")).isEqualTo(List.of());
        assertThat(purchaseOrderService.overdueIncomingQtyOf(storeId, List.of(milkId))).isEmpty();
    }

    @Test
    void 사유별로_계산하지_않거나_함께_알려_주고_여유_품목은_목록에_없다() throws Exception {
        Long noInit = item("원두", ItemUnit.G, "1000", "3000", "10000", supplierId, null);
        Long negative = item("시럽", ItemUnit.ML, "1000", "3000", "10000", supplierId, "100");
        inventoryTransactionRepository.save(InventoryTransaction.adjustment(storeId, negative, InventoryTransactionType.LOSS,
                new BigDecimal("-500"), null, t0.plusSeconds(600), "loss-" + UUID.randomUUID(), "쏟음"));
        Long noTarget = item("컵", ItemUnit.EA, "50", null, null, supplierId, "0");             // 0개 = 부족, 기준 없음
        Long covered = item("크림", ItemUnit.ML, "1000", "3000", "10000", supplierId, "2000");
        order(covered, "10");                                                                    // 10,000 들어옴 → 목표 채움
        Long noPack = item("소금", ItemUnit.G, null, "2000", "5000", supplierId, "1000");
        Long noSupplier = item("버터", ItemUnit.G, "450", "1000", "4500", null, "500");
        Long enough = item("설탕", ItemUnit.G, "1000", "1000", "5000", supplierId, "4000");
        Long noThreshold = item("소스", ItemUnit.ML, "500", null, null, supplierId, "800");
        Long inactive = item("옛우유", ItemUnit.ML, "1000", "30000", "116000", supplierId, "100");
        InventoryItem old = inventoryItemRepository.findById(inactive).orElseThrow();
        old.deactivate();
        inventoryItemRepository.save(old);

        assertThat(needOf(noInit).get("reasons")).isEqualTo(List.of("NOT_INITIALIZED"));
        assertThat(needOf(noInit).get("needQty")).isNull();
        assertThat(needOf(negative).get("reasons")).isEqualTo(List.of("CHECK_NEEDED"));
        assertThat(needOf(noTarget).get("reasons")).isEqualTo(List.of("NO_TARGET"));
        assertThat(needOf(noTarget).get("orderQty")).isNull();
        assertThat(needOf(covered).get("reasons")).isEqualTo(List.of("COVERED_BY_INCOMING"));
        assertThat(num(needOf(covered).get("needQty"))).isEqualByComparingTo("0");
        assertThat(needOf(noPack).get("reasons")).isEqualTo(List.of("NO_PACK_SIZE"));
        assertThat(num(needOf(noPack).get("needQty"))).isEqualByComparingTo("4000");
        assertThat(needOf(noPack).get("orderQty")).isNull();
        Map<String, Object> butter = needOf(noSupplier);
        assertThat(butter.get("reasons")).isEqualTo(List.of("NO_SUPPLIER"));
        assertThat(num(butter.get("orderQty"))).isEqualByComparingTo("9");                    // 4,000 ÷ 450 = 8.9 → 9
        assertThat(butter.get("supplierName")).isNull();
        assertThat(needOf(enough)).isNull();
        assertThat(needOf(noThreshold)).isNull();
        assertThat(needOf(inactive)).isNull();

        // 필요량을 계산한 품목이 먼저, 그다음 계산하지 못한 품목. 같은 무리 안은 이름 순
        String body = needs().andReturn().getResponse().getContentAsString();
        List<String> names = JsonPath.read(body, "$[*].name");
        assertThat(names).containsExactly("버터", "소금", "우유", "크림", "시럽", "원두", "컵");
    }

    @Test
    void 다른_매장은_403이고_계약은_고른_품목만_상태와_관계없이_계산한다() throws Exception {
        Long stranger = newMember();
        call(stranger, get(ordersUrl + "/needs")).andExpect(status().isForbidden());

        Long sugar = item("설탕", ItemUnit.G, "1000", "1000", "5000", supplierId, "4000");   // 여유
        Long otherStore = newStore(memberId, 2);
        var needs = purchaseNeedService.needsOf(storeId, Arrays.asList(milkId, sugar, null, 999_999_999L));
        assertThat(needs).extracting(n -> n.itemId()).containsExactly(sugar, milkId);   // 이름 순 (설탕 · 우유). null · 없는 번호는 빠진다
        assertThat(purchaseNeedService.needsOf(otherStore, List.of(milkId))).isEmpty();
        var sugarNeed = needs.stream().filter(n -> n.itemId().equals(sugar)).findFirst().orElseThrow();
        assertThat(sugarNeed.needQty()).isEqualByComparingTo("1000");   // 5,000 − 4,000 (여유여도 계약은 계산한다)
        assertThat(sugarNeed.reasons()).isEmpty();
    }
}
