package com.nansogong;

import com.nansogong.dto.ExpenseConfirmationRequest;
import com.nansogong.dto.PosOrder;
import com.nansogong.dto.PosOrder.Line;
import com.nansogong.dto.SalesAnalysisContextResponse;
import com.nansogong.dto.SalesAnalysisContextResponse.Weekday;
import com.nansogong.dto.SalesSummaryResponse.Change;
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
import com.nansogong.model.SalesAnalysisMissing;
import com.nansogong.model.SalesDeductStatus;
import com.nansogong.model.SalesOrder;
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.SalesProfitStatus;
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
import com.nansogong.service.SalesAnalysisContextService;
import com.nansogong.service.SalesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 매출 AI 분석 맥락 흐름 (#247): POS 판매 저장 → 재고 차감(· 취소 환원) → 비용 등록 · 확인 →
 * SalesAnalysisContextService.context / dataAsOf 를 실제 DB(Testcontainers)로 따라간다.
 *
 * 분석 2026-11-02(월) ~ 11-03(화): 매출 15,000 (주문 2) · 재료 원가 2,850 · 운영 비용 25,000 → 예상 이익 −12,850 (SalesProfitFlowTest 와 같다)
 * 비교 2026-10-26(월) ~ 10-27(화): 매출 20,000 (주문 1) · 재료 원가 3,800 · 운영 비용 0 → 예상 이익 16,200
 * POS 마지막 동기화 11-03 23:00 → 11-04 부터 받지 못한 날
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class SalesAnalysisContextFlowTest {

    static final Instant RECIPE_FROM = Instant.parse("2025-01-01T00:00:00Z");
    static final LocalDate FROM = LocalDate.parse("2026-11-02");
    static final LocalDate TO = LocalDate.parse("2026-11-03");
    static final LocalDate COMPARE_FROM = LocalDate.parse("2026-10-26");
    static final LocalDate COMPARE_TO = LocalDate.parse("2026-10-27");

    @Autowired SalesAnalysisContextService service;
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

    Long memberId, storeId, integrationId;

    @BeforeEach
    void setUp() {
        memberId = newMember();
        storeId = newStore(memberId);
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

        // 분석 기간: 판매 A (2잔) · B (2잔 중 1잔 취소). 한 잔 원가 950 (우유 200 × 2.5 + 원두 18 × 25)
        assertThat(inventoryDeductService.deductForSale(save("A", "2026-11-02T09:00:00", 2, 0))).isEqualTo(SalesDeductStatus.DONE);
        Long b = save("B", "2026-11-02T10:00:00", 2, 0);
        inventoryDeductService.deductForSale(b);
        save("B", "2026-11-02T10:00:00", 2, 1);
        assertThat(inventoryDeductService.applyCancel(b)).isTrue();
        // 비교 기간: 판매 D (4잔)
        assertThat(inventoryDeductService.deductForSale(save("D", "2026-10-26T12:00:00", 4, 0))).isEqualTo(SalesDeductStatus.DONE);

        // 운영 비용 (11월만). 10월은 확인한 분류가 없다
        expense("RENT", "300000", "2026-11-01", "2026-11-30", "EVEN");
        expense("OTHER", "5000", "2026-11-02", "2026-11-02", "ON_DATE");
        confirm(ExpenseCategory.RENT, ExpenseConfirmationStatus.CONFIRMED);
        confirm(ExpenseCategory.OTHER, ExpenseConfirmationStatus.CONFIRMED);
        confirm(ExpenseCategory.PAYROLL, ExpenseConfirmationStatus.NOT_APPLICABLE);
    }

    @Test
    void 매출_원가_비용과_증감을_계산해_준다() {
        SalesAnalysisContextResponse c = service.context(memberId, storeId, FROM, TO, COMPARE_FROM, COMPARE_TO);

        assertThat(c.period().days()).isEqualTo(2);
        assertThat(c.period().receivedDays()).isEqualTo(2);
        assertThat(c.period().notReceivedDates()).isEmpty();
        assertThat(c.comparePeriod().from()).isEqualTo(COMPARE_FROM);

        // 매출 (매출 보기와 같은 값)
        assertThat(c.sales().totals().salesAmount()).isEqualByComparingTo("15000");
        assertThat(c.sales().totals().orderCount()).isEqualTo(2);
        assertThat(c.sales().daily()).hasSize(2);
        assertThat(c.sales().daily().get(1).salesAmount()).isEqualByComparingTo("0");   // 받은 날의 판매 없음은 0
        assertThat(c.compareSales().totals().salesAmount()).isEqualByComparingTo("20000");
        assertChange(c.salesChange().salesAmount(), "-5000", "-25.0");
        assertChange(c.salesChange().orderCount(), "1", "100.0");
        assertChange(c.salesChange().averageOrderValue(), "-12500", "-62.5");   // 7,500 vs 20,000

        // 요일별 하루 평균
        assertThat(c.weekdays()).extracting(Weekday::dayOfWeek).containsExactly(DayOfWeek.MONDAY, DayOfWeek.TUESDAY);
        Weekday monday = c.weekdays().get(0);
        assertThat(monday.days()).isEqualTo(1);
        assertThat(monday.averageSales()).isEqualByComparingTo("15000");
        assertThat(monday.averageOrders()).isEqualByComparingTo("2.00");
        assertThat(monday.compareDays()).isEqualTo(1);
        assertChange(monday.averageSalesChange(), "-5000", "-25.0");
        assertChange(monday.averageOrdersChange(), "1.00", "100.0");
        Weekday tuesday = c.weekdays().get(1);
        assertThat(tuesday.averageSales()).isEqualByComparingTo("0");
        assertThat(tuesday.averageSalesChange().amount()).isEqualByComparingTo("0");
        assertThat(tuesday.averageSalesChange().rate()).isNull();   // 비교가 0 이면 비교 불가

        // 원가 · 비용 · 예상 이익 (예상 이익 조회와 같은 값)
        assertThat(c.profit().expectedProfit()).isEqualByComparingTo("-12850");
        assertThat(c.profit().status()).isEqualTo(SalesProfitStatus.EXPENSES_UNCONFIRMED);
        assertThat(c.profit().material().amount()).isEqualByComparingTo("2850");
        assertThat(c.profit().operatingCost()).isEqualByComparingTo("25000");
        assertThat(c.profit().costRate()).isEqualByComparingTo("19.0");
        assertThat(c.profit().categories()).hasSize(5);
        assertThat(c.profit().unconfirmed()).extracting(u -> u.category())
                .containsExactly(ExpenseCategory.FEE, ExpenseCategory.UTILITY);
        assertThat(c.compareProfit().expectedProfit()).isEqualByComparingTo("16200");
        assertThat(c.compareProfit().material().amount()).isEqualByComparingTo("3800");

        assertChange(c.profitChange().expectedProfit(), "-29050", "-179.3");
        assertChange(c.profitChange().materialCost(), "-950", "-25.0");
        assertThat(c.profitChange().operatingCost().amount()).isEqualByComparingTo("25000");
        assertThat(c.profitChange().operatingCost().rate()).isNull();
        assertThat(c.profitChange().costRatePoint()).isEqualByComparingTo("0.0");   // 둘 다 19.0%
        assertThat(c.profitChange().profitRatePoint()).isNull();                   // 비용 미확인이라 이익률 없음

        assertThat(c.missing()).containsExactly(SalesAnalysisMissing.EXPENSE_UNCONFIRMED,
                SalesAnalysisMissing.COMPARE_EXPENSE_UNCONFIRMED);
    }

    @Test
    void 비교_기간이_없으면_비교_값은_null이고_받지_못한_날을_알려_준다() {
        // 11-04 는 POS 마지막 동기화(11-03) 뒤라 받지 못한 날
        SalesAnalysisContextResponse c = service.context(memberId, storeId, FROM, LocalDate.parse("2026-11-04"), null, null);

        assertThat(c.comparePeriod()).isNull();
        assertThat(c.compareSales()).isNull();
        assertThat(c.salesChange()).isNull();
        assertThat(c.compareProfit()).isNull();
        assertThat(c.profitChange()).isNull();
        assertThat(c.period().receivedDays()).isEqualTo(2);
        assertThat(c.period().notReceivedDates()).containsExactly(LocalDate.parse("2026-11-04"));
        assertThat(c.sales().daily().get(2).salesAmount()).isNull();
        assertThat(c.weekdays()).allSatisfy(w -> {
            assertThat(w.compareDays()).isNull();
            assertThat(w.averageSalesChange()).isNull();
        });
        assertThat(c.profit().expectedProfit()).isNull();
        assertThat(c.missing()).containsExactly(SalesAnalysisMissing.SALES_NOT_RECEIVED,
                SalesAnalysisMissing.EXPENSE_UNCONFIRMED);
    }

    @Test
    void 자료_기준_시각은_맥락과_같고_기간_자료가_바뀌면_늦어진다() {
        OffsetDateTime asOf = service.context(memberId, storeId, FROM, TO, COMPARE_FROM, COMPARE_TO).dataAsOf();
        assertThat(asOf.getOffset()).isEqualTo(ZoneOffset.ofHours(9));
        assertThat(service.dataAsOf(storeId, FROM, TO, COMPARE_FROM, COMPARE_TO)).isEqualTo(asOf);

        // 두 기간 밖의 판매는 기준 시각을 바꾸지 않는다
        save("E", "2026-11-10T09:00:00", 1, 0);
        assertThat(service.dataAsOf(storeId, FROM, TO, COMPARE_FROM, COMPARE_TO)).isEqualTo(asOf);

        // 비교 기간 판매의 늦은 취소는 바꾼다
        save("D", "2026-10-26T12:00:00", 4, 1);
        OffsetDateTime afterCancel = service.dataAsOf(storeId, FROM, TO, COMPARE_FROM, COMPARE_TO);
        assertThat(afterCancel).isAfter(asOf);

        // 비용 수정도 바꾼다 (기간과 상관없이 매장 비용 전체)
        expense("FEE", "1000", "2026-12-01", "2026-12-01", "ON_DATE");
        // DB 기본값 now() 대신 서버 시계로 맞춘다 (판매 updated_at 은 서버 시계, 컨테이너 시계와 어긋날 수 있다)
        jdbc.update("UPDATE expense SET updated_at = ? WHERE store_id = ? AND category = 'FEE'",
                Timestamp.from(Instant.now()), storeId);
        assertThat(service.dataAsOf(storeId, FROM, TO, COMPARE_FROM, COMPARE_TO)).isAfter(afterCancel);
    }

    @Test
    void 기간_끝까지_받지_못했으면_POS_동기화도_기준_시각에_넣는다() {
        // 자료가 바뀐 시각을 동기화(11-03 23:00)보다 앞으로 돌려 둔다
        Timestamp old = Timestamp.from(kst("2026-11-03T12:00:00"));
        jdbc.update("UPDATE sales_order SET updated_at = ? WHERE store_id = ?", old, storeId);
        jdbc.update("UPDATE sales_order_item SET updated_at = ? WHERE store_id = ?", old, storeId);
        jdbc.update("UPDATE expense SET updated_at = ? WHERE store_id = ?", old, storeId);
        jdbc.update("UPDATE expense_confirmation SET confirmed_at = ? WHERE store_id = ?", old, storeId);

        // 11-03 까지는 다 받았다 → 동기화는 넣지 않는다
        assertThat(service.dataAsOf(storeId, FROM, TO, null, null).toInstant()).isEqualTo(old.toInstant());
        // 11-04 는 아직 받지 못했다 → 동기화가 나아가면 숫자가 바뀔 수 있어 넣는다
        assertThat(service.dataAsOf(storeId, FROM, LocalDate.parse("2026-11-04"), null, null).toInstant())
                .isEqualTo(kst("2026-11-03T23:00:00"));
    }

    @Test
    void 자료가_하나도_없으면_맥락은_읽은_시각이고_기준_시각은_null() {
        Long emptyOwner = newMember();
        Long emptyStore = newStore(emptyOwner);
        Instant before = Instant.now().minusSeconds(1);

        SalesAnalysisContextResponse c = service.context(emptyOwner, emptyStore, FROM, TO, null, null);

        assertThat(c.dataAsOf().toInstant()).isAfter(before);
        assertThat(c.sales().totals().salesAmount()).isNull();
        assertThat(c.missing()).contains(SalesAnalysisMissing.SALES_NOT_RECEIVED);
        assertThat(service.dataAsOf(emptyStore, FROM, TO, null, null)).isNull();
    }

    @Test
    void 남의_매장은_403_잘못된_기간은_400() {
        assertThatThrownBy(() -> service.context(newMember(), storeId, FROM, TO, null, null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.context(memberId, storeId, TO, FROM, null, null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.context(memberId, storeId, FROM, TO, COMPARE_FROM, null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.context(memberId, storeId, LocalDate.parse("2026-01-01"), LocalDate.parse("2027-01-02"), null, null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    // ------------------------------------------------------------------ 데이터

    private static void assertChange(Change change, String amount, String rate) {
        assertThat(change.amount()).isEqualByComparingTo(amount);
        assertThat(change.rate()).isEqualByComparingTo(rate);
    }

    private static Instant kst(String localDateTime) {
        return Instant.parse(localDateTime + "+09:00");
    }

    /** 주문 1건(카페라떼 한 줄) 저장. 같은 주문번호를 다시 보내면 늘어난 취소 수량만 반영된다 → 판매 항목 번호 */
    private Long save(String orderId, String orderedAt, int qty, int canceled) {
        SalesOrderStatus status = canceled == 0 ? SalesOrderStatus.COMPLETED
                : canceled == qty ? SalesOrderStatus.CANCELED : SalesOrderStatus.PARTIALLY_REFUNDED;
        Instant ordered = kst(orderedAt);
        BigDecimal unitPrice = BigDecimal.valueOf(5000);
        Line line = new Line("M001", "카페라떼", qty, canceled, unitPrice, BigDecimal.ZERO, List.of());
        salesService.saveOrders(storeId, integrationId, List.of(new PosOrder(orderId, ordered, null, status,
                unitPrice.multiply(BigDecimal.valueOf(qty)), null, canceled == 0 ? null : ordered.plusSeconds(600), null,
                Map.of("posOrderId", orderId), List.of(line))));
        SalesOrder order = salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, orderId).orElseThrow();
        return salesOrderItemRepository.findBySalesOrderIdOrderByLineNo(order.getId()).getFirst().getId();
    }

    private void expense(String category, String amount, String start, String end, String allocation) {
        jdbc.update("""
                INSERT INTO expense (store_id, category, amount, period_start, period_end, source, allocation, status)
                VALUES (?, ?, ?, ?, ?, 'MANUAL', ?, 'APPLIED')
                """, storeId, category, new BigDecimal(amount), Date.valueOf(LocalDate.parse(start)),
                Date.valueOf(LocalDate.parse(end)), allocation);
    }

    private void confirm(ExpenseCategory category, ExpenseConfirmationStatus status) {
        expenseService.confirmMonth(memberId, storeId, 2026, 11, category, new ExpenseConfirmationRequest(status));
    }

    private Long newMember() {
        return memberRepository.save(
                Member.create("k" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    /**
     * 사업자번호는 매장마다 달라야 한다 (uq_store_biz_reg_no). 이 테스트는 트랜잭션 없이 커밋해서 다른 테스트와 같은 DB 에 남으므로,
     * 다른 테스트의 "%09d%d" · "%010d"(0 으로 시작) 와 겹치지 않게 9 로 시작하고 회원 번호로 고유하게 만든다
     */
    private Long newStore(Long ownerId) {
        return storeRepository.save(Store.create(ownerId, "9%09d".formatted(ownerId), "분석카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }
}
