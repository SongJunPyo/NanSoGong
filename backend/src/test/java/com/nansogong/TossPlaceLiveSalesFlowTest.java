package com.nansogong;

import com.nansogong.dto.SalesGroupBy;
import com.nansogong.dto.SalesSummaryResponse;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryStockCount;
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
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.InventoryTransactionRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.RecipeItemRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.InventoryDeductJob;
import com.nansogong.service.InventoryDeductService;
import com.nansogong.service.InventoryStockService;
import com.nansogong.service.PosMenuClient;
import com.nansogong.service.PosSalesSyncService;
import com.nansogong.service.SalesService;
import com.nansogong.service.SalesSummaryService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 토스플레이스 테스트 가맹점의 주문을 수집해 매출 · 결제 · 재고 반영을 원본과 대조한다 (#362).
 * 실제 토스 API 를 부르므로 CI 에서는 건너뛴다. 실행: TOSSPLACE_LIVE=true 와 TOSSPLACE_ACCESS_KEY · TOSSPLACE_ACCESS_SECRET ·
 * TOSSPLACE_MERCHANT_ID 를 환경 변수로 주고 이 테스트만 돌린다. 토스에는 조회만 한다 (주문 · 결제를 만들거나 바꾸지 않는다).
 * 기대값은 수집 코드(PosOrderClient)를 거치지 않고 같은 조회 범위의 토스 원문에서 직접 계산한다.
 * 예외: 메뉴 코드는 매핑과 맞추려고 운영 코드 PosMenuClient.menuCode 로 만든다 (이 함수 자체는 검증하지 않는다).
 * 자정(KST) 전후와 가맹점에서 주문 · 취소가 일어나는 중에는 실행하지 않는다. 기대값 조회와 수집이 따로 범위를 잡고,
 * 그 사이 토스 원본이 바뀌면 값이 어긋난다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@EnabledIfEnvironmentVariable(named = "TOSSPLACE_LIVE", matches = "true")
class TossPlaceLiveSalesFlowTest {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final BigDecimal RECIPE_QTY = new BigDecimal("200");
    private static final BigDecimal INITIAL_STOCK = new BigDecimal("1000000");
    private static final int MAX_PAGES = 100;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.external.tossplace-base-url", () -> System.getenv()
                .getOrDefault("TOSSPLACE_BASE_URL", "https://open-api.tossplace.com/api-public/openapi/v1"));
    }

    @Autowired PosSalesSyncService sync;
    @Autowired SalesSummaryService summary;
    @Autowired SalesService salesService;
    @Autowired InventoryDeductService deductService;
    @Autowired InventoryStockService inventoryStock;
    @Autowired InventoryTransactionRepository transactions;
    @Autowired InventoryItemRepository inventoryItems;
    @Autowired InventoryStockCountRepository stockCounts;
    @Autowired MenuRepository menus;
    @Autowired RecipeItemRepository recipeItems;
    @Autowired PosMenuMappingRepository mappings;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired IntegrationRepository integrations;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired @Qualifier("tossPlaceRestClient") RestClient toss;

    @Test
    void 실제_토스_주문을_수집하면_원본과_매출_결제_재고가_맞고_다시_수집해도_중복되지_않는다() {
        String merchantId = System.getenv("TOSSPLACE_MERCHANT_ID");
        assertThat(merchantId).as("TOSSPLACE_MERCHANT_ID").isNotBlank();
        assertThat(System.getenv("TOSSPLACE_ACCESS_KEY")).as("TOSSPLACE_ACCESS_KEY").isNotBlank();
        assertThat(System.getenv("TOSSPLACE_ACCESS_SECRET")).as("TOSSPLACE_ACCESS_SECRET").isNotBlank();
        LocalDate today = LocalDate.now(KST);
        Expected expected = expected(merchantId, today.atStartOfDay(KST).toInstant());
        assertThat(expected.completedOrders).as("검증할 완료 주문이 토스에 있어야 한다").isPositive();

        // 매장 · 연동 · 가장 많이 팔린 메뉴 하나만 레시피와 연결한다. 나머지 메뉴는 미연결로 둔다
        Fixture mine = fixture(merchantId, expected.topMenuCode);
        Fixture other = fixture(null, expected.topMenuCode);   // 같은 메뉴 코드를 가진 다른 매장 (토스 연동 없음)

        sync.sync(mine.storeId, mine.integrationId);
        runDeductJob();
        Snapshot first = snapshot(mine, expected, today);

        // 1) 원본 → 판매 저장: 주문 수 · 상태
        assertThat(first.savedOrders).as("저장된 주문 수 = 토스 완료 + 취소").isEqualTo(expected.completedOrders + expected.canceledOrders);
        assertThat(first.canceledOrders).as("취소 주문").isEqualTo(expected.canceledOrders);
        // 2) 매출 합계 · 영업일별 추이 · 할인 (취소 주문은 0원, 주문 수에서 빠짐)
        assertThat(first.totals.salesAmount()).as("기간 매출").isEqualByComparingTo(expected.totalSales());
        assertThat(first.totals.orderCount()).as("기간 주문 수").isEqualTo(expected.completedOrders);
        assertThat(first.totals.discountAmount()).as("기간 할인").isEqualByComparingTo(expected.totalDiscount());
        assertThat(first.days).as("영업일별 매출 · 주문 수").isEqualTo(expected.days);
        // 3) 결제 기록
        assertThat(first.payments).as("결제 상태별 건수 · 금액").isEqualTo(expected.payments);
        // 4) 재고: 연결한 메뉴의 옵션 없는 완료 수량 × 레시피만큼만 차감. 미연결 메뉴 · 미연결 옵션 줄은 NEEDS_FIX 로 남고 차감하지 않는다
        assertThat(first.stock).as("연결 메뉴 재고 차감")
                .isEqualByComparingTo(INITIAL_STOCK.subtract(RECIPE_QTY.multiply(BigDecimal.valueOf(expected.topMenuQty))));
        assertThat(first.deductStatus.getOrDefault("PENDING", 0L)).as("차감 대기 남음 없음").isZero();
        if (expected.needsFixLines > 0) assertThat(first.deductStatus.get("NEEDS_FIX")).as("미연결 메뉴 · 옵션 줄").isPositive();
        // 5) 수집 완료일 = 어제
        assertThat(integrations.findById(mine.integrationId).orElseThrow().salesCompleteThrough()).contains(today.minusDays(1));
        // 6) 다른 매장은 바뀌지 않는다
        assertOtherStoreUntouched(other);

        // 같은 범위를 다시 수집한다 (완료일을 지워 처음부터): 판매 · 결제 · 재고가 늘지 않는다
        jdbc.update("UPDATE integration SET sync_state = sync_state - 'order' WHERE integration_id = ?", mine.integrationId);
        sync.sync(mine.storeId, mine.integrationId);
        runDeductJob();
        Snapshot again = snapshot(mine, expected, today);
        assertThat(again).as("재수집 후에도 같아야 한다").usingRecursiveComparison().isEqualTo(first);
        assertOtherStoreUntouched(other);

        System.out.printf("[#362 live] merchant=%s range=~%s completed=%d canceled=%d sales=%s discount=%s days=%s payments=%s top=%s x%d stock=%s deduct=%s%n",
                merchantId, today, expected.completedOrders, expected.canceledOrders, expected.totalSales(), expected.totalDiscount(),
                expected.days, expected.payments, expected.topMenuCode, expected.topMenuQty, first.stock, first.deductStatus);
    }

    // ---- 기대값: 토스 원문 (PosSalesSyncService 와 같은 범위: 처음부터 ~ 오늘 0시, 완료 · 취소 주문) ----

    private Expected expected(String merchantId, Instant to) {
        Expected e = new Expected();
        Map<String, Long> menuQty = new HashMap<>();
        String cursor = null;
        boolean done = false;
        for (int page = 0; page < MAX_PAGES && !done; page++) {
            String c = cursor;
            byte[] body = toss.get().uri(u -> {
                var uri = u.path("/merchants/{merchantId}/order/orders/by-cursor")
                        .queryParam("to", to.toString()).queryParam("size", 100).queryParam("sortOrder", "ASC")
                        .queryParam("orderStates", "COMPLETED", "CANCELLED");
                if (c != null) uri.queryParam("cursor", c);
                return uri.build(merchantId);
            }).accept(MediaType.APPLICATION_JSON).retrieve().body(byte[].class);
            JsonNode result = json.readTree(body).path("success");
            for (JsonNode order : result.path("items")) e.add(order, menuQty);
            JsonNode next = result.get("cursor");
            done = next == null || next.isNull() || result.path("items").isEmpty();
            if (!done) cursor = next.asString();
        }
        assertThat(done).as("토스 주문이 %d쪽(쪽당 100건)을 넘어 기대값을 끝까지 계산하지 못했다. 주문이 적은 가맹점으로 실행한다", MAX_PAGES).isTrue();
        menuQty.entrySet().stream().max(Map.Entry.comparingByValue()).ifPresent(top -> {
            e.topMenuCode = top.getKey();
            e.topMenuQty = e.plainQtyByMenu.getOrDefault(top.getKey(), 0L);
        });
        e.needsFixLines = e.completedLines - e.plainLinesByMenu.getOrDefault(e.topMenuCode, 0L);
        return e;
    }

    private static final class Expected {
        long completedOrders;
        long canceledOrders;
        long completedLines;
        /** 옵션 없는 줄의 수량 · 줄 수. 테스트는 기본 메뉴만 연결하므로 옵션이 붙은 줄은 NEEDS_FIX 로 남는다 (domain.md 판매 → 재고 차감 7) */
        final Map<String, Long> plainQtyByMenu = new HashMap<>();
        final Map<String, Long> plainLinesByMenu = new HashMap<>();
        final TreeMap<LocalDate, DayValue> days = new TreeMap<>();
        final TreeMap<String, PaymentValue> payments = new TreeMap<>();
        BigDecimal gross = BigDecimal.ZERO;
        String topMenuCode;
        long topMenuQty;
        long needsFixLines;

        void add(JsonNode order, Map<String, Long> menuQty) {
            for (JsonNode p : order.path("payments")) {
                String status = p.path("state").asString();
                payments.merge(status.equals("CANCELLED") ? "CANCELED" : status,
                        new PaymentValue(1, p.path("amount").decimalValue()), PaymentValue::plus);
            }
            if (order.path("orderState").asString().equals("CANCELLED")) {
                canceledOrders++;
                return;
            }
            completedOrders++;
            LocalDate day = LocalDate.ofInstant(Instant.parse(order.path("createdAt").asString()), KST);
            BigDecimal total = order.path("chargePrice").path("totalAmount").decimalValue();
            days.merge(day, new DayValue(total, 1), DayValue::plus);
            for (JsonNode line : order.path("lineItems")) {
                completedLines++;
                long qty = line.path("quantity").asLong();
                BigDecimal unit = line.path("itemPrice").path("priceValue").decimalValue();
                for (JsonNode choice : line.path("optionChoices")) {
                    unit = unit.add(choice.path("priceValue").decimalValue().multiply(BigDecimal.valueOf(choice.path("quantity").asLong())));
                }
                gross = gross.add(unit.multiply(BigDecimal.valueOf(qty)));
                String code = PosMenuClient.menuCode(line.path("item").path("title").asString());
                menuQty.merge(code, qty, Long::sum);
                if (line.path("optionChoices").isEmpty()) {
                    plainQtyByMenu.merge(code, qty, Long::sum);
                    plainLinesByMenu.merge(code, 1L, Long::sum);
                }
            }
        }

        BigDecimal totalSales() {
            return days.values().stream().map(DayValue::sales).reduce(BigDecimal.ZERO, BigDecimal::add);
        }

        /** 할인 = 완료 주문의 줄 정가 합 − 결제액 합 (줄 할인 + 주문 할인) */
        BigDecimal totalDiscount() {
            return gross.subtract(totalSales());
        }
    }

    record DayValue(BigDecimal sales, long orders) {
        DayValue plus(DayValue o) { return new DayValue(sales.add(o.sales), orders + o.orders); }

        @Override public boolean equals(Object o) {
            return o instanceof DayValue d && sales.compareTo(d.sales) == 0 && orders == d.orders;
        }

        @Override public int hashCode() { return Long.hashCode(orders); }
    }

    record PaymentValue(long count, BigDecimal amount) {
        PaymentValue plus(PaymentValue o) { return new PaymentValue(count + o.count, amount.add(o.amount)); }

        @Override public boolean equals(Object o) {
            return o instanceof PaymentValue p && count == p.count && amount.compareTo(p.amount) == 0;
        }

        @Override public int hashCode() { return Long.hashCode(count); }
    }

    // ---- 수집 결과 ----

    record Fixture(Long memberId, Long storeId, Long integrationId, Long itemId) {}

    record Snapshot(long savedOrders, long canceledOrders, SalesSummaryResponse.Totals totals, Map<LocalDate, DayValue> days,
                    Map<String, PaymentValue> payments, BigDecimal stock, Map<String, Long> deductStatus) {}

    private Snapshot snapshot(Fixture f, Expected expected, LocalDate today) {
        LocalDate from = expected.days.isEmpty() ? today.minusDays(1) : expected.days.firstKey();
        SalesSummaryResponse s = summary.getSummary(f.memberId, f.storeId, from, today.minusDays(1), SalesGroupBy.DAY, null, null);
        Map<LocalDate, DayValue> days = new TreeMap<>();
        for (SalesSummaryResponse.Bucket b : s.trend()) {
            if (b.orderCount() != null && b.orderCount() > 0) days.put(b.start(), new DayValue(b.salesAmount(), b.orderCount()));
        }
        Map<String, PaymentValue> payments = new TreeMap<>();
        jdbc.query("SELECT status, count(*), coalesce(sum(amount), 0) FROM sales_payment WHERE store_id = ? GROUP BY status",
                rs -> { payments.put(rs.getString(1), new PaymentValue(rs.getLong(2), rs.getBigDecimal(3))); }, f.storeId);
        Map<String, Long> deduct = new TreeMap<>();
        jdbc.query("""
                SELECT i.deduct_status, count(*) FROM sales_order_item i JOIN sales_order o ON o.sales_order_id = i.sales_order_id
                WHERE o.store_id = ? GROUP BY i.deduct_status""",
                rs -> { deduct.put(rs.getString(1), rs.getLong(2)); }, f.storeId);
        return new Snapshot(
                count("SELECT count(*) FROM sales_order WHERE store_id = ?", f.storeId),
                count("SELECT count(*) FROM sales_order WHERE store_id = ? AND status = 'CANCELED'", f.storeId),
                s.totals(), days, payments,
                inventoryStock.getStock(f.memberId, f.storeId, f.itemId, null).estimatedQty(), deduct);
    }

    private void assertOtherStoreUntouched(Fixture other) {
        assertThat(count("SELECT count(*) FROM sales_order WHERE store_id = ?", other.storeId)).as("다른 매장 판매").isZero();
        assertThat(count("SELECT count(*) FROM sales_payment WHERE store_id = ?", other.storeId)).as("다른 매장 결제").isZero();
        assertThat(inventoryStock.getStock(other.memberId, other.storeId, other.itemId, null).estimatedQty())
                .as("다른 매장 재고").isEqualByComparingTo(INITIAL_STOCK);
    }

    private long count(String sql, Long storeId) {
        Long n = jdbc.queryForObject(sql, Long.class, storeId);
        return n == null ? 0 : n;
    }

    private Fixture fixture(String merchantId, String menuCode) {
        Member member = members.save(Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000"));
        Long storeId = stores.save(Store.create(member.getId(), "%09d1".formatted(member.getId()), "토스검증", "테스트", LocalDate.of(2026, 1, 1))).getId();
        Long itemId = inventoryItems.save(InventoryItem.create(storeId, "원두", ItemType.INGREDIENT, null, ItemUnit.G, null, null)).getId();
        stockCounts.save(InventoryStockCount.initial(storeId, itemId, INITIAL_STOCK, Instant.parse("2025-01-01T00:00:00Z"), null));
        Long menuId = menus.save(Menu.create(storeId, menuCode, "커피", new BigDecimal("1000"), MenuSource.POS)).getId();
        recipeItems.save(RecipeItem.create(storeId, menuId, itemId, RECIPE_QTY, RecipeAppliesTo.ALL, RecipeSource.OWNER,
                Instant.parse("2025-01-01T00:00:00Z")));
        Long integrationId = null;
        if (merchantId != null) {
            integrationId = integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, merchantId, "live/362")).getId();
            PosMenuMapping mapping = PosMenuMapping.unmapped(storeId, integrationId, menuCode, "", menuCode);
            mapping.mapTo(menuId);
            mappings.save(mapping);
        }
        return new Fixture(member.getId(), storeId, integrationId, itemId);
    }

    /** 1분 차감 작업은 테스트에서 꺼져 있어 직접 돌린다 */
    private void runDeductJob() {
        InventoryDeductJob job = new InventoryDeductJob(salesService, deductService, transactions);
        for (int i = 0; i < 50; i++) {
            job.deductSales();
            job.applyCancels(100);
            if (salesService.findItemIdsByDeductStatus(SalesDeductStatus.PENDING, 0, 1).isEmpty()) return;
        }
    }
}
