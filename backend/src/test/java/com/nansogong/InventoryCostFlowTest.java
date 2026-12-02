package com.nansogong;

import com.nansogong.dto.InventorySaleCost;
import com.nansogong.dto.InventorySaleCostQuery;
import com.nansogong.dto.PosOrder;
import com.nansogong.dto.PosOrder.Line;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventorySaleCostStatus;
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
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryTransactionRepository;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.RecipeItemRepository;
import com.nansogong.repository.SalesOrderItemRepository;
import com.nansogong.repository.SalesOrderRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.InventoryCostService;
import com.nansogong.service.InventoryDeductService;
import com.nansogong.service.SalesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 판매 항목별 재료 원가 흐름 (#146): POS 판매 저장 → 재고 차감 → (취소 수신 → 환원) → saleCosts 를 실제 DB(Testcontainers)로 확인한다.
 * 테스트에서는 1분 차감 작업이 꺼져 있어서 deductForSale · applyCancel 을 직접 부른다.
 *
 * 메뉴: M001 라떼 = 우유 200ml + 원두 18g. 단가는 우유 1ml 2.5원 · 원두 1g 25원 → 1잔 950원
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class InventoryCostFlowTest {

    @Autowired SalesService salesService;
    @Autowired InventoryDeductService inventoryDeductService;
    @Autowired InventoryCostService inventoryCostService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired IntegrationRepository integrationRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired PosMenuMappingRepository mappingRepository;
    @Autowired RecipeItemRepository recipeItemRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired InventoryTransactionRepository inventoryTransactionRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired ItemCostRepository itemCostRepository;
    @Autowired SalesOrderRepository salesOrderRepository;
    @Autowired SalesOrderItemRepository salesOrderItemRepository;

    static final Instant RECIPE_FROM = Instant.parse("2025-01-01T00:00:00Z");
    static final Instant ORDERED = Instant.parse("2026-11-26T23:30:00Z");
    static final Instant CANCELED = Instant.parse("2026-11-27T00:10:00Z");

    Long storeId, integrationId, milkId, beanId;

    @BeforeEach
    void setUp() {
        Long memberId = memberRepository.save(
                Member.create("c" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d2".formatted(memberId), "원가카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
        integrationId = integrationRepository.save(
                Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-" + UUID.randomUUID(), "test/ref")).getId();

        milkId = inventoryItemRepository.save(InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, null, null)).getId();
        beanId = inventoryItemRepository.save(InventoryItem.create(storeId, "원두", ItemType.INGREDIENT, null, ItemUnit.G, null, null)).getId();

        Long latteId = menuRepository.save(Menu.create(storeId, "카페라떼", "커피", new BigDecimal("5000"), MenuSource.POS)).getId();
        recipeItemRepository.save(RecipeItem.create(storeId, latteId, milkId, new BigDecimal("200"), RecipeAppliesTo.ALL, RecipeSource.OWNER, RECIPE_FROM));
        recipeItemRepository.save(RecipeItem.create(storeId, latteId, beanId, new BigDecimal("18"), RecipeAppliesTo.ALL, RecipeSource.OWNER, RECIPE_FROM));
        PosMenuMapping mapping = PosMenuMapping.unmapped(storeId, integrationId, "M001", "", "카페라떼");
        mapping.mapTo(latteId);
        mappingRepository.save(mapping);
    }

    private void cost(Long itemId, String unitCost) {
        itemCostRepository.save(ItemCost.create(storeId, itemId, new BigDecimal(unitCost), RECIPE_FROM, ItemCostSource.MANUAL, null));
    }

    /** 라떼 주문 1건 저장(같은 번호면 취소 수량만 반영) → 판매 항목 번호 */
    private Long save(String orderId, int qty, int canceled) {
        SalesOrderStatus status = canceled == 0 ? SalesOrderStatus.COMPLETED
                : canceled == qty ? SalesOrderStatus.CANCELED : SalesOrderStatus.PARTIALLY_REFUNDED;
        Line line = new Line("M001", "카페라떼", qty, canceled, new BigDecimal("5000"), BigDecimal.ZERO, List.of());
        salesService.saveOrders(storeId, integrationId, List.of(new PosOrder(orderId, ORDERED, null, status,
                new BigDecimal("5000").multiply(BigDecimal.valueOf(qty)), null, canceled == 0 ? null : CANCELED, null,
                Map.of("posOrderId", orderId), List.of(line))));
        SalesOrder order = salesOrderRepository.findByIntegrationIdAndExternalOrderId(integrationId, orderId).orElseThrow();
        return salesOrderItemRepository.findBySalesOrderIdOrderByLineNo(order.getId()).getFirst().getId();
    }

    private Map<Long, InventorySaleCost> costs(Long storeId, InventorySaleCostQuery... queries) {
        return inventoryCostService.saleCosts(storeId, List.of(queries));
    }

    @Test
    void 차감된_판매는_판매_시각_단가로_원가가_확정된다() {
        cost(milkId, "2.5");
        cost(beanId, "25");
        Long id = save("A-1", 2, 0);
        assertThat(inventoryDeductService.deductForSale(id)).isEqualTo(SalesDeductStatus.DONE);

        Map<Long, InventorySaleCost> result = costs(storeId, new InventorySaleCostQuery(id, 2, 0));

        assertThat(result.get(id).status()).isEqualTo(InventorySaleCostStatus.CONFIRMED);
        assertThat(result.get(id).cost()).isEqualByComparingTo("1900");   // 950원 × 2잔
    }

    @Test
    void 취소를_받고_환원_전에는_CANCEL_PENDING_환원_뒤에는_남은_수량_원가() {
        cost(milkId, "2.5");
        cost(beanId, "25");
        Long id = save("B-1", 3, 0);
        assertThat(inventoryCostService.lastCostChangedAt(storeId, List.of(id))).isNull();
        inventoryDeductService.deductForSale(id);
        // 과거에 만든 차감 장부로 고정한다. 발생 시각과 생성 시각을 혼동하지 않는지 확인한다
        jdbc.update("UPDATE inventory_transaction SET created_at = ? WHERE sales_order_item_id = ?",
                Timestamp.from(ORDERED), id);

        save("B-1", 3, 1);   // 1잔 취소 수신
        assertThat(costs(storeId, new InventorySaleCostQuery(id, 3, 1)).get(id).status())
                .isEqualTo(InventorySaleCostStatus.CANCEL_PENDING);
        assertThat(inventoryCostService.lastCostChangedAt(storeId, List.of(id))).isEqualTo(ORDERED);

        assertThat(inventoryDeductService.applyCancel(id)).isTrue();
        InventorySaleCost after = costs(storeId, new InventorySaleCostQuery(id, 3, 1)).get(id);
        assertThat(after.status()).isEqualTo(InventorySaleCostStatus.CONFIRMED);
        assertThat(after.cost()).isEqualByComparingTo("1900");   // 남은 2잔
        Instant cancelCreatedAt = inventoryTransactionRepository
                .findBySalesOrderItemIdAndTxnTypeOrderById(id, InventoryTransactionType.CANCEL).stream()
                .map(InventoryTransaction::getCreatedAt).max(Comparator.naturalOrder()).orElseThrow();
        assertThat(inventoryCostService.lastCostChangedAt(storeId, List.of(id)))
                .isEqualTo(cancelCreatedAt).isAfter(ORDERED).isAfter(CANCELED);
        // 같은 취소를 다시 처리해도 새 장부가 생기지 않아 변경 시각도 유지된다
        assertThat(inventoryDeductService.applyCancel(id)).isFalse();
        assertThat(inventoryCostService.lastCostChangedAt(storeId, List.of(id))).isEqualTo(cancelCreatedAt);
    }

    @Test
    void 원가_변경_시각은_다른_유형과_다른_판매_항목의_장부를_제외한다() {
        cost(milkId, "2.5");
        cost(beanId, "25");
        Long id = save("CHANGED-1", 1, 0);
        inventoryDeductService.deductForSale(id);
        Instant changedAt = inventoryCostService.lastCostChangedAt(storeId, List.of(id));
        Instant later = changedAt.plusSeconds(3600);
        // 같은 판매 번호가 붙은 다른 유형도 제외해야 한다
        jdbc.update("""
                INSERT INTO inventory_transaction (store_id, item_id, txn_type, qty_delta, sales_order_item_id,
                                                   occurred_at, recorded_at, created_at, idempotency_key)
                VALUES (?, ?, 'LOSS', -1, ?, ?, ?, ?, ?)
                """, storeId, milkId, id, Timestamp.from(later), Timestamp.from(later), Timestamp.from(later),
                "TEST-LOSS:" + UUID.randomUUID());
        Long other = save("CHANGED-2", 1, 0);
        inventoryDeductService.deductForSale(other);
        jdbc.update("UPDATE inventory_transaction SET created_at = ? WHERE sales_order_item_id = ?",
                Timestamp.from(later), other);

        assertThat(inventoryCostService.lastCostChangedAt(storeId, List.of(id))).isEqualTo(changedAt);
    }

    @Test
    void 재료_하나라도_단가_기록이_없으면_NO_UNIT_COST_이고_나중에_단가를_넣어도_그대로() {
        cost(milkId, "2.5");   // 원두 단가 없음
        Long id = save("C-1", 1, 0);
        inventoryDeductService.deductForSale(id);

        cost(beanId, "25");    // 판매 뒤에 단가를 넣어도 장부의 판매 시각 단가 사본은 그대로
        InventorySaleCost result = costs(storeId, new InventorySaleCostQuery(id, 1, 0)).get(id);

        assertThat(result).isEqualTo(InventorySaleCost.unconfirmed(InventorySaleCostStatus.NO_UNIT_COST));
    }

    @Test
    void 전부_취소된_뒤_차감된_판매는_원가_0() {
        Long id = save("D-1", 2, 2);
        inventoryDeductService.deductForSale(id);   // 장부 없이 DONE (차감 23)

        InventorySaleCost result = costs(storeId, new InventorySaleCostQuery(id, 2, 2)).get(id);

        assertThat(result.status()).isEqualTo(InventorySaleCostStatus.CONFIRMED);
        assertThat(result.cost()).isEqualByComparingTo("0");
    }

    @Test
    void 다른_매장으로_묻거나_장부가_없는_항목은_결과에_없다() {
        cost(milkId, "2.5");
        cost(beanId, "25");
        Long id = save("E-1", 1, 0);
        inventoryDeductService.deductForSale(id);
        Long pending = save("E-2", 1, 0);   // 차감 전 (장부 없음)
        Long otherMemberId = memberRepository.save(
                Member.create("o" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        Long otherStoreId = storeRepository.save(
                Store.create(otherMemberId, "%09d1".formatted(otherMemberId), "남의카페", "테스트", LocalDate.of(2026, 1, 1))).getId();

        assertThat(costs(otherStoreId, new InventorySaleCostQuery(id, 1, 0))).isEmpty();
        assertThat(inventoryCostService.lastCostChangedAt(otherStoreId, List.of(id))).isNull();
        assertThat(inventoryCostService.lastCostChangedAt(storeId, List.of(pending, -1L))).isNull();
        assertThat(costs(storeId, new InventorySaleCostQuery(pending, 1, 0), new InventorySaleCostQuery(-1L, 1, 0)))
                .isEmpty();
    }

    @Test
    void 천_개가_넘는_항목도_나눠_조회해_모두_판정한다() {
        cost(milkId, "2.5");
        cost(beanId, "25");
        Long first = save("F-1", 1, 0);
        Long last = save("F-2", 1, 0);
        inventoryDeductService.deductForSale(first);
        inventoryDeductService.deductForSale(last);

        List<InventorySaleCostQuery> queries = new ArrayList<>();
        queries.add(new InventorySaleCostQuery(first, 1, 0));
        for (long i = 1; i <= 1500; i++) {
            queries.add(new InventorySaleCostQuery(-i, 1, 0));   // 없는 항목 → 빠진다
        }
        queries.add(new InventorySaleCostQuery(last, 1, 0));   // 두 번째 묶음

        Map<Long, InventorySaleCost> result = inventoryCostService.saleCosts(storeId, queries);

        assertThat(result).containsOnlyKeys(first, last);
        assertThat(result.get(last).cost()).isEqualByComparingTo("950");
        assertThat(inventoryCostService.lastCostChangedAt(storeId,
                queries.stream().map(InventorySaleCostQuery::salesOrderItemId).toList()))
                .isEqualTo(inventoryCostService.lastCostChangedAt(storeId, List.of(first, last)));
    }
}
