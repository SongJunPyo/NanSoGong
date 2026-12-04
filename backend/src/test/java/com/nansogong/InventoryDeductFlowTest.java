package com.nansogong;

import com.nansogong.dto.PosOrder;
import com.nansogong.dto.PosOrder.Line;
import com.nansogong.dto.PosOrder.Option;
import com.nansogong.dto.RecipeSaveRequest;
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
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.RecipeItem;
import com.nansogong.model.RecipeSource;
import com.nansogong.model.SalesDeductStatus;
import com.nansogong.model.SalesOrder;
import com.nansogong.model.SalesOrderItem;
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.SalesOrderType;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.InventoryTransactionRepository;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.RecipeItemRepository;
import com.nansogong.repository.SalesOrderItemRepository;
import com.nansogong.repository.SalesOrderRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.InventoryDeductJob;
import com.nansogong.service.InventoryDeductService;
import com.nansogong.service.InventoryStockService;
import com.nansogong.service.RecipeService;
import com.nansogong.service.SalesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 판매 재고 차감 흐름 (구현-3-5): POS 판매 저장 → 차감 작업 → 장부 · 추정 재고 · 차감 상태를 실제 DB(Testcontainers)로 확인한다.
 * 테스트에서는 1분 작업이 꺼져 있어서(src/test/resources/config/application.yml) 작업을 직접 만들어 부른다.
 *
 * 메뉴: M001 라떼 (우유 200ml · 원두 18g), 옵션 O101 샷 추가 (원두 9g), O900 얼음 적게 (제외), O666 우유 빼기 (우유 −300ml, 잘못된 옵션)
 *      M500 텀블러 (제외 = 재고 안 씀), M600 신메뉴 (연결만 있고 레시피 없음), M999 (연결 없음)
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class InventoryDeductFlowTest {

    @Autowired SalesService salesService;
    @Autowired InventoryDeductService inventoryDeductService;
    @Autowired InventoryStockService inventoryStockService;
    @Autowired RecipeService recipeService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired IntegrationRepository integrationRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired PosMenuMappingRepository mappingRepository;
    @Autowired RecipeItemRepository recipeItemRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired InventoryStockCountRepository inventoryStockCountRepository;
    @Autowired InventoryTransactionRepository inventoryTransactionRepository;
    @Autowired ItemCostRepository itemCostRepository;
    @Autowired SalesOrderRepository salesOrderRepository;
    @Autowired SalesOrderItemRepository salesOrderItemRepository;
    @Autowired JdbcTemplate jdbc;

    static final Instant RECIPE_FROM = Instant.parse("2025-01-01T00:00:00Z");
    static final Instant OPENED = Instant.parse("2026-11-26T00:00:00Z");      // 초기 재고 시각
    static final Instant ORDERED = Instant.parse("2026-11-26T23:30:00Z");     // 판매 시각
    static final Instant CANCELED = Instant.parse("2026-11-27T00:10:00Z");    // 취소 시각

    static final Option SHOT = new Option("O101", "샷 추가", 1, new BigDecimal("500"));
    static final Option LESS_ICE = new Option("O900", "얼음 적게", 1, BigDecimal.ZERO);
    static final Option NO_MILK = new Option("O666", "우유 빼기", 1, BigDecimal.ZERO);

    InventoryDeductJob job;
    Long memberId, storeId, integrationId;
    Long latteId, shotId, noMilkId, newMenuId;
    Long milkId, beanId;

    @BeforeEach
    void setUp() {
        job = new InventoryDeductJob(salesService, inventoryDeductService, inventoryTransactionRepository);

        memberId = memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d1".formatted(memberId), "테스트카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
        integrationId = integrationRepository.save(
                Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-" + UUID.randomUUID(), "test/ref")).getId();

        milkId = inventoryItemRepository.save(InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, null, null)).getId();
        beanId = inventoryItemRepository.save(InventoryItem.create(storeId, "원두", ItemType.INGREDIENT, null, ItemUnit.G, null, null)).getId();
        inventoryStockCountRepository.save(InventoryStockCount.initial(storeId, milkId, new BigDecimal("10000"), OPENED, null));
        inventoryStockCountRepository.save(InventoryStockCount.initial(storeId, beanId, new BigDecimal("1000"), OPENED, null));

        latteId = menuRepository.save(Menu.create(storeId, "카페라떼", "커피", new BigDecimal("5000"), MenuSource.POS)).getId();
        shotId = menuRepository.save(Menu.createOption(storeId, latteId, "샷 추가", new BigDecimal("500"), MenuSource.POS)).getId();
        noMilkId = menuRepository.save(Menu.createOption(storeId, latteId, "우유 빼기", BigDecimal.ZERO, MenuSource.POS)).getId();
        newMenuId = menuRepository.save(Menu.create(storeId, "신메뉴", "커피", new BigDecimal("6000"), MenuSource.POS)).getId();
        Long tumblerId = menuRepository.save(Menu.create(storeId, "텀블러", "상품", new BigDecimal("15000"), MenuSource.POS)).getId();

        recipe(latteId, milkId, "200");
        recipe(latteId, beanId, "18");
        recipe(shotId, beanId, "9");
        recipe(noMilkId, milkId, "-300");

        map("M001", "", latteId);
        map("M001", "O101", shotId);
        map("M001", "O666", noMilkId);
        exclude("M001", "O900");
        map("M600", "", newMenuId);
        PosMenuMapping tumbler = PosMenuMapping.unmapped(storeId, integrationId, "M500", "", "텀블러");
        tumbler.mapTo(tumblerId);
        tumbler.exclude();
        mappingRepository.save(tumbler);
    }

    // ---- 준비 도우미 ----

    @Test
    void 매출시연전용_판매는_재시도와_직접차감에서도_재고장부를_변경하지않는다() {
        Long id = save("SALES-ONLY-DEMO", SalesOrderStatus.COMPLETED, line("M001", 1));
        SalesOrderItem demo = item(id);
        demo.markDeductStatus(SalesDeductStatus.NEEDS_FIX, SalesOrderItem.DEMO_SALES_ONLY);
        salesOrderItemRepository.saveAndFlush(demo);
        assertThat(salesService.findItemIdsByDeductStatus(SalesDeductStatus.NEEDS_FIX, 0, 1000)).doesNotContain(id);
        job.retryNeedsFix(100);
        assertThatThrownBy(() -> inventoryDeductService.deductForSale(id))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("409");
        assertThat(item(id).getDeductStatus()).isEqualTo(SalesDeductStatus.NEEDS_FIX);
        assertThat(ledger(id, InventoryTransactionType.SALE)).isEmpty();
        assertThat(stock(milkId)).isEqualByComparingTo("10000");
    }

    private void recipe(Long menuId, Long itemId, String qty) {
        recipeItemRepository.save(RecipeItem.create(storeId, menuId, itemId, new BigDecimal(qty), RecipeAppliesTo.ALL, RecipeSource.OWNER, RECIPE_FROM));
    }

    private void map(String menuCode, String optionCode, Long menuId) {
        // 판매 저장이 연결 행이 없는 코드를 미연결로 먼저 만들었을 수 있다 (#95): 있으면 그 행을 연결한다
        PosMenuMapping m = mappingRepository.findByIntegrationIdAndPosMenuCodeAndPosOptionCode(integrationId, menuCode, optionCode)
                .orElseGet(() -> PosMenuMapping.unmapped(storeId, integrationId, menuCode, optionCode, menuCode + optionCode));
        m.mapTo(menuId);
        mappingRepository.save(m);
    }

    private void exclude(String menuCode, String optionCode) {
        PosMenuMapping m = PosMenuMapping.unmapped(storeId, integrationId, menuCode, optionCode, menuCode + optionCode);
        m.exclude();
        mappingRepository.save(m);
    }

    private Line latte(int qty, int canceled, Option... options) {
        return new Line("M001", "카페라떼", qty, canceled, new BigDecimal("5000"), BigDecimal.ZERO, List.of(options));
    }

    private Line line(String code, int qty) {
        return new Line(code, code, qty, 0, new BigDecimal("6000"), BigDecimal.ZERO, List.of());
    }

    /** 주문 1건 저장 → 그 주문의 첫 판매 항목 번호 */
    private Long save(String orderId, SalesOrderStatus status, Line line) {
        return save(orderId, null, status, line, ORDERED);
    }

    /** 주문 유형을 정해 주문 1건 저장 (null 이면 저장할 때 UNKNOWN) → 그 주문의 첫 판매 항목 번호 */
    private Long save(String orderId, SalesOrderType orderType, SalesOrderStatus status, Line line) {
        return save(orderId, orderType, status, line, ORDERED);
    }

    /** 주문 시각을 정해 주문 1건 저장 → 그 주문의 첫 판매 항목 번호 */
    private Long save(String orderId, SalesOrderStatus status, Line line, Instant orderedAt) {
        return save(orderId, null, status, line, orderedAt);
    }

    private Long save(String orderId, SalesOrderType orderType, SalesOrderStatus status, Line line, Instant orderedAt) {
        Instant canceledAt = status == SalesOrderStatus.COMPLETED ? null : CANCELED;
        salesService.saveOrders(storeId, integrationId, List.of(new PosOrder(orderId, orderedAt, orderType, status,
                new BigDecimal("10000"), null, canceledAt, null, Map.of("posOrderId", orderId), List.of(line))));
        SalesOrder order = salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, orderId).orElseThrow();
        return salesOrderItemRepository.findBySalesOrderIdOrderByLineNo(order.getId()).getFirst().getId();
    }

    private SalesOrderItem item(Long salesOrderItemId) {
        return salesOrderItemRepository.findById(salesOrderItemId).orElseThrow();
    }

    private List<InventoryTransaction> ledger(Long salesOrderItemId, InventoryTransactionType type) {
        return inventoryTransactionRepository.findBySalesOrderItemIdAndTxnTypeOrderById(salesOrderItemId, type);
    }

    /**
     * 1분 작업 한 회차. 작업은 모든 매장을 오래된 것부터 BATCH_SIZE 건 처리하므로, 다른 테스트가 남긴 PENDING 이 많으면
     * 이 테스트의 판매가 뒤로 밀린다. 남은 PENDING 이 없어질 때까지 (최대 20번) 돌린다.
     */
    private void runJob() {
        for (int i = 0; i < 20; i++) {
            job.deductSales();
            if (salesService.findItemIdsByDeductStatus(SalesDeductStatus.PENDING, 0, 1).isEmpty()) {
                return;
            }
        }
    }

    private BigDecimal stock(Long itemId) {
        return inventoryStockService.getStock(memberId, storeId, itemId, null).estimatedQty();
    }

    /** 판매 항목의 주문 시각을 바꾼다 (시각이 지난 것처럼) */
    private void orderedAt(Long salesOrderItemId, Instant at) {
        jdbc.update("update sales_order set ordered_at = ? where sales_order_id = (select sales_order_id from sales_order_item where sales_order_item_id = ?)",
                java.sql.Timestamp.from(at), salesOrderItemId);
    }

    // ---- 흐름 ----

    @Test
    void 주문_시각이_미래인_판매는_차감하지_않고_시각이_지나면_한_번만_차감한다() {
        Long id = save("F-1", SalesOrderStatus.COMPLETED, latte(1, 0), Instant.now().plus(1, ChronoUnit.DAYS));

        job.deductSales();
        job.deductSales();
        inventoryDeductService.deductForSale(id);   // 직접 불러도 차감하지 않는다

        assertThat(item(id).getDeductStatus()).isEqualTo(SalesDeductStatus.PENDING);
        assertThat(ledger(id, InventoryTransactionType.SALE)).isEmpty();
        assertThat(stock(milkId)).isEqualByComparingTo("10000");

        // 주문 시각을 바로잡으면 같은 작업의 다음 회차에 바로 차감한다
        orderedAt(id, Instant.now().minus(1, ChronoUnit.MINUTES));
        job.deductSales();
        job.deductSales();

        assertThat(item(id).getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
        assertThat(ledger(id, InventoryTransactionType.SALE)).hasSize(2);   // 우유 · 원두 한 번씩
        assertThat(stock(milkId)).isEqualByComparingTo("9800");
    }

    @Test
    void 미래_판매가_앞에_쌓여도_뒤의_판매는_차감하고_미래_판매는_그대로_둔다() {
        Instant tomorrow = Instant.now().plus(1, ChronoUnit.DAYS);
        List<Long> future = List.of(
                save("F-2", SalesOrderStatus.COMPLETED, latte(1, 0), tomorrow),
                save("F-3", SalesOrderStatus.COMPLETED, latte(1, 0), tomorrow),
                save("F-4", SalesOrderStatus.COMPLETED, latte(1, 0), tomorrow));
        Long now = save("F-5", SalesOrderStatus.COMPLETED, latte(1, 0));
        try {
            // 한 페이지 1건: 미래 판매를 건너 번호 순으로 끝까지 넘겨 본다. 다른 테스트가 남긴 PENDING 이 많으면 여러 회차가 든다
            for (int i = 0; i < 20 && item(now).getDeductStatus() == SalesDeductStatus.PENDING; i++) {
                job.deductPending(1);
            }

            assertThat(item(now).getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
            assertThat(future).allSatisfy(id -> {
                assertThat(item(id).getDeductStatus()).isEqualTo(SalesDeductStatus.PENDING);
                assertThat(ledger(id, InventoryTransactionType.SALE)).isEmpty();
            });
            assertThat(stock(milkId)).isEqualByComparingTo("9800");
        } finally {
            // 남은 미래 판매를 정리한다 (다른 테스트의 runJob 이 PENDING 이 남았다고 계속 돌지 않게)
            future.forEach(id -> orderedAt(id, Instant.now().minus(1, ChronoUnit.MINUTES)));
            future.forEach(inventoryDeductService::deductForSale);
        }
    }

    @Test
    void 판매를_저장하고_작업이_돌면_레시피만큼_재고가_줄고_DONE() {
        // 라떼 + 샷 2잔: 우유 200 × 2, 원두 (18 + 9) × 2
        Long id = save("S-1", SalesOrderStatus.COMPLETED, latte(2, 0, SHOT));
        assertThat(item(id).getDeductStatus()).isEqualTo(SalesDeductStatus.PENDING);

        runJob();

        assertThat(item(id).getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
        assertThat(ledger(id, InventoryTransactionType.SALE))
                .extracting(InventoryTransaction::getItemId, t -> t.getQtyDelta().stripTrailingZeros().toPlainString(),
                        InventoryTransaction::getIdempotencyKey, InventoryTransaction::getOccurredAt)
                .containsExactlyInAnyOrder(
                        tuple(milkId, "-400", "SALE:" + id, ORDERED),
                        tuple(beanId, "-54", "SALE:" + id, ORDERED));
        assertThat(stock(milkId)).isEqualByComparingTo("9600");
        assertThat(stock(beanId)).isEqualByComparingTo("946");

        // 다시 돌려도 한 번만 반영된다
        runJob();
        inventoryDeductService.deductForSale(id);
        assertThat(ledger(id, InventoryTransactionType.SALE)).hasSize(2);
        assertThat(stock(milkId)).isEqualByComparingTo("9600");
    }

    @Test
    void 판매_차감에는_판매_시각의_단가를_남기고_취소_환원은_그_단가를_그대로_쓴다() {
        // 우유 단가: 2.0 → 판매 1시간 전부터 2.5 → 판매 1시간 뒤부터 9.9 (판매 시각 기준이라 쓰지 않는다). 원두는 단가 기록 없음
        itemCostRepository.save(ItemCost.create(storeId, milkId, new BigDecimal("2.0"), RECIPE_FROM, ItemCostSource.MANUAL, null));
        itemCostRepository.save(ItemCost.create(storeId, milkId, new BigDecimal("2.5"), ORDERED.minusSeconds(3600), ItemCostSource.MANUAL, null));
        itemCostRepository.save(ItemCost.create(storeId, milkId, new BigDecimal("9.9"), ORDERED.plusSeconds(3600), ItemCostSource.MANUAL, null));

        Long id = save("U-1", SalesOrderStatus.COMPLETED, latte(2, 0));
        runJob();
        save("U-1", SalesOrderStatus.PARTIALLY_REFUNDED, latte(2, 1));
        runJob();

        assertThat(ledger(id, InventoryTransactionType.SALE))
                .extracting(InventoryTransaction::getItemId, t -> t.getUnitCost() == null ? null : t.getUnitCost().stripTrailingZeros().toPlainString())
                .containsExactlyInAnyOrder(tuple(milkId, "2.5"), tuple(beanId, null));   // 단가가 없어도 차감은 한다
        assertThat(ledger(id, InventoryTransactionType.CANCEL))
                .extracting(InventoryTransaction::getItemId, t -> t.getUnitCost() == null ? null : t.getUnitCost().stripTrailingZeros().toPlainString())
                .containsExactlyInAnyOrder(tuple(milkId, "2.5"), tuple(beanId, null));
        assertThat(item(id).getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
        assertThat(stock(milkId)).isEqualByComparingTo("9800");
    }

    @Test
    void 제외된_옵션은_사용량_0으로_정상_차감한다() {
        Long id = save("S-2", SalesOrderStatus.COMPLETED, latte(1, 0, LESS_ICE));

        assertThat(inventoryDeductService.deductForSale(id)).isEqualTo(SalesDeductStatus.DONE);
        assertThat(stock(milkId)).isEqualByComparingTo("9800");
        assertThat(stock(beanId)).isEqualByComparingTo("982");
    }

    @Test
    void 차감_전에_이미_취소된_수량은_차감과_함께_환원하고_뒤의_취소도_반영한다() {
        // 라떼 3잔 중 1잔은 처음 받을 때 이미 취소 → 판매 전체 −600, 취소 1잔 +200 → 순 −400
        Long id = save("C-1", SalesOrderStatus.PARTIALLY_REFUNDED, latte(3, 1));
        runJob();

        assertThat(ledger(id, InventoryTransactionType.SALE))
                .filteredOn(t -> t.getItemId().equals(milkId)).singleElement()
                .satisfies(t -> assertThat(t.getQtyDelta()).isEqualByComparingTo("-600"));
        List<InventoryTransaction> firstCancel = ledger(id, InventoryTransactionType.CANCEL);
        assertThat(firstCancel)
                .extracting(InventoryTransaction::getItemId, t -> t.getQtyDelta().stripTrailingZeros().toPlainString(),
                        InventoryTransaction::getIdempotencyKey, InventoryTransaction::getOccurredAt)
                .containsExactlyInAnyOrder(
                        tuple(milkId, "200", "CANCEL:" + id + ":1", CANCELED),
                        tuple(beanId, "18", "CANCEL:" + id + ":1", CANCELED));
        assertThat(firstCancel).allSatisfy(c -> assertThat(c.getReversedInventoryTransactionId()).isNotNull());
        assertThat(stock(milkId)).isEqualByComparingTo("9600");

        // 나중에 나머지 2잔도 취소 (재수신) → 남은 양을 모두 되돌려 합이 0
        save("C-1", SalesOrderStatus.CANCELED, latte(3, 3));
        runJob();

        assertThat(ledger(id, InventoryTransactionType.CANCEL)).hasSize(4)
                .filteredOn(t -> t.getIdempotencyKey().equals("CANCEL:" + id + ":3"))
                .extracting(InventoryTransaction::getItemId, t -> t.getQtyDelta().stripTrailingZeros().toPlainString())
                .containsExactlyInAnyOrder(tuple(milkId, "400"), tuple(beanId, "36"));
        assertThat(stock(milkId)).isEqualByComparingTo("10000");
        assertThat(stock(beanId)).isEqualByComparingTo("1000");

        // 다시 돌려도 더 환원하지 않는다
        runJob();
        assertThat(inventoryDeductService.applyCancel(id)).isFalse();
        assertThat(ledger(id, InventoryTransactionType.CANCEL)).hasSize(4);
    }

    @Test
    void 차감_뒤_부분_취소는_늘어난_만큼만_환원한다() {
        Long id = save("C-2", SalesOrderStatus.COMPLETED, latte(4, 0));
        runJob();
        assertThat(stock(milkId)).isEqualByComparingTo("9200");

        save("C-2", SalesOrderStatus.PARTIALLY_REFUNDED, latte(4, 1));
        runJob();
        assertThat(stock(milkId)).isEqualByComparingTo("9400");

        save("C-2", SalesOrderStatus.PARTIALLY_REFUNDED, latte(4, 3));
        runJob();
        assertThat(stock(milkId)).isEqualByComparingTo("9800");
        assertThat(ledger(id, InventoryTransactionType.CANCEL))
                .filteredOn(t -> t.getItemId().equals(milkId))
                .extracting(InventoryTransaction::getIdempotencyKey)
                .containsExactly("CANCEL:" + id + ":1", "CANCEL:" + id + ":3");
    }

    @Test
    void 이미_환원한_후보가_앞에_많아도_뒤의_새_취소를_환원한다() {
        // 앞 후보(번호가 작은 X)는 이미 환원됨. 한 페이지에 1개씩만 봐도 다음 페이지로 넘어가 Y 의 새 취소를 찾아야 한다
        Long x = save("P-1", SalesOrderStatus.COMPLETED, latte(2, 0));
        runJob();
        save("P-1", SalesOrderStatus.PARTIALLY_REFUNDED, latte(2, 1));
        runJob();
        Long y = save("P-2", SalesOrderStatus.COMPLETED, latte(2, 0));
        runJob();
        save("P-2", SalesOrderStatus.PARTIALLY_REFUNDED, latte(2, 1));
        assertThat(x).isLessThan(y);
        assertThat(ledger(y, InventoryTransactionType.CANCEL)).isEmpty();

        assertThat(job.applyCancels(1)).isPositive();

        assertThat(ledger(y, InventoryTransactionType.CANCEL))
                .filteredOn(t -> t.getItemId().equals(milkId))
                .extracting(InventoryTransaction::getIdempotencyKey)
                .containsExactly("CANCEL:" + y + ":1");
        assertThat(ledger(x, InventoryTransactionType.CANCEL)).filteredOn(t -> t.getItemId().equals(milkId)).hasSize(1);
        assertThat(stock(milkId)).isEqualByComparingTo("9600");   // 10000 − 400 + 200 − 400 + 200
    }

    @Test
    void 전부_취소된_판매는_장부_없이_DONE() {
        Long id = save("C-3", SalesOrderStatus.CANCELED, latte(2, 2));

        assertThat(inventoryDeductService.deductForSale(id)).isEqualTo(SalesDeductStatus.DONE);
        assertThat(ledger(id, InventoryTransactionType.SALE)).isEmpty();
        assertThat(stock(milkId)).isEqualByComparingTo("10000");
    }

    @Test
    void 재고를_쓰지_않는_메뉴는_SKIPPED() {
        Long id = save("K-1", SalesOrderStatus.COMPLETED, line("M500", 1));

        assertThat(inventoryDeductService.deductForSale(id)).isEqualTo(SalesDeductStatus.SKIPPED);
        assertThat(ledger(id, InventoryTransactionType.SALE)).isEmpty();
    }

    @Test
    void 연결이_없으면_NEEDS_FIX_고친_뒤_재시도하면_차감된다() {
        Long unmapped = save("F-1", SalesOrderStatus.COMPLETED, line("M999", 1));
        Long unmappedOption = save("F-2", SalesOrderStatus.COMPLETED,
                latte(1, 0, new Option("O777", "모르는 옵션", 1, BigDecimal.ZERO)));
        runJob();

        assertThat(item(unmapped).getDeductStatus()).isEqualTo(SalesDeductStatus.NEEDS_FIX);
        assertThat(item(unmapped).getProcessingError()).contains("M999");
        assertThat(item(unmappedOption).getProcessingError()).contains("M001+O777");
        assertThat(stock(milkId)).isEqualByComparingTo("10000");

        // 사장님이 M999 를 라떼로 연결 → 1시간 재시도에서 차감
        map("M999", "", latteId);
        job.retryNeedsFix();

        assertThat(item(unmapped).getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
        assertThat(item(unmapped).getProcessingError()).isNull();
        assertThat(item(unmappedOption).getDeductStatus()).isEqualTo(SalesDeductStatus.NEEDS_FIX);
        assertThat(stock(milkId)).isEqualByComparingTo("9800");
    }

    @Test
    void 고치지_않은_NEEDS_FIX_가_많아도_고친_판매를_모두_다시_시도해_차감한다() {
        // 고친 판매(M998)를 맨 앞 · 맨 뒤에 두고 고치지 않은 판매(M997)를 사이에 둔다.
        // 한 번에 정해진 개수만 보면 어느 쪽이든 밀려난다 (예전에는 최근 것부터 200건만 봤다)
        Long oldest = save("N-1", SalesOrderStatus.COMPLETED, line("M998", 1));
        List<Long> unfixed = List.of(
                save("N-2", SalesOrderStatus.COMPLETED, line("M997", 1)),
                save("N-3", SalesOrderStatus.COMPLETED, line("M997", 1)),
                save("N-4", SalesOrderStatus.COMPLETED, line("M997", 1)));
        Long newest = save("N-5", SalesOrderStatus.COMPLETED, line("M998", 1));
        runJob();
        assertThat(item(oldest).getDeductStatus()).isEqualTo(SalesDeductStatus.NEEDS_FIX);
        assertThat(item(newest).getDeductStatus()).isEqualTo(SalesDeductStatus.NEEDS_FIX);

        map("M998", "", latteId);
        job.retryNeedsFix(1);   // 한 페이지 1건: 번호 순으로 끝까지 넘겨 봐야 둘 다 닿는다

        assertThat(item(oldest).getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
        assertThat(item(newest).getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
        assertThat(unfixed).allSatisfy(id -> assertThat(item(id).getDeductStatus()).isEqualTo(SalesDeductStatus.NEEDS_FIX));
        assertThat(stock(milkId)).isEqualByComparingTo("9600");
    }

    @Test
    void 레시피보다_먼저_팔린_신메뉴는_첫_레시피를_저장하면_재시도에서_차감된다() {
        // M600 신메뉴: 판매(ORDERED) 뒤에 사장님이 레시피를 처음 저장한다
        Long sale = save("P-1", SalesOrderStatus.COMPLETED, line("M600", 2));
        runJob();
        assertThat(item(sale).getDeductStatus()).isEqualTo(SalesDeductStatus.NEEDS_FIX);

        recipeService.saveRecipe(memberId, storeId, newMenuId, new RecipeSaveRequest(
                List.of(new RecipeSaveRequest.Line(milkId, new BigDecimal("150"), null))));
        job.retryNeedsFix();

        assertThat(item(sale).getDeductStatus()).isEqualTo(SalesDeductStatus.DONE);
        assertThat(stock(milkId)).isEqualByComparingTo("9700");   // 150 × 2
    }

    @Test
    void 주문_유형에_맞는_레시피_줄만_차감하고_포장_취소는_포장재도_환원한다() {
        // 라떼 주문 유형 전용 줄 (#358): 매장 → 컵받침 1개, 포장 · 배달 → 컵 1개. 모름은 ALL 줄(우유 · 원두)만
        Long coasterId = packagingFor(RecipeAppliesTo.DINE_IN, "컵받침");
        Long cupId = packagingFor(RecipeAppliesTo.TAKEOUT_DELIVERY, "포장 컵");

        Long dineIn = save("T-1", SalesOrderType.DINE_IN, SalesOrderStatus.COMPLETED, latte(1, 0));
        Long takeout = save("T-2", SalesOrderType.TAKEOUT, SalesOrderStatus.COMPLETED, latte(2, 0));
        Long delivery = save("T-3", SalesOrderType.DELIVERY, SalesOrderStatus.COMPLETED, latte(1, 0));
        Long unknown = save("T-4", null, SalesOrderStatus.COMPLETED, latte(1, 0));
        runJob();

        assertThat(ledger(dineIn, InventoryTransactionType.SALE)).extracting(InventoryTransaction::getItemId)
                .containsExactlyInAnyOrder(milkId, beanId, coasterId);
        assertThat(ledger(takeout, InventoryTransactionType.SALE)).extracting(InventoryTransaction::getItemId)
                .containsExactlyInAnyOrder(milkId, beanId, cupId);
        assertThat(ledger(delivery, InventoryTransactionType.SALE)).extracting(InventoryTransaction::getItemId)
                .containsExactlyInAnyOrder(milkId, beanId, cupId);
        assertThat(ledger(unknown, InventoryTransactionType.SALE)).extracting(InventoryTransaction::getItemId)
                .containsExactlyInAnyOrder(milkId, beanId);
        assertThat(stock(coasterId)).isEqualByComparingTo("99");
        assertThat(stock(cupId)).isEqualByComparingTo("97");   // 포장 2 + 배달 1
        assertThat(stock(milkId)).isEqualByComparingTo("9000");   // 200 × 5잔

        // 포장 2잔 중 1잔 취소 → 우유 · 원두와 함께 컵도 1개 환원
        save("T-2", SalesOrderType.TAKEOUT, SalesOrderStatus.PARTIALLY_REFUNDED, latte(2, 1));
        runJob();

        assertThat(ledger(takeout, InventoryTransactionType.CANCEL))
                .extracting(InventoryTransaction::getItemId, t -> t.getQtyDelta().stripTrailingZeros().toPlainString())
                .containsExactlyInAnyOrder(tuple(milkId, "200"), tuple(beanId, "18"), tuple(cupId, "1"));
        assertThat(stock(cupId)).isEqualByComparingTo("98");
    }

    @Test
    void 한_주문에_매장과_포장이_섞이면_줄마다_자기_유형의_레시피로_차감한다() {
        // 토스는 줄마다 매장 · 포장을 준다. 섞인 주문의 유형은 UNKNOWN 이지만 줄 유형으로 차감한다 (#358 리뷰)
        Long coasterId = packagingFor(RecipeAppliesTo.DINE_IN, "컵받침");
        Long cupId = packagingFor(RecipeAppliesTo.TAKEOUT_DELIVERY, "포장 컵");
        Line here = typedLatte(1, 0, SalesOrderType.DINE_IN);
        Line togo = typedLatte(2, 0, SalesOrderType.TAKEOUT);

        List<Long> ids = saveLines("X-1", SalesOrderStatus.COMPLETED, here, togo);
        runJob();

        assertThat(ids).hasSize(2);   // 같은 메뉴 · 단가 · 옵션이어도 유형이 다르면 합치지 않는다
        assertThat(salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, "X-1").orElseThrow().getOrderType())
                .isEqualTo(SalesOrderType.UNKNOWN);
        assertThat(ledger(ids.get(0), InventoryTransactionType.SALE)).extracting(InventoryTransaction::getItemId)
                .containsExactlyInAnyOrder(milkId, beanId, coasterId);
        assertThat(ledger(ids.get(1), InventoryTransactionType.SALE)).extracting(InventoryTransaction::getItemId)
                .containsExactlyInAnyOrder(milkId, beanId, cupId);
        assertThat(stock(coasterId)).isEqualByComparingTo("99");
        assertThat(stock(cupId)).isEqualByComparingTo("98");

        // 재수신: 포장 2잔 중 1잔 취소 → 포장 줄에만 반영되고 컵 1개 환원
        saveLines("X-1", SalesOrderStatus.PARTIALLY_REFUNDED, here, typedLatte(2, 1, SalesOrderType.TAKEOUT));
        runJob();

        assertThat(item(ids.get(0)).getCanceledQuantity()).isZero();
        assertThat(item(ids.get(1)).getCanceledQuantity()).isEqualTo(1);
        assertThat(stock(cupId)).isEqualByComparingTo("99");
        assertThat(stock(coasterId)).isEqualByComparingTo("99");
    }

    /** 포장재 품목(재고 100개)을 만들고 라떼 레시피에 그 주문 유형 전용 줄로 1개 넣는다 */
    private Long packagingFor(RecipeAppliesTo appliesTo, String name) {
        Long itemId = inventoryItemRepository.save(InventoryItem.create(storeId, name, ItemType.PACKAGING, null, ItemUnit.EA, null, null)).getId();
        inventoryStockCountRepository.save(InventoryStockCount.initial(storeId, itemId, new BigDecimal("100"), OPENED, null));
        recipeItemRepository.save(RecipeItem.create(storeId, latteId, itemId, BigDecimal.ONE, appliesTo, RecipeSource.OWNER, RECIPE_FROM));
        return itemId;
    }

    private Line typedLatte(int qty, int canceled, SalesOrderType orderType) {
        return new Line("M001", "카페라떼", qty, canceled, new BigDecimal("5000"), BigDecimal.ZERO, List.of(), orderType);
    }

    /** 주문 유형 없이(줄마다 유형) 여러 줄 주문 저장 → 판매 항목 번호 (줄 번호 순) */
    private List<Long> saveLines(String orderId, SalesOrderStatus status, Line... lines) {
        Instant canceledAt = status == SalesOrderStatus.COMPLETED ? null : CANCELED;
        salesService.saveOrders(storeId, integrationId, List.of(new PosOrder(orderId, ORDERED, SalesOrderType.UNKNOWN, status,
                new BigDecimal("15000"), null, canceledAt, null, Map.of("posOrderId", orderId), List.of(lines))));
        SalesOrder order = salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, orderId).orElseThrow();
        return salesOrderItemRepository.findBySalesOrderIdOrderByLineNo(order.getId()).stream().map(SalesOrderItem::getId).toList();
    }

    @Test
    void 레시피가_없거나_사용량이_음수면_NEEDS_FIX() {
        Long noRecipe = save("R-1", SalesOrderStatus.COMPLETED, line("M600", 1));
        // 라떼 우유 200 + 우유 빼기 −300 = −100 → 팔수록 재고가 늘어나므로 차감하지 않는다
        Long negative = save("R-2", SalesOrderStatus.COMPLETED, latte(1, 0, NO_MILK));

        assertThat(inventoryDeductService.deductForSale(noRecipe)).isEqualTo(SalesDeductStatus.NEEDS_FIX);
        assertThat(item(noRecipe).getProcessingError()).contains("레시피 없음");
        assertThat(inventoryDeductService.deductForSale(negative)).isEqualTo(SalesDeductStatus.NEEDS_FIX);
        assertThat(item(negative).getProcessingError()).contains(String.valueOf(milkId));
        assertThat(ledger(negative, InventoryTransactionType.SALE)).isEmpty();
        assertThat(stock(milkId)).isEqualByComparingTo("10000");
    }
}
