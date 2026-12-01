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
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 원가율 · 비용 구성 흐름 (구현-5-4, #140): 비용 등록 → POS 판매 저장 → 재고 차감(· 취소 환원) → GET /sales/costs 를
 * 실제 DB(Testcontainers)로 따라간다. 테스트에서는 1분 차감 작업이 꺼져 있어서 deductForSale · applyCancel 을 직접 부른다.
 *
 * 메뉴: M001 라떼 5,000원 = 우유 200ml(1ml 2.5원) + 원두 18g(1g 25원) → 1잔 재료 원가 950원
 * 판매 (한국 시간, POS 는 11-03 23:00 까지 받음)
 *   A 11-02 09:00 라떼 2잔 → 차감        매출 10,000 · 원가 1,900
 *   B 11-02 10:00 라떼 2잔 → 차감 → 1잔 취소 수신 → 환원   매출 5,000 · 원가 950
 * 운영 비용
 *   RENT  300,000 11-01 ~ 11-30 EVEN (11-02 ~ 11-03 이면 2일분 20,000)
 *   OTHER   5,000 11-02 ON_DATE
 *   RENT  300,000 중복 후보(DUPLICATE_CANDIDATE) → 합계에 넣지 않는다
 * 11월 확인: RENT · OTHER 입력 확인, PAYROLL 해당 없음, FEE · UTILITY 미확인
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class SalesCostFlowTest {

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
        base = "/api/stores/" + storeId + "/sales/costs";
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
    void 원가가_모두_확인되면_원가율_총비용_비중을_준다() throws Exception {
        call("2026-11-02", "2026-11-03")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.salesAmount").value(15000))
                .andExpect(jsonPath("$.salesFullyReceived").value(true))
                .andExpect(jsonPath("$.receivedFrom").value("2026-11-02"))
                .andExpect(jsonPath("$.material.amount").value(2850))            // 1,900 + 950 (취소 1잔은 원래 판매일에서 뺌)
                .andExpect(jsonPath("$.material.confirmedAmount").value(2850))
                .andExpect(jsonPath("$.material.coverageRate").value(100.0))
                .andExpect(jsonPath("$.material.targetQuantity").value(3))
                .andExpect(jsonPath("$.costRate").value(19.0))                   // 2,850 ÷ 15,000
                .andExpect(jsonPath("$.operatingCost").value(25000))             // 월세 2일분 20,000 + 기타 5,000 (중복 후보 제외)
                .andExpect(jsonPath("$.totalCost").value(27850))
                .andExpect(jsonPath("$.material.share").value(10.2))             // 2,850 ÷ 27,850
                .andExpect(jsonPath("$.categories", hasSize(5)))
                .andExpect(jsonPath("$.categories[*].category").value(contains("RENT", "PAYROLL", "FEE", "UTILITY", "OTHER")))
                .andExpect(jsonPath("$.categories[0].amount").value(20000))
                .andExpect(jsonPath("$.categories[0].share").value(71.8))
                .andExpect(jsonPath("$.categories[0].confirmed").value(true))
                .andExpect(jsonPath("$.categories[1].amount").value(0))
                .andExpect(jsonPath("$.categories[1].confirmed").value(true))    // 해당 없음도 확인한 것
                .andExpect(jsonPath("$.categories[2].confirmed").value(false))   // FEE 미확인
                .andExpect(jsonPath("$.categories[4].amount").value(5000))
                .andExpect(jsonPath("$.categories[4].share").value(18.0))
                .andExpect(jsonPath("$.unconfirmed[*].category").value(contains("FEE", "UTILITY")))
                .andExpect(jsonPath("$.assumptions", hasSize(3)));
    }

    @Test
    void 받지_못한_날이_있으면_재료_원가와_원가율은_null() throws Exception {
        // 11-04 는 POS 마지막 동기화(11-03) 뒤라 받지 못한 날
        call("2026-11-02", "2026-11-04")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.salesAmount").value(15000))
                .andExpect(jsonPath("$.salesFullyReceived").value(false))
                .andExpect(jsonPath("$.material.amount").value(nullValue()))
                .andExpect(jsonPath("$.material.confirmedAmount").value(2850))
                .andExpect(jsonPath("$.costRate").value(nullValue()))
                .andExpect(jsonPath("$.operatingCost").value(35000))             // 월세 3일분 30,000 + 5,000
                .andExpect(jsonPath("$.totalCost").value(nullValue()))
                .andExpect(jsonPath("$.categories[0].share").value(nullValue()));
    }

    @Test
    void 원가_미확인_판매가_있으면_원가율은_null이고_사유별로_센다() throws Exception {
        save("C", "2026-11-03T09:00:00", "M001", 5000, 1, 0);                    // 차감 전 (PENDING)
        assertThat(inventoryDeductService.deductForSale(save("D", "2026-11-03T10:00:00", "M999", 4000, 1, 0)))
                .isEqualTo(SalesDeductStatus.NEEDS_FIX);                         // 연결 안 된 메뉴
        Long e = save("E", "2026-11-03T11:00:00", "M001", 5000, 2, 0);
        inventoryDeductService.deductForSale(e);
        save("E", "2026-11-03T11:00:00", "M001", 5000, 2, 1);                    // 취소 수신, 환원 전

        call("2026-11-02", "2026-11-03")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.salesAmount").value(29000))               // 15,000 + 5,000 + 4,000 + 5,000
                .andExpect(jsonPath("$.material.amount").value(nullValue()))
                .andExpect(jsonPath("$.material.confirmedAmount").value(2850))
                .andExpect(jsonPath("$.material.targetQuantity").value(6))       // A 2 · B 1 · C 1 · D 1 · E 1
                .andExpect(jsonPath("$.material.confirmedQuantity").value(3))
                .andExpect(jsonPath("$.material.coverageRate").value(50.0))
                .andExpect(jsonPath("$.material.missingItems.NOT_DEDUCTED").value(1))
                .andExpect(jsonPath("$.material.missingItems.NEEDS_FIX").value(1))
                .andExpect(jsonPath("$.material.missingItems.CANCEL_PENDING").value(1))
                .andExpect(jsonPath("$.material.missingItems.NO_LEDGER").value(0))
                .andExpect(jsonPath("$.costRate").value(nullValue()))
                .andExpect(jsonPath("$.totalCost").value(nullValue()))
                .andExpect(jsonPath("$.operatingCost").value(25000));
    }

    @Test
    void 판매도_비용도_없는_매장은_모르는_값을_null로_준다() throws Exception {
        Long emptyStore = newStore(memberId);

        mockMvc.perform(get("/api/stores/" + emptyStore + "/sales/costs").param("from", "2026-11-01").param("to", "2026-11-30")
                        .with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.salesAmount").value(nullValue()))
                .andExpect(jsonPath("$.salesFullyReceived").value(false))
                .andExpect(jsonPath("$.costRate").value(nullValue()))
                .andExpect(jsonPath("$.material.coverageRate").value(nullValue()))
                .andExpect(jsonPath("$.operatingCost").value(0))
                .andExpect(jsonPath("$.totalCost").value(nullValue()))
                .andExpect(jsonPath("$.categories[0].amount").value(0))
                .andExpect(jsonPath("$.unconfirmed", hasSize(5)));
    }

    @Test
    void 남의_매장은_403_잘못된_기간은_400_오류는_code_message로_준다() throws Exception {
        mockMvc.perform(get(base).param("from", "2026-11-02").param("to", "2026-11-03")
                        .with(jwt().jwt(j -> j.subject(String.valueOf(newMember())))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("내 매장만 조회하거나 수정할 수 있어요"));
        call("2026-11-03", "2026-11-02")                                               // 시작일이 늦음
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("조회 시작일이 종료일보다 늦습니다"));
        call("2026-01-01", "2027-01-02")                                               // 367일
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("조회 기간은 366일까지입니다"));
        call("2026-01-01", "2026-12-31").andExpect(status().isOk());                   // 365일
        mockMvc.perform(get(base).param("from", "2026-11-02")                          // to 없음
                        .with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("기간(from · to)을 YYYY-MM-DD 형식으로 넣어 주세요"));
        call("abc", "2026-11-03")                                                      // 날짜 형식 오류
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("기간(from · to)을 YYYY-MM-DD 형식으로 넣어 주세요"));
        call("0000-01-01", "0000-01-02")                                               // 비용 조회가 거절하는 연도도 같은 형식
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    // ------------------------------------------------------------------ 데이터

    private ResultActions call(String from, String to) throws Exception {
        return mockMvc.perform(get(base).param("from", from).param("to", to)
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
