package com.nansogong;

import com.jayway.jsonpath.JsonPath;
import com.nansogong.dto.InventoryStockCountRequest;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.InventoryPolicyService;
import com.nansogong.service.InventoryStockService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 품목 부족 기준(발주 검토 기준) 설정 흐름 (#327): 자동 기본값 · 여유 일수 변경 · 직접 지정 · 자동 복귀를 실제 DB(Testcontainers)로 확인한다.
 * 직접 지정값은 매일 산정이 덮어쓰지 않는다. 다른 매장 403, 없는 품목 404, 사용 중지 품목 저장 409, 잘못된 값 400.
 *
 * 예) 우유 (관리 단위 ml, 1팩 = 1,000ml): "5팩 이하면 부족" → 화면이 5,000 으로 바꿔 보낸다
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class InventoryReorderSettingFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired InventoryPolicyService inventoryPolicyService;
    @Autowired InventoryStockService inventoryStockService;
    @Autowired JdbcTemplate jdbc;

    MockMvc mockMvc;
    Long memberId, storeId, milkId;
    String url;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId, 1);
        milkId = inventoryItemRepository.save(
                InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, "팩", new BigDecimal("1000"))).getId();
        url = "/api/stores/" + storeId + "/inventory-items/" + milkId + "/reorder-setting";
    }

    @Test
    void 새_품목은_자동_여유_1일이다() throws Exception {
        callAs(memberId, get(url)).andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("AUTO"))
                .andExpect(jsonPath("$.bufferDays").value(1))
                .andExpect(jsonPath("$.manualReorderPoint").value(nullValue()))
                .andExpect(jsonPath("$.autoReorderPoint").value(nullValue()))
                .andExpect(jsonPath("$.reorderPoint").value(nullValue()))
                .andExpect(jsonPath("$.unit").value("ML"))
                .andExpect(jsonPath("$.purchaseUnit").value("팩"))
                .andExpect(jsonPath("$.packSize").value(1000))
                .andExpect(jsonPath("$.active").value(true));
    }

    @Test
    void 직접_지정하면_그_수량이_기준이고_다시_계산해도_그대로다() throws Exception {
        putSetting("{\"mode\":\"MANUAL\",\"bufferDays\":1,\"manualReorderPoint\":5000}").andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("MANUAL"))
                .andExpect(jsonPath("$.manualReorderPoint").value(5000))
                .andExpect(jsonPath("$.reorderPoint").value(5000));

        inventoryPolicyService.refresh(storeId);   // 쓰는 레시피가 없어 자동 기준은 못 정한다 (NO_USAGE)

        Map<String, Object> row = row();
        assertThat((BigDecimal) row.get("reorder_point")).isEqualByComparingTo("5000");
        assertThat(row.get("reorder_mode")).isEqualTo("MANUAL");
        assertThat((String) row.get("basis")).contains("NO_USAGE");
    }

    @Test
    void 자동으로_돌아가면_최신_자동_기준을_쓴다() throws Exception {
        InventoryItem item = inventoryItemRepository.findById(milkId).orElseThrow();
        item.applyPolicy(new BigDecimal("8000"), null, Map.of("autoReorderPoint", new BigDecimal("8000"), "method", "FORECAST_ERROR"));
        inventoryItemRepository.saveAndFlush(item);

        putSetting("{\"mode\":\"MANUAL\",\"bufferDays\":1,\"manualReorderPoint\":5000}").andExpect(status().isOk());
        putSetting("{\"mode\":\"AUTO\",\"bufferDays\":1,\"manualReorderPoint\":null}").andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("AUTO"))
                .andExpect(jsonPath("$.manualReorderPoint").value(nullValue()))
                .andExpect(jsonPath("$.autoReorderPoint").value(8000))
                .andExpect(jsonPath("$.reorderPoint").value(8000))
                .andExpect(jsonPath("$.policy.method").value("FORECAST_ERROR"));
        assertThat(row().get("manual_reorder_point")).isNull();
    }

    @Test
    void 자동_기준이_없는데_자동으로_돌아가면_기준_산정_전이다() throws Exception {
        inventoryStockService.setInitialStock(memberId, storeId, milkId,
                new InventoryStockCountRequest(new BigDecimal("3000"), OffsetDateTime.now().minusHours(1), null));
        putSetting("{\"mode\":\"MANUAL\",\"bufferDays\":1,\"manualReorderPoint\":5000}").andExpect(status().isOk());
        assertThat(stock()).containsEntry("status", "SHORTAGE").containsEntry("reorderMode", "MANUAL");

        putSetting("{\"mode\":\"AUTO\",\"bufferDays\":1}").andExpect(status().isOk())
                .andExpect(jsonPath("$.reorderPoint").value(nullValue()));

        assertThat(stock()).containsEntry("status", "NO_THRESHOLD").containsEntry("reorderMode", "AUTO");
    }

    @Test
    void 자동에서_여유_일수를_바꾸면_커밋_뒤_다시_계산한다() throws Exception {
        // 우유를 쓰는 라떼 + 배송 2일 거래처 → 보호 기간 = 2 + 여유 일수 (과거 장부가 없어 기준은 못 정하지만 근거에 보호 기간이 남는다)
        Long supplierId = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(storeId, "○○유통", PurchaseOrderChannel.MANUAL, null, 2)).getId();
        jdbc.update("update item set default_supplier_id = ? where item_id = ?", supplierId, milkId);
        Long latte = menuRepository.save(Menu.create(storeId, "라떼", "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
        jdbc.update("INSERT INTO recipe_item (store_id, menu_id, item_id, quantity, applies_to, source, valid_from) VALUES (?, ?, ?, 200, ?, 'OWNER', ?)",
                storeId, latte, milkId, RecipeAppliesTo.ALL.name(), Timestamp.from(Instant.parse("2025-01-01T00:00:00Z")));

        withAutoRefresh(() -> putSetting("{\"mode\":\"AUTO\",\"bufferDays\":3}").andExpect(status().isOk())
                .andExpect(jsonPath("$.bufferDays").value(3)));

        Map<String, Object> basis = JsonPath.read((String) row().get("basis"), "$");
        assertThat(basis).containsEntry("protectionDays", 5).containsEntry("bufferDays", 3);

        // 직접 지정 탭에서 여유 일수 1일로 저장 → 자동으로 돌아가면 늘 다시 계산해 근거가 설정(1일)을 따른다
        withAutoRefresh(() -> {
            putSetting("{\"mode\":\"MANUAL\",\"bufferDays\":1,\"manualReorderPoint\":5000}").andExpect(status().isOk());
            putSetting("{\"mode\":\"AUTO\",\"bufferDays\":1}").andExpect(status().isOk());
        });

        Map<String, Object> after = JsonPath.read((String) row().get("basis"), "$");
        assertThat(after).containsEntry("protectionDays", 3).containsEntry("bufferDays", 1);
    }

    @Test
    void 판매_기록이_없는_품목은_하루_예상_사용량을_넣으면_바로_기준이_생긴다() throws Exception {
        // 신메뉴 라떼가 우유를 쓴다 + 배송 2일 거래처. 판매 기록이 없어 지금은 기준 산정 전
        Long supplierId = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(storeId, "○○유통", PurchaseOrderChannel.MANUAL, null, 2)).getId();
        jdbc.update("update item set default_supplier_id = ? where item_id = ?", supplierId, milkId);
        Long latte = menuRepository.save(Menu.create(storeId, "라떼", "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
        jdbc.update("INSERT INTO recipe_item (store_id, menu_id, item_id, quantity, applies_to, source, valid_from) VALUES (?, ?, ?, 200, ?, 'OWNER', ?)",
                storeId, latte, milkId, RecipeAppliesTo.ALL.name(), Timestamp.from(Instant.parse("2025-01-01T00:00:00Z")));
        callAs(memberId, get(url)).andExpect(jsonPath("$.expectedDailyUse").value(nullValue()));

        withAutoRefresh(() -> putSetting("{\"mode\":\"AUTO\",\"bufferDays\":1,\"expectedDailyUse\":6000}").andExpect(status().isOk())
                .andExpect(jsonPath("$.expectedDailyUse").value(6000)));

        // 6,000ml × 보호 기간 3일 × 1.5 = 27,000
        assertThat((BigDecimal) row().get("reorder_point")).isEqualByComparingTo("27000");
        assertThat((Map<String, Object>) JsonPath.read((String) row().get("basis"), "$")).containsEntry("method", "OWNER_ESTIMATE");
        callAs(memberId, get(url)).andExpect(jsonPath("$.expectedDailyUse").value(6000))
                .andExpect(jsonPath("$.policy.method").value("OWNER_ESTIMATE"))
                .andExpect(jsonPath("$.policy.expectedDailyUse").value(6000));

        // 직접 지정 중에 예상 사용량을 2,000 으로 바꿔 저장 → 같은 값으로 자동에 돌아오면 새 값으로 다시 계산한다
        withAutoRefresh(() -> {
            putSetting("{\"mode\":\"MANUAL\",\"bufferDays\":1,\"manualReorderPoint\":5000,\"expectedDailyUse\":2000}").andExpect(status().isOk());
            putSetting("{\"mode\":\"AUTO\",\"bufferDays\":1,\"expectedDailyUse\":2000}").andExpect(status().isOk());
        });
        // 2,000ml × 3일 × 1.5 = 9,000 (옛 6,000 근거의 27,000 이 아니다)
        assertThat((BigDecimal) row().get("reorder_point")).isEqualByComparingTo("9000");

        // 비우면 다시 기준 산정 전
        withAutoRefresh(() -> putSetting("{\"mode\":\"AUTO\",\"bufferDays\":1,\"expectedDailyUse\":null}").andExpect(status().isOk()));
        assertThat(row().get("reorder_point")).isNull();
        assertThat((String) row().get("basis")).contains("NOT_ENOUGH_HISTORY");
    }

    @Test
    void 잘못된_값은_400() throws Exception {
        putSetting("{\"mode\":\"AUTO\",\"bufferDays\":1,\"expectedDailyUse\":0}").andExpect(status().isBadRequest());
        putSetting("{\"mode\":\"AUTO\",\"bufferDays\":1,\"expectedDailyUse\":-5}").andExpect(status().isBadRequest());
        putSetting("{\"mode\":\"AUTO\",\"bufferDays\":8}").andExpect(status().isBadRequest());
        putSetting("{\"mode\":\"AUTO\",\"bufferDays\":-1}").andExpect(status().isBadRequest());
        putSetting("{\"mode\":\"MANUAL\",\"bufferDays\":1}").andExpect(status().isBadRequest());
        putSetting("{\"mode\":\"MANUAL\",\"bufferDays\":1,\"manualReorderPoint\":-1}").andExpect(status().isBadRequest());
        putSetting("{\"mode\":\"AUTO\",\"bufferDays\":1,\"manualReorderPoint\":100}").andExpect(status().isBadRequest());
        putSetting("{\"bufferDays\":1}").andExpect(status().isBadRequest());
        assertThat(row().get("reorder_mode")).isEqualTo("AUTO");
    }

    @Test
    void 다른_매장은_403_없는_품목은_404() throws Exception {
        Long other = newMember();
        newStore(other, 2);
        callAs(other, get(url)).andExpect(status().isForbidden());
        callAs(other, put(url).contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"AUTO\",\"bufferDays\":2}"))
                .andExpect(status().isForbidden());

        callAs(memberId, get("/api/stores/" + storeId + "/inventory-items/999999999/reorder-setting")).andExpect(status().isNotFound());
    }

    @Test
    void 사용_중지_품목을_다시_사용하면_커밋_뒤_기준을_다시_계산한다() throws Exception {
        // 라떼가 우유를 쓴다 + 배송 2일 거래처 + 하루 예상 사용량 6,000ml → 6,000 × 3일 × 1.5 = 27,000
        Long supplierId = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(storeId, "○○유통", PurchaseOrderChannel.MANUAL, null, 2)).getId();
        jdbc.update("update item set default_supplier_id = ? where item_id = ?", supplierId, milkId);
        Long latte = menuRepository.save(Menu.create(storeId, "라떼", "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
        jdbc.update("INSERT INTO recipe_item (store_id, menu_id, item_id, quantity, applies_to, source, valid_from) VALUES (?, ?, ?, 200, ?, 'OWNER', ?)",
                storeId, latte, milkId, RecipeAppliesTo.ALL.name(), Timestamp.from(Instant.parse("2025-01-01T00:00:00Z")));
        withAutoRefresh(() -> putSetting("{\"mode\":\"AUTO\",\"bufferDays\":1,\"expectedDailyUse\":6000}").andExpect(status().isOk()));
        assertThat((BigDecimal) row().get("reorder_point")).isEqualByComparingTo("27000");

        // 사용 중지한 동안 하루 예상 사용량이 2,000 으로 바뀌어도 중지 품목은 다시 계산하지 않아 27,000 그대로다
        String itemUrl = "/api/stores/" + storeId + "/inventory-items/" + milkId;
        callAs(memberId, patch(itemUrl + "/deactivate")).andExpect(status().isNoContent());
        jdbc.update("update item set expected_daily_use = 2000 where item_id = ?", milkId);
        assertThat((BigDecimal) row().get("reorder_point")).isEqualByComparingTo("27000");

        // 다시 사용 → 커밋 뒤 바로 지금 값으로 계산한다: 2,000 × 3일 × 1.5 = 9,000 (매일 회차까지 옛 27,000 으로 판정하지 않는다)
        withAutoRefresh(() -> callAs(memberId, patch(itemUrl + "/reactivate")).andExpect(status().isNoContent()));
        assertThat((BigDecimal) row().get("reorder_point")).isEqualByComparingTo("9000");
    }

    @Test
    void 사용_중지_품목은_조회만_되고_저장은_409() throws Exception {
        InventoryItem item = inventoryItemRepository.findById(milkId).orElseThrow();
        item.deactivate();
        inventoryItemRepository.saveAndFlush(item);

        callAs(memberId, get(url)).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
        putSetting("{\"mode\":\"MANUAL\",\"bufferDays\":1,\"manualReorderPoint\":5000}").andExpect(status().isConflict());
        assertThat(row().get("reorder_mode")).isEqualTo("AUTO");
    }

    @Test
    void 주문_주기를_저장하고_보내지_않으면_그대로_둔다() throws Exception {
        callAs(memberId, get(url)).andExpect(jsonPath("$.orderCycleDays").value(7));

        putSetting("{\"mode\":\"AUTO\",\"bufferDays\":1,\"orderCycleDays\":2}").andExpect(status().isOk())
                .andExpect(jsonPath("$.orderCycleDays").value(2));
        assertThat(jdbc.queryForObject("select order_cycle_days from item where item_id = ?", Integer.class, milkId)).isEqualTo(2);

        // 이 칸을 모르는 예전 화면이 보내도 주문 주기는 그대로 · 직접 지정 중에도 저장한다
        putSetting("{\"mode\":\"MANUAL\",\"bufferDays\":1,\"manualReorderPoint\":5000}").andExpect(status().isOk())
                .andExpect(jsonPath("$.orderCycleDays").value(2));
        putSetting("{\"mode\":\"MANUAL\",\"bufferDays\":1,\"manualReorderPoint\":5000,\"orderCycleDays\":3}").andExpect(status().isOk())
                .andExpect(jsonPath("$.orderCycleDays").value(3));

        putSetting("{\"mode\":\"AUTO\",\"bufferDays\":1,\"orderCycleDays\":0}").andExpect(status().isBadRequest());
        putSetting("{\"mode\":\"AUTO\",\"bufferDays\":1,\"orderCycleDays\":8}").andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("select order_cycle_days from item where item_id = ?", Integer.class, milkId)).isEqualTo(3);
    }

    // ---- 준비 도우미 ----

    private interface Call {
        void run() throws Exception;
    }

    /** 자동 산정을 켜고 돌린다 (테스트 설정 app.inventory.policy-job-enabled=false 라 서비스가 읽어 둔 값만 잠시 바꾼다) */
    private void withAutoRefresh(Call body) throws Exception {
        InventoryPolicyService target = AopTestUtils.getUltimateTargetObject(inventoryPolicyService);
        ReflectionTestUtils.setField(target, "autoRefresh", true);
        try {
            body.run();
        } finally {
            ReflectionTestUtils.setField(target, "autoRefresh", false);
        }
    }

    private Long newMember() {
        return memberRepository.save(
                Member.create("r" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner, int seq) {
        return storeRepository.save(Store.create(owner, "%09d%d".formatted(owner, seq), "기준설정카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    private ResultActions callAs(Long member, MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(member)))));
    }

    private ResultActions putSetting(String body) throws Exception {
        return callAs(memberId, put(url).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private Map<String, Object> row() {
        return jdbc.queryForMap("select reorder_mode, reorder_buffer_days, manual_reorder_point, reorder_point, policy_basis::text as basis "
                + "from item where item_id = ?", milkId);
    }

    /** 재고 현황 목록의 우유 줄 */
    private Map<String, Object> stock() throws Exception {
        String json = callAs(memberId, get("/api/stores/" + storeId + "/inventory-items/stocks").param("size", "50"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> rows = JsonPath.read(json, "$.content[?(@.itemId == " + milkId + ")]");
        return rows.getFirst();
    }
}
