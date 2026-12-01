package com.nansogong;

import com.nansogong.dto.ExpenseConfirmationRequest;
import com.nansogong.dto.PosOrder;
import com.nansogong.dto.PosOrder.Line;
import com.nansogong.model.ExpenseCategory;
import com.nansogong.model.ExpenseConfirmationStatus;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.ItemCost;
import com.nansogong.model.ItemCostSource;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.RecipeItem;
import com.nansogong.model.RecipeSource;
import com.nansogong.model.SalesDeductStatus;
import com.nansogong.model.SalesOrder;
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.RecipeItemRepository;
import com.nansogong.repository.SalesOrderItemRepository;
import com.nansogong.repository.SalesOrderRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.ExpenseService;
import com.nansogong.service.InventoryDeductService;
import com.nansogong.service.SalesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 예상 이익 흐름 (구현-5-5, #174): 비용 등록 → POS 판매 저장 → 재고 차감(· 취소 환원) → GET /sales/costs 와 /sales/profit 을
 * 실제 DB(Testcontainers)로 따라간다. 준비 데이터는 SalesCostFlowTest 와 같다.
 *
 * 11-02 ~ 11-03: 매출 15,000 · 재료 원가 2,850 · 운영 비용 25,000 → 예상 이익 −12,850 (손실)
 * 11월 확인: RENT · OTHER 입력 확인, PAYROLL 해당 없음, FEE · UTILITY 미확인
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class SalesProfitFlowTest {

    static final Instant RECIPE_FROM = Instant.parse("2025-01-01T00:00:00Z");

    @Autowired WebApplicationContext context;
    @Autowired SalesService salesService;
    @Autowired InventoryDeductService inventoryDeductService;
    @Autowired ExpenseService expenseService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired IntegrationRepository integrationRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired PosMenuMappingRepository mappingRepository;
    @Autowired RecipeItemRepository recipeItemRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired ItemCostRepository itemCostRepository;
    @Autowired SalesOrderRepository salesOrderRepository;
    @Autowired SalesOrderItemRepository salesOrderItemRepository;
    @Autowired JdbcTemplate jdbc;

    MockMvc mockMvc;
    Long memberId, storeId, integrationId;
    String base;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId);
        base = "/api/stores/" + storeId + "/sales";
        integrationId = integrationRepository.save(
                Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-" + UUID.randomUUID(), "test/ref")).getId();
        jdbc.update("UPDATE integration SET last_synced_at = ? WHERE integration_id = ?",
                Timestamp.from(kst("2026-11-03T23:00:00")), integrationId);

        Long milkId = inventoryItemRepository.save(InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, null, null)).getId();
        Long beanId = inventoryItemRepository.save(InventoryItem.create(storeId, "원두", ItemType.INGREDIENT, null, ItemUnit.G, null, null)).getId();
        itemCostRepository.save(ItemCost.create(storeId, milkId, new BigDecimal("2.5"), RECIPE_FROM, ItemCostSource.MANUAL, null));
        itemCostRepository.save(ItemCost.create(storeId, beanId, new BigDecimal("25"), RECIPE_FROM, ItemCostSource.MANUAL, null));
        Long latteId = menuRepository.save(Menu.create(storeId, "카페라떼", "커피", new BigDecimal("5000"), MenuSource.POS)).getId();
        recipeItemRepository.save(RecipeItem.create(storeId, latteId, milkId, new BigDecimal("200"), RecipeAppliesTo.ALL, RecipeSource.OWNER, RECIPE_FROM));
        recipeItemRepository.save(RecipeItem.create(storeId, latteId, beanId, new BigDecimal("18"), RecipeAppliesTo.ALL, RecipeSource.OWNER, RECIPE_FROM));
        PosMenuMapping mapping = PosMenuMapping.unmapped(storeId, integrationId, "M001", "", "카페라떼");
        mapping.mapTo(latteId);
        mappingRepository.save(mapping);

        // 판매 A · B
        assertThat(inventoryDeductService.deductForSale(save("A", "2026-11-02T09:00:00", "M001", 5000, 2, 0))).isEqualTo(SalesDeductStatus.DONE);
        Long b = save("B", "2026-11-02T10:00:00", "M001", 5000, 2, 0);
        inventoryDeductService.deductForSale(b);
        save("B", "2026-11-02T10:00:00", "M001", 5000, 2, 1);   // 1잔 취소 수신
        assertThat(inventoryDeductService.applyCancel(b)).isTrue();

        // 운영 비용
        expense("RENT", "300000", "2026-11-01", "2026-11-30", "EVEN", "APPLIED");
        expense("OTHER", "5000", "2026-11-02", "2026-11-02", "ON_DATE", "APPLIED");
        expense("RENT", "300000", "2026-11-01", "2026-11-30", "EVEN", "DUPLICATE_CANDIDATE");
        confirm(ExpenseCategory.RENT, ExpenseConfirmationStatus.CONFIRMED);
        confirm(ExpenseCategory.OTHER, ExpenseConfirmationStatus.CONFIRMED);
        confirm(ExpenseCategory.PAYROLL, ExpenseConfirmationStatus.NOT_APPLICABLE);
    }

    @Test
    void 비용_원가율_예상_이익이_같은_숫자로_이어진다() throws Exception {
        call("/costs", "2026-11-02", "2026-11-03")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.salesAmount").value(15000))
                .andExpect(jsonPath("$.material.amount").value(2850))
                .andExpect(jsonPath("$.operatingCost").value(25000))
                .andExpect(jsonPath("$.costRate").value(19.0))
                .andExpect(jsonPath("$.totalCost").value(27850))
                .andExpect(jsonPath("$.material.share").value(10.2))
                .andExpect(jsonPath("$.categories[0].share").value(71.8));

        // 예상 이익 응답 하나에 원가율 · 비용 구성까지 같은 시점 값으로 들어 있다 (화면은 이것만 조회, PR #190 리뷰)
        call("2026-11-02", "2026-11-03")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.salesAmount").value(15000))
                .andExpect(jsonPath("$.material.amount").value(2850))
                .andExpect(jsonPath("$.operatingCost").value(25000))
                .andExpect(jsonPath("$.expectedProfit").value(-12850))           // 15,000 − 2,850 − 25,000 (손실)
                .andExpect(jsonPath("$.profitRate").value(nullValue()))         // 비용 미확인이면 이익률 없음
                .andExpect(jsonPath("$.status").value("EXPENSES_UNCONFIRMED"))   // FEE · UTILITY 미확인
                .andExpect(jsonPath("$.missing").value(contains("EXPENSE_UNCONFIRMED")))
                .andExpect(jsonPath("$.unconfirmed[*].category").value(contains("FEE", "UTILITY")))
                .andExpect(jsonPath("$.categories", hasSize(5)))
                .andExpect(jsonPath("$.categories[0].amount").value(20000))
                .andExpect(jsonPath("$.costRate").value(19.0))
                .andExpect(jsonPath("$.totalCost").value(27850))
                .andExpect(jsonPath("$.material.share").value(10.2))
                .andExpect(jsonPath("$.categories[0].share").value(71.8))
                .andExpect(jsonPath("$.categories[2].confirmed").value(false))
                .andExpect(jsonPath("$.expenses", hasSize(2)))                   // 중복 후보 월세는 내역에도 없다
                .andExpect(jsonPath("$.expenses[0].category").value("RENT"))
                .andExpect(jsonPath("$.expenses[0].amount").value(300000))
                .andExpect(jsonPath("$.expenses[0].allocation").value("EVEN"))
                .andExpect(jsonPath("$.expenses[0].appliedAmount").value(20000))  // 300,000 × 2 ÷ 30
                .andExpect(jsonPath("$.expenses[1].category").value("OTHER"))
                .andExpect(jsonPath("$.expenses[1].appliedAmount").value(5000))
                .andExpect(jsonPath("$.basis", hasSize(6)))
                .andExpect(jsonPath("$.assumptions", hasSize(4)));
    }

    @Test
    void 비용_입력을_모두_확인하면_CONFIRMED() throws Exception {
        confirm(ExpenseCategory.FEE, ExpenseConfirmationStatus.NOT_APPLICABLE);
        confirm(ExpenseCategory.UTILITY, ExpenseConfirmationStatus.NOT_APPLICABLE);

        call("2026-11-02", "2026-11-03")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expectedProfit").value(-12850))
                .andExpect(jsonPath("$.profitRate").value(-85.7))                // 손실은 음수 %
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.missing", empty()))
                .andExpect(jsonPath("$.unconfirmed", empty()));
    }

    @Test
    void 비용을_수정하면_예상_이익을_다시_계산하고_그_달_확인을_푼다() throws Exception {
        call("2026-11-02", "2026-11-03")
                .andExpect(jsonPath("$.expectedProfit").value(-12850))
                .andExpect(jsonPath("$.categories[0].confirmed").value(true));

        Long rentId = jdbc.queryForObject(
                "SELECT expense_id FROM expense WHERE store_id = ? AND category = 'RENT' AND status = 'APPLIED'", Long.class, storeId);
        mockMvc.perform(put(base + "/expenses/" + rentId).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"category":"RENT","amount":600000,"periodStart":"2026-11-01","periodEnd":"2026-11-30","allocation":"EVEN"}
                                """)
                        .with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))))
                .andExpect(status().isOk());

        call("2026-11-02", "2026-11-03")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.operatingCost").value(45000))             // 월세 2일분 40,000 + 기타 5,000
                .andExpect(jsonPath("$.expectedProfit").value(-32850))           // 15,000 − 2,850 − 45,000
                .andExpect(jsonPath("$.expenses[0].amount").value(600000))
                .andExpect(jsonPath("$.expenses[0].appliedAmount").value(40000))
                .andExpect(jsonPath("$.categories[0].confirmed").value(false))   // 수정한 달 · 분류의 확인이 풀린다
                .andExpect(jsonPath("$.unconfirmed[*].category").value(contains("RENT", "FEE", "UTILITY")));
    }

    @Test
    void 원가_미확인_판매가_있으면_예상_이익은_null이고_확인된_값은_준다() throws Exception {
        save("C", "2026-11-03T09:00:00", "M001", 5000, 1, 0);                    // 차감 전 (PENDING)

        call("2026-11-02", "2026-11-03")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expectedProfit").value(nullValue()))
                .andExpect(jsonPath("$.status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.missing").value(contains("MATERIAL_COST_UNCONFIRMED", "EXPENSE_UNCONFIRMED")))
                .andExpect(jsonPath("$.salesAmount").value(20000))
                .andExpect(jsonPath("$.material.amount").value(nullValue()))
                .andExpect(jsonPath("$.material.confirmedAmount").value(2850))
                .andExpect(jsonPath("$.material.missingItems.NOT_DEDUCTED").value(1))
                .andExpect(jsonPath("$.operatingCost").value(25000));
    }

    @Test
    void 받지_못한_날이_있으면_예상_이익은_null() throws Exception {
        // 11-04 는 POS 마지막 동기화(11-03) 뒤라 받지 못한 날
        call("2026-11-02", "2026-11-04")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expectedProfit").value(nullValue()))
                .andExpect(jsonPath("$.status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.missing").value(contains("SALES_NOT_RECEIVED", "EXPENSE_UNCONFIRMED")))
                .andExpect(jsonPath("$.salesFullyReceived").value(false))
                .andExpect(jsonPath("$.operatingCost").value(35000));
    }

    @Test
    void 남의_매장은_403_잘못된_기간은_400_오류는_code_message로_준다() throws Exception {
        mockMvc.perform(get(base + "/profit").param("from", "2026-11-02").param("to", "2026-11-03")
                        .with(jwt().jwt(j -> j.subject(String.valueOf(newMember())))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("내 매장만 조회하거나 수정할 수 있어요"));
        call("2026-11-03", "2026-11-02")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("조회 시작일이 종료일보다 늦습니다"));
        call("2026-01-01", "2027-01-02")                                               // 367일
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("조회 기간은 366일까지입니다"));
        call("abc", "2026-11-03")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("기간(from · to)을 YYYY-MM-DD 형식으로 넣어 주세요"));
    }

    // ------------------------------------------------------------------ 데이터

    private ResultActions call(String from, String to) throws Exception {
        return call("/profit", from, to);
    }

    private ResultActions call(String path, String from, String to) throws Exception {
        return mockMvc.perform(get(base + path).param("from", from).param("to", to)
                .with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }

    private static Instant kst(String localDateTime) {
        return Instant.parse(localDateTime + "+09:00");
    }

    /** 주문 1건(한 줄) 저장. 같은 주문번호를 다시 보내면 늘어난 취소 수량만 반영된다 → 판매 항목 번호 */
    private Long save(String orderId, String orderedAt, String menuCode, int price, int qty, int canceled) {
        SalesOrderStatus status = canceled == 0 ? SalesOrderStatus.COMPLETED
                : canceled == qty ? SalesOrderStatus.CANCELED : SalesOrderStatus.PARTIALLY_REFUNDED;
        Instant ordered = kst(orderedAt);
        BigDecimal unitPrice = BigDecimal.valueOf(price);
        Line line = new Line(menuCode, "메뉴" + menuCode, qty, canceled, unitPrice, BigDecimal.ZERO, List.of());
        salesService.saveOrders(storeId, integrationId, List.of(new PosOrder(orderId, ordered, null, status,
                unitPrice.multiply(BigDecimal.valueOf(qty)), null, canceled == 0 ? null : ordered.plusSeconds(600), null,
                Map.of("posOrderId", orderId), List.of(line))));
        SalesOrder order = salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, orderId).orElseThrow();
        return salesOrderItemRepository.findBySalesOrderIdOrderByLineNo(order.getId()).getFirst().getId();
    }

    private void expense(String category, String amount, String start, String end, String allocation, String status) {
        jdbc.update("""
                INSERT INTO expense (store_id, category, amount, period_start, period_end, source, allocation, status)
                VALUES (?, ?, ?, ?, ?, 'MANUAL', ?, ?)
                """, storeId, category, new BigDecimal(amount), Date.valueOf(LocalDate.parse(start)),
                Date.valueOf(LocalDate.parse(end)), allocation, status);
    }

    private void confirm(ExpenseCategory category, ExpenseConfirmationStatus status) {
        expenseService.confirmMonth(memberId, storeId, 2026, 11, category, new ExpenseConfirmationRequest(status));
    }

    private Long newMember() {
        return memberRepository.save(
                Member.create("k" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    private Long newStore(Long ownerId) {
        long seq = storeRepository.count() + 1;
        return storeRepository.save(Store.create(ownerId, "%09d%d".formatted(ownerId, seq % 10), "원가카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }
}
