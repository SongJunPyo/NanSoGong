package com.nansogong;

import com.nansogong.dto.PosOrder;
import com.nansogong.model.Integration;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryStockCount;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.RecipeItem;
import com.nansogong.model.RecipeSource;
import com.nansogong.model.SalesDeductStatus;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.Member;
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.SalesOrderType;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.InventoryTransactionRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.RecipeItemRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.SalesOrderRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.InventoryDeductJob;
import com.nansogong.service.InventoryDeductService;
import com.nansogong.service.InventoryStockService;
import com.nansogong.dto.PosPayment;
import com.nansogong.service.PosOrderClient;
import com.nansogong.service.PosPaymentClient;
import com.nansogong.service.PosPaymentSyncService;
import tools.jackson.databind.json.JsonMapper;
import com.nansogong.service.SalesService;
import com.nansogong.service.PosSalesSyncService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 토스 조회 결과가 판매 DB에 저장되고 모든 페이지 뒤에만 완료일이 남는 흐름. */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PosSalesSyncFlowTest {
    @Autowired PosSalesSyncService sync;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired IntegrationRepository integrations;
    @Autowired SalesOrderRepository sales;
    @Autowired JdbcTemplate jdbc;
    @Autowired SalesService salesService;
    @Autowired InventoryDeductService deductService;
    @Autowired InventoryStockService inventoryStock;
    @Autowired InventoryTransactionRepository transactions;
    @Autowired InventoryItemRepository inventoryItems;
    @Autowired InventoryStockCountRepository stockCounts;
    @Autowired MenuRepository menus;
    @Autowired RecipeItemRepository recipeItems;
    @Autowired PosMenuMappingRepository mappings;
    @MockitoBean PosOrderClient orders;
    @MockitoBean PosPaymentClient paymentClient;
    @Autowired PosPaymentSyncService paymentSync;
    @Autowired JsonMapper json;

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Test
    void 모든_페이지를_저장한_뒤_완료일을_기록하고_재수집은_중복되지_않는다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "42", "test/ref"));
        var first = new PosOrderClient.Page(List.of(order("O-" + UUID.randomUUID())), List.of(), "next");
        var last = new PosOrderClient.Page(List.of(), List.of(), null);
        when(orders.fetch(eq("42"), any(), any(), eq(null))).thenReturn(first);
        when(orders.fetch(eq("42"), any(), any(), eq("next"))).thenReturn(last);

        sync.sync(storeId, integration.getId());
        clearCompleteThrough(integration.getId());   // 같은 범위를 다시 받게 해서 재수신을 확인한다
        sync.sync(storeId, integration.getId());

        assertThat(sales.findAll()).filteredOn(o -> o.getIntegrationId().equals(integration.getId())).hasSize(1);
        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough())
                .contains(LocalDate.now(KST).minusDays(1));
        verify(orders, times(2)).fetch(eq("42"), isNull(), any(), eq(null));
    }

    @Test
    void 완료일이_있으면_그다음_날보다_7일_앞부터_겹쳐_읽고_이미_어제까지면_조회하지_않는다() {
        Long storeId = store();
        LocalDate today = LocalDate.now(KST);
        Integration connected = Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "44", "test/ref");
        connected.recordSalesCompleteThrough(today.minusDays(3));
        Integration integration = integrations.save(connected);
        when(orders.fetch(eq("44"), any(), any(), any())).thenReturn(new PosOrderClient.Page(List.of(), List.of(), null));

        sync.sync(storeId, integration.getId());
        sync.sync(storeId, integration.getId());

        verify(orders, times(1)).fetch("44", today.minusDays(9).atStartOfDay(KST).toInstant(),   // 완료일(−3) 다음 날(−2) − 7일
                today.atStartOfDay(KST).toInstant(), null);
        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough()).contains(today.minusDays(1));
    }

    @Test
    void 다음_페이지가_실패하면_완료일을_기록하지_않는다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "43", "test/ref"));
        when(orders.fetch(eq("43"), any(), any(), eq(null)))
                .thenReturn(new PosOrderClient.Page(List.of(order("O-" + UUID.randomUUID())), List.of(), "next"));
        when(orders.fetch(eq("43"), any(), any(), eq("next"))).thenThrow(new IllegalStateException("unavailable"));

        assertThatThrownBy(() -> sync.sync(storeId, integration.getId())).isInstanceOf(IllegalStateException.class);
        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough()).isEmpty();
    }

    @Test
    void 바꾸지_못한_주문은_로그만_남기고_나머지를_저장해_완료일을_기록한다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "45", "test/ref"));
        PosOrder later = order("O-" + UUID.randomUUID());
        when(orders.fetch(eq("45"), any(), any(), eq(null)))
                .thenReturn(new PosOrderClient.Page(List.of(), List.of("O-bad"), "next"));
        when(orders.fetch(eq("45"), any(), any(), eq("next")))
                .thenReturn(new PosOrderClient.Page(List.of(later), List.of(), null));

        sync.sync(storeId, integration.getId());

        assertThat(sales.findByIntegrationIdAndExternalOrderId(integration.getId(), later.externalOrderId())).isPresent();
        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough())
                .contains(LocalDate.now(KST).minusDays(1));
    }

    @Test
    void 수집_중_연동을_해제하면_다음_페이지를_읽지_않는다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "46", "test/ref"));
        when(orders.fetch(eq("46"), any(), any(), eq(null))).thenAnswer(call -> {
            Integration current = integrations.findById(integration.getId()).orElseThrow();
            current.disconnect();
            integrations.save(current);
            return new PosOrderClient.Page(List.of(order("O-" + UUID.randomUUID())), List.of(), "next");
        });

        assertThatThrownBy(() -> sync.sync(storeId, integration.getId())).isInstanceOf(IllegalStateException.class);
        verify(orders, never()).fetch(eq("46"), any(), any(), eq("next"));
        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough()).isEmpty();
    }

    @Test
    void 판매_뒤_늦게_취소된_주문을_다시_받으면_취소가_반영되고_재고가_환원된다() {
        Long storeId = store();
        Long memberId = stores.findById(storeId).orElseThrow().getMemberId();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "47", "test/ref"));
        Long milk = inventoryItems.save(InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, null, null)).getId();
        stockCounts.save(InventoryStockCount.initial(storeId, milk, new BigDecimal("10000"), Instant.parse("2025-01-01T00:00:00Z"), null));
        Long latte = menus.save(Menu.create(storeId, "아메리카노", "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
        recipeItems.save(RecipeItem.create(storeId, latte, milk, new BigDecimal("200"), RecipeAppliesTo.ALL, RecipeSource.OWNER,
                Instant.parse("2025-01-01T00:00:00Z")));
        PosMenuMapping mapping = PosMenuMapping.unmapped(storeId, integration.getId(), "아메리카노", "", "아메리카노");
        mapping.mapTo(latte);
        mappings.save(mapping);

        String orderId = "O-" + UUID.randomUUID();
        Instant ordered = Instant.now().minus(Duration.ofDays(2));
        PosOrder paid = new PosOrder(orderId, ordered, SalesOrderType.TAKEOUT, SalesOrderStatus.COMPLETED,
                new BigDecimal("9000"), BigDecimal.ZERO, null, ordered, Map.of("id", orderId),
                List.of(new PosOrder.Line("아메리카노", "아메리카노", 2, 0, new BigDecimal("4500"), BigDecimal.ZERO, List.of())));
        // PosOrderClient 는 CANCELLED 주문의 모든 줄을 수량만큼 취소로 바꾼다 (PosOrderClientTest)
        PosOrder canceled = new PosOrder(orderId, ordered, SalesOrderType.TAKEOUT, SalesOrderStatus.CANCELED,
                new BigDecimal("9000"), BigDecimal.ZERO, ordered.plus(Duration.ofDays(1)), ordered.plus(Duration.ofDays(1)), Map.of("id", orderId),
                List.of(new PosOrder.Line("아메리카노", "아메리카노", 2, 2, new BigDecimal("4500"), BigDecimal.ZERO, List.of())));
        when(orders.fetch(eq("47"), any(), any(), eq(null)))
                .thenReturn(new PosOrderClient.Page(List.of(paid), List.of(), null))
                .thenReturn(new PosOrderClient.Page(List.of(canceled), List.of(), null));

        sync.sync(storeId, integration.getId());
        runDeductJob();
        assertThat(inventoryStock.getStock(memberId, storeId, milk, null).estimatedQty()).isEqualByComparingTo("9600");

        clearCompleteThrough(integration.getId());   // 다음 날 수집에서 취소된 같은 주문을 다시 받는다
        sync.sync(storeId, integration.getId());
        runDeductJob();

        assertThat(sales.findByIntegrationIdAndExternalOrderId(integration.getId(), orderId).orElseThrow().getStatus())
                .isEqualTo(SalesOrderStatus.CANCELED);
        assertThat(inventoryStock.getStock(memberId, storeId, milk, null).estimatedQty()).isEqualByComparingTo("10000");
    }

    /** 1분 차감 작업은 테스트에서 꺼져 있어 직접 돌린다. 다른 테스트가 남긴 PENDING 이 있으면 몇 번 더 돈다 */
    private void runDeductJob() {
        InventoryDeductJob job = new InventoryDeductJob(salesService, deductService, transactions);
        for (int i = 0; i < 20; i++) {
            job.deductSales();
            job.applyCancels(100);
            if (salesService.findItemIdsByDeductStatus(SalesDeductStatus.PENDING, 0, 1).isEmpty()) {
                return;
            }
        }
    }

    private void clearCompleteThrough(Long integrationId) {
        jdbc.update("UPDATE integration SET sync_state = sync_state - 'order' WHERE integration_id = ?", integrationId);
    }

    @Test
    void 주문_웹훅의_주문_하나를_저장하고_다시_받아도_중복되지_않으며_완료일은_바꾸지_않는다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "48", "test/ref"));
        String orderId = "O-" + UUID.randomUUID();
        when(orders.fetchOne("48", orderId)).thenReturn(java.util.Optional.of(order(orderId)));
        when(orders.fetchOne("48", "O-OPEN")).thenReturn(java.util.Optional.empty());   // 진행 중인 주문

        sync.syncOrder(storeId, integration.getId(), orderId);
        sync.syncOrder(storeId, integration.getId(), orderId);   // 토스가 다시 보냄
        sync.syncOrder(storeId, integration.getId(), "O-OPEN");

        assertThat(sales.findAll()).filteredOn(o -> o.getIntegrationId().equals(integration.getId())).hasSize(1);
        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough()).isEmpty();
    }

    @Test
    void 저장한_완료_주문은_다음_수집에서_결제를_다시_확인한다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "49", "test/ref"));
        String orderId = "O-" + UUID.randomUUID();
        when(orders.fetch(eq("49"), any(), any(), eq(null)))
                .thenReturn(new PosOrderClient.Page(List.of(order(orderId)), List.of(), null));
        when(paymentClient.fetchByOrder("49", orderId)).thenReturn(List.of(new PosPayment("P-" + orderId, orderId, "CARD",
                "신한카드", new BigDecimal("4500"), Instant.now().minusSeconds(3000), "APPROVED", null)));

        sync.sync(storeId, integration.getId());
        clearCompleteThrough(integration.getId());
        sync.sync(storeId, integration.getId());

        verify(paymentClient, times(2)).fetchByOrder("49", orderId);
        Map<String, Object> saved = jdbc.queryForMap(
                "SELECT method, card_company, amount, status FROM sales_payment WHERE store_id = ? AND external_payment_id = ?",
                storeId, "P-" + orderId);
        assertThat(saved).containsEntry("method", "CARD").containsEntry("card_company", "신한카드").containsEntry("status", "APPROVED");
        assertThat((BigDecimal) saved.get("amount")).isEqualByComparingTo("4500");

        // 결제 취소 웹훅: 같은 행을 취소로 바꾼다. 토스 결제 시각에 시간대가 없으면 한국 시간으로 읽는다
        paymentSync.saveFromEvent(integration.getId(), json.readTree(("{\"id\":\"P-%s\",\"orderId\":\"%s\",\"state\":\"CANCELLED\","
                + "\"sourceType\":\"CARD\",\"amount\":4500,\"approvedAt\":\"2026-12-05T10:00:00\","
                + "\"cancelledAt\":\"2026-12-05T11:00:00\"}").formatted(orderId, orderId)));

        Map<String, Object> canceled = jdbc.queryForMap(
                "SELECT status, canceled_at FROM sales_payment WHERE store_id = ? AND external_payment_id = ?",
                storeId, "P-" + orderId);
        assertThat(canceled).containsEntry("status", "CANCELED");
        assertThat(((java.sql.Timestamp) canceled.get("canceled_at")).toInstant()).isEqualTo(Instant.parse("2026-12-05T02:00:00Z"));
    }

    @Test
    void 결제_조회가_실패해도_판매_완료일을_기록하고_연속_실패면_그_수집의_호출을_멈춘다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "50", "test/ref"));
        List<PosOrder> first = java.util.stream.IntStream.range(0, 2)
                .mapToObj(i -> order("O-" + UUID.randomUUID())).toList();
        List<PosOrder> last = java.util.stream.IntStream.range(0, 2)
                .mapToObj(i -> order("O-" + UUID.randomUUID())).toList();
        when(orders.fetch(eq("50"), any(), any(), eq(null)))
                .thenReturn(new PosOrderClient.Page(first, List.of(), "next"));
        when(orders.fetch(eq("50"), any(), any(), eq("next")))
                .thenReturn(new PosOrderClient.Page(last, List.of(), null));
        when(paymentClient.fetchByOrder(eq("50"), any())).thenThrow(new IllegalStateException("unavailable"));

        sync.sync(storeId, integration.getId());

        assertThat(integrations.findById(integration.getId()).orElseThrow().salesCompleteThrough())
                .contains(LocalDate.now(KST).minusDays(1));
        assertThat(sales.findAll()).filteredOn(o -> o.getIntegrationId().equals(integration.getId())).hasSize(4);
        verify(paymentClient, times(3)).fetchByOrder(eq("50"), any());
    }

    @Test
    void 같은_금액으로_카드에서_현금으로_바뀌어도_재수집으로_바로잡는다() {
        Long storeId = store();
        Integration integration = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "51", "test/ref"));
        String orderId = "O-" + UUID.randomUUID();
        when(orders.fetch(eq("51"), any(), any(), eq(null)))
                .thenReturn(new PosOrderClient.Page(List.of(order(orderId)), List.of(), null));
        Instant approved = Instant.now().minusSeconds(3000);
        PosPayment card = new PosPayment("CARD-" + orderId, orderId, "CARD", null,
                new BigDecimal("4500"), approved, "APPROVED", null);
        PosPayment canceledCard = new PosPayment(card.externalPaymentId(), orderId, "CARD", null,
                new BigDecimal("4500"), approved, "CANCELED", approved.plusSeconds(60));
        PosPayment cash = new PosPayment("CASH-" + orderId, orderId, "CASH", null,
                new BigDecimal("4500"), approved.plusSeconds(120), "APPROVED", null);
        when(paymentClient.fetchByOrder("51", orderId)).thenReturn(List.of(card)).thenReturn(List.of(canceledCard, cash));

        sync.sync(storeId, integration.getId());
        clearCompleteThrough(integration.getId());
        sync.sync(storeId, integration.getId());

        verify(paymentClient, times(2)).fetchByOrder("51", orderId);
        assertThat(jdbc.queryForList("SELECT status FROM sales_payment WHERE external_payment_id = ?", String.class,
                card.externalPaymentId())).containsExactly("CANCELED");
        assertThat(jdbc.queryForList("SELECT status FROM sales_payment WHERE external_payment_id = ?", String.class,
                cash.externalPaymentId())).containsExactly("APPROVED");
    }

    private Long store() {
        Member member = members.save(Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000"));
        return stores.save(Store.create(member.getId(), "%09d1".formatted(member.getId()), "테스트카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    private static PosOrder order(String id) {
        Instant now = Instant.now();
        return new PosOrder(id, now.minusSeconds(3600), SalesOrderType.TAKEOUT, SalesOrderStatus.COMPLETED,
                new BigDecimal("4500"), BigDecimal.ZERO, null, now, Map.of("id", id),
                List.of(new PosOrder.Line("아메리카노", "아메리카노", 1, 0, new BigDecimal("4500"), BigDecimal.ZERO, List.of())));
    }
}
