package com.nansogong;

import com.jayway.jsonpath.JsonPath;
import com.nansogong.dto.InventoryItemCreateRequest;
import com.nansogong.dto.InventoryPurchaseSettingRequest;
import com.nansogong.dto.InventoryStockCountRequest;
import com.nansogong.dto.RecipeSaveRequest;
import com.nansogong.dto.PurchaseSupplierUpdateRequest;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.ItemType;
import com.nansogong.model.InventoryReorderMode;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.model.PurchaseOrder;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseOrderItem;
import com.nansogong.model.PurchaseReceiptItem;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.Store;
import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionUrgency;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.PurchaseOrderItemRepository;
import com.nansogong.repository.PurchaseOrderRepository;
import com.nansogong.repository.PurchaseReceiptItemRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.repository.SuggestionRepository;
import com.nansogong.service.InventoryItemService;
import com.nansogong.service.InventoryPolicyService;
import com.nansogong.service.PurchaseSupplierService;
import com.nansogong.service.RecipeService;
import com.nansogong.service.InventoryStockAlertService;
import com.nansogong.service.InventoryStockService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 재고 운영 기준 매일 산정 흐름 (#118 2단계 · #327): 레시피 · 예측 · 배송 기간 · 과거 장부 → 산정 → 재고 현황 상태 · 소진 예상일 · 근거 → 부족 알림.
 * 실제 DB(Testcontainers)에서 산정 작업이 하는 그대로(매장 단위 커밋) InventoryPolicyService.refresh 를 부른다.
 *
 * 라떼 1잔 = 우유 200ml · 생크림 50ml · 원두 18g, 지금 예측 하루 40잔 (상한 50잔), 14일 치. ○○유통 배송 2일, 여유 1일 → 보호 기간 3일.
 * 과거 30일: 날마다 라떼 40잔이 팔렸고(장부), 그날 새벽 예측은 37잔이었다 → 기간마다 3잔 × 3일 만큼 예측보다 더 팔렸다.
 *   우유  발주 검토 기준 = 3일 예상 소모 24,000 + 오차 95% 분위수 1,800 (= 3잔 × 200 × 3일) = 25,800 (예측 오차 표본 28개)
 *         목표 9일 치 72,000 + 3 × 2,000 = 78,000 (목표 확보 수량은 따로 계산)
 *         추정 16,000 → 부족. 오늘 남은 몫(남은 시간 비율 × 8,000) → 내일 8,000 → 모레 0 이하 (오늘 + 2일) → 알림은 긴급
 *   생크림 6,000 + 450 = 6,450. 추정 50,000 → 여유
 * 배송 기간을 모르는 품목은 기본 1일로 계산한다: 원두(주 거래처 없음) · 시럽(거래처에 배송 기간 없음 · 입고 기록 없음)
 * 기준을 정하지 못하는 품목: 컵(쓰는 메뉴 없음) · 케이크(예측도 과거 장부도 없음)
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class InventoryPolicyFlowTest {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final String VERSION = "demo-seasonal-v1";   // app.forecast.model-version (application.yml)

    @Autowired WebApplicationContext context;
    @Autowired InventoryPolicyService inventoryPolicyService;
    @Autowired InventoryStockService inventoryStockService;
    @Autowired InventoryStockAlertService inventoryStockAlertService;
    @Autowired InventoryItemService inventoryItemService;
    @Autowired RecipeService recipeService;
    @Autowired PurchaseSupplierService purchaseSupplierService;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired SuggestionRepository suggestionRepository;
    @Autowired PurchaseOrderRepository purchaseOrderRepository;
    @Autowired PurchaseOrderItemRepository purchaseOrderItemRepository;
    @Autowired PurchaseReceiptItemRepository purchaseReceiptItemRepository;
    @Autowired PosMenuMappingRepository posMenuMappingRepository;
    @Autowired JdbcTemplate jdbc;

    MockMvc mockMvc;
    Long memberId, storeId;
    Long milk, cream, bean, cup, syrup, cake;
    Long latte, cakeMenu;
    LocalDate today;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        today = LocalDate.now(KST);
        memberId = newMember();
        storeId = newStore(memberId);

        Long fast = supplier(storeId, "○○유통", 2);
        Long unknown = supplier(storeId, "배송모름상회", null);
        milk = item(storeId, "우유", ItemUnit.ML, fast);
        cream = item(storeId, "생크림", ItemUnit.ML, fast);
        bean = item(storeId, "원두", ItemUnit.G, null);
        cup = item(storeId, "컵", ItemUnit.EA, fast);
        syrup = item(storeId, "시럽", ItemUnit.ML, unknown);
        cake = item(storeId, "케이크", ItemUnit.EA, fast);

        Long latte = menu(storeId, "라떼");
        Long syrupLatte = menu(storeId, "바닐라라떼");
        Long cakeMenu = menu(storeId, "케이크");
        recipe(latte, milk, "200");
        recipe(latte, cream, "50");
        recipe(latte, bean, "18");
        recipe(syrupLatte, syrup, "10");
        recipe(cakeMenu, cake, "1");
        forecast(latte, 14, "40", "50");
        forecast(syrupLatte, 14, "10", "12");
        // 케이크 메뉴는 예측이 없다
        this.latte = latte;
        this.cakeMenu = cakeMenu;

        // 과거 30일: 실제 판매(장부) · 그날 새벽 예측
        pastRuns(latte, "37", "45");
        pastRuns(syrupLatte, "9", "11");
        pastSales(milk, "8000");
        pastSales(cream, "2000");
        pastSales(bean, "720");
        pastSales(syrup, "100");

        initial(milk, "16000");
        initial(cream, "50000");
        initial(bean, "5000");
        initial(cup, "300");
        initial(syrup, "1000");
        initial(cake, "10");
    }

    @Test
    void 레시피_예측_배송_기간으로_기준을_정하고_재고_현황이_부족과_여유를_나눈다() throws Exception {
        InventoryPolicyService.RefreshResult result = inventoryPolicyService.refresh(storeId);
        assertThat(result.calculated()).isEqualTo(4);       // 우유 · 생크림 · 원두 · 시럽
        assertThat(result.notCalculated()).isEqualTo(2);

        Map<Long, Map<String, Object>> rows = stocks();
        // 우유: 부족, 소진 예상 오늘 + 2일, 근거
        Map<String, Object> milkRow = rows.get(milk);
        assertThat(milkRow).containsEntry("status", "SHORTAGE").containsEntry("expectedDepletionDate", today.plusDays(2).toString());
        assertThat(num(milkRow, "reorderPoint")).isEqualByComparingTo("25800");
        // 목표: 계산값 9일 치 78,000 < 하한 검토 기준 25,800 + 7일 치 56,000 = 81,800 → 하한으로 올린다
        assertThat(num(milkRow, "targetQty")).isEqualByComparingTo("81800");
        assertThat(num(basis(milk), "targetRaisedFrom")).isEqualByComparingTo("78000");
        Map<String, Object> policy = map(milkRow, "policy");
        assertThat(policy).containsEntry("reason", null).containsEntry("leadTimeDays", 2).containsEntry("reviewDays", 7)
                .containsEntry("forecastFrom", today.toString())
                .containsEntry("forecastModelVersion", VERSION).containsEntry("menusWithoutForecast", List.of());
        assertThat(num(policy, "safetyStockTargetDays")).isEqualByComparingTo("6000");
        Map<String, Object> basis = basis(milk);
        assertThat(basis).containsEntry("method", "FORECAST_ERROR").containsEntry("protectionDays", 3).containsEntry("bufferDays", 1)
                .containsEntry("sampleCount", 28).containsEntry("sampleFrom", today.minusDays(30).toString())
                .containsEntry("sampleTo", today.minusDays(3).toString()).containsEntry("usageScope", "ORDER_TYPE_MIX")
                .containsEntry("errorInSample", true).containsEntry("leadTimeSource", "MANUAL")
                .doesNotContainKeys("reorderExtraDays", "expectedUseReorderDays", "safetyStockReorderDays", "reorderPoint");
        assertThat(num(basis, "autoReorderPoint")).isEqualByComparingTo("25800");
        assertThat(num(basis, "expectedUse")).isEqualByComparingTo("24000");
        assertThat(num(basis, "errorP95")).isEqualByComparingTo("1800");
        assertThat(policy.get("forecastDataAsOf")).isNotNull();
        assertThat(policy.get("calculatedAt")).isNotNull();

        // 생크림: 여유, 14일 안에 떨어지지 않는다 (하루 2,000 × 14 = 28,000 < 50,000)
        Map<String, Object> creamRow = rows.get(cream);
        assertThat(creamRow).containsEntry("status", "ENOUGH").containsEntry("expectedDepletionDate", null);
        assertThat(num(creamRow, "reorderPoint")).isEqualByComparingTo("6450");

        // 기준을 정하지 못한 품목: 비우고 사유. 0 으로 두지 않아 부족 여부를 판단하지 않는다
        // 배송 기간을 모르면 기본 1일로 계산하고 근거에 "가정"(DEFAULT)이라고 남긴다
        assertThat(rows.get(bean).get("reorderPoint")).isNotNull();
        assertThat(basis(bean)).containsEntry("leadTimeDays", 1).containsEntry("leadTimeSource", "DEFAULT").containsEntry("protectionDays", 2)
                .doesNotContainKey("reason");
        assertThat(basis(syrup)).containsEntry("leadTimeDays", 1).containsEntry("leadTimeSource", "DEFAULT").doesNotContainKey("reason");
        assertThat(map(rows.get(cup), "policy")).containsEntry("reason", "NO_USAGE");
        assertThat(rows.get(cake)).containsEntry("status", "NO_THRESHOLD").containsEntry("reorderPoint", null);
        assertThat(map(rows.get(cake), "policy")).containsEntry("reason", "NOT_ENOUGH_HISTORY");
        assertThat(basis(cake)).containsEntry("missingMenus", List.of(cakeMenu.intValue())).containsEntry("sampleCount", 0);
    }

    @Test
    void 주문_주기를_줄이면_목표가_배송_더하기_주문_주기_일_치가_된다() throws Exception {
        // 우유를 2일마다 주문: 계산값 (배송 2 + 2)일 치 32,000 + √4 × 2,000 = 36,000 < 하한 검토 기준 25,800 + 2일 치 16,000 = 41,800
        // (주문 주기 7일이면 81,800). 검토 기준은 그대로
        jdbc.update("UPDATE item SET order_cycle_days = 2 WHERE item_id = ?", milk);
        inventoryPolicyService.refresh(storeId);

        Map<String, Object> milkRow = stocks().get(milk);
        assertThat(num(milkRow, "targetQty")).isEqualByComparingTo("41800");
        assertThat(num(milkRow, "reorderPoint")).isEqualByComparingTo("25800");
        assertThat(map(milkRow, "policy")).containsEntry("reviewDays", 2);
        assertThat(num(stocks().get(cream), "targetQty")).isNotNull();   // 다른 품목은 기본 7일 그대로
        assertThat(map(stocks().get(cream), "policy")).containsEntry("reviewDays", 7);
    }

    @Test
    void 추정_재고가_기준과_같으면_부족이다() throws Exception {
        inventoryPolicyService.refresh(storeId);
        inventoryStockService.recordCount(memberId, storeId, milk,
                new InventoryStockCountRequest(new BigDecimal("25800.001"), OffsetDateTime.now().minusMinutes(20), null));
        assertThat(stocks().get(milk)).containsEntry("status", "ENOUGH");

        inventoryStockService.recordCount(memberId, storeId, milk,
                new InventoryStockCountRequest(new BigDecimal("25800"), OffsetDateTime.now().minusMinutes(10), null));
        assertThat(stocks().get(milk)).containsEntry("status", "SHORTAGE");
    }

    @Test
    void 쓰는_메뉴_하나라도_지금_예측이_없으면_예측_오차로_확정하지_않는다() {
        Long newMenu = menu(storeId, "우유푸딩");
        recipe(newMenu, milk, "100");   // 예측이 없는 메뉴가 우유를 쓴다

        inventoryPolicyService.refresh(storeId);

        Map<String, Object> basis = basis(milk);
        assertThat(basis).containsEntry("method", "ACTUAL_USAGE").containsEntry("missingMenus", List.of(newMenu.intValue()))
                .doesNotContainKey("expectedUse");
        // 과거 3일 실제 소모 24,000 (날마다 같다) → 95% 분위수 24,000
        assertThat((BigDecimal) policyRow(milk).get("reorder_point")).isEqualByComparingTo("24000");
    }

    @Test
    void 예측_없는_신메뉴는_사장님_하루_예상_판매량으로_그_몫만_채운다() {
        Long chestnut = menu(storeId, "밤라떼");
        recipe(chestnut, milk, "100");
        jdbc.update("update menu set expected_daily_sales = 15 where menu_id = ?", chestnut);

        inventoryPolicyService.refresh(storeId);

        // 3일 예상 소모 = 라떼 예측 24,000 + 밤라떼 15잔 × 100ml × 3일 × 1.5 = 30,750. 오차 1,800 → 32,550
        Map<String, Object> basis = basis(milk);
        assertThat(basis).containsEntry("method", "FORECAST_ERROR").containsEntry("sampleCount", 28).doesNotContainKey("missingMenus");
        assertThat(num(basis, "expectedUse")).isEqualByComparingTo("30750");
        assertThat((BigDecimal) policyRow(milk).get("reorder_point")).isEqualByComparingTo("32550");
        assertThat(basis.get("filledMenus")).isEqualTo(List.of(Map.of("menuId", chestnut.intValue(), "dailyQty", 15, "source", "OWNER")));

        // 목표도 같은 몫으로 채운다: 9일 = 라떼 72,000 + 밤라떼 15잔 × 1.5 × 100ml × 9일 20,250 + 여유 6,000 = 98,250
        //   → 하한 = 검토 기준 32,550 + 92,250 ÷ 9 × 7 = 104,300 으로 올린다
        assertThat((BigDecimal) policyRow(milk).get("target_qty")).isEqualByComparingTo("104300");
        assertThat(num(basis, "targetRaisedFrom")).isEqualByComparingTo("98250");
        assertThat(basis).containsEntry("targetFilledMenus", List.of(chestnut.intValue())).doesNotContainKey("menusWithoutForecast");
    }

    @Test
    void 목표_기간_밖만_예측이_빈_메뉴는_채운_메뉴로_남기지_않는다() {
        // 04:00 예측 실패처럼 14일째만 빈다: 라떼는 채울 값이 있지만 목표 9일(배송 2 + 주문 주기 7)은 실제 예측으로 구한다
        jdbc.update("DELETE FROM demand_forecast WHERE menu_id = ? AND target_date = ?", latte, today.plusDays(13));
        jdbc.update("update menu set expected_daily_sales = 30 where menu_id = ?", latte);

        inventoryPolicyService.refresh(storeId);

        assertThat(basis(milk)).doesNotContainKey("targetFilledMenus");
        assertThat((BigDecimal) policyRow(milk).get("target_qty")).isEqualByComparingTo("81800");   // 실제 예측만 쓴 목표 그대로
    }

    @Test
    void 예측이_전혀_없는_새_품목도_하루_예상_판매량으로_목표를_정한다() {
        // 새 품목을 새 메뉴만 쓴다: 예측 · 판매 기록이 하나도 없고 사장님이 넣은 하루 예상 값만 있다
        Long paste = item(storeId, "밤페이스트", ItemUnit.G, supplier(storeId, "밤유통", 2));
        Long chestnut = menu(storeId, "밤라떼");
        recipe(chestnut, paste, "30");
        jdbc.update("update menu set expected_daily_sales = 10 where menu_id = ?", chestnut);
        jdbc.update("update item set expected_daily_use = 300 where item_id = ?", paste);   // 판매 기록 0일: 검토 기준은 이 값으로 정한다

        inventoryPolicyService.refresh(storeId);

        Map<String, Object> row = policyRow(paste);
        assertThat(row.get("reorder_point")).isNotNull();
        // 9일 예상 소모 = 10잔 × 1.5 × 30g × 9일 = 4,050 (여유 재고 몫은 배수에 들어 있다) → 하한(검토 기준 + 7일 치 3,150)과 큰 쪽
        BigDecimal floor = ((BigDecimal) row.get("reorder_point")).add(new BigDecimal("3150"));
        assertThat((BigDecimal) row.get("target_qty")).isEqualByComparingTo(floor.max(new BigDecimal("4050")));
        assertThat(basis(paste)).containsEntry("targetFilledMenus", List.of(chestnut.intValue())).doesNotContainKey("targetReason");
        assertThat((List<?>) basis(paste).get("dailyUse")).hasSize(14);   // 소진 예상일도 이 몫으로 구한다
    }

    @Test
    void 출시_후_팔린_신메뉴는_하루_최대_판매량으로_채우고_출시_뒤_기간은_오차_표본에서_뺀다() {
        Long chestnut = menu(storeId, "밤라떼");
        recipe(chestnut, milk, "100");
        jdbc.update("update menu set expected_daily_sales = 15 where menu_id = ?", chestnut);   // 실제 판매가 있으면 쓰지 않는다
        Long pos = pos(storeId);
        mapPos(pos, "B1", chestnut);
        posSale(pos, "B1", today.minusDays(3), 4);
        posSale(pos, "B1", today.minusDays(2), 6);

        inventoryPolicyService.refresh(storeId);

        // 출시(오늘 − 3) 뒤에 끝나는 기간 3개는 오차 표본에서 빠진다 → 예측 표본 25개 < 28 → 과거 실제 소모로
        // 과거 실제 3일 소모 24,000 + 과거에 없던 밤라떼 몫 6잔 × 100ml × 3일 × 1.5 = 2,700 → 26,700
        Map<String, Object> basis = basis(milk);
        assertThat(basis).containsEntry("method", "ACTUAL_USAGE");
        assertThat(num(basis, "newMenuUse")).isEqualByComparingTo("2700");
        assertThat((BigDecimal) policyRow(milk).get("reorder_point")).isEqualByComparingTo("26700");
        assertThat(basis.get("filledMenus")).isEqualTo(List.of(
                Map.of("menuId", chestnut.intValue(), "dailyQty", 6, "source", "SALES", "firstSaleDay", today.minusDays(3).toString())));
    }

    @Test
    void 목표_확보_수량을_못_구해도_부족_기준은_따로_정한다() {
        // 지금 예측이 5일 치뿐: 목표(배송 2 + 검토 7 = 9일)는 못 구하고, 부족 기준(3일)은 구한다
        jdbc.update("DELETE FROM demand_forecast WHERE menu_id = ? AND target_date >= ?", latte, today.plusDays(5));

        inventoryPolicyService.refresh(storeId);

        Map<String, Object> row = policyRow(milk);
        assertThat(row.get("target_qty")).isNull();
        assertThat((BigDecimal) row.get("reorder_point")).isEqualByComparingTo("25800");
        assertThat(basis(milk)).containsEntry("targetReason", "FORECAST_TOO_SHORT").doesNotContainKey("reason");
    }

    @Test
    void 직접_지정한_기준은_다시_계산해도_그대로다() {
        InventoryItem manual = inventoryItemRepository.findById(cup).orElseThrow();   // 쓰는 메뉴가 없어 자동 기준을 못 정한다
        manual.changeReorderSetting(InventoryReorderMode.MANUAL, 1, new BigDecimal("5000"));
        inventoryItemRepository.saveAndFlush(manual);

        inventoryPolicyService.refresh(storeId);

        assertThat((BigDecimal) policyRow(cup).get("reorder_point")).isEqualByComparingTo("5000");
        assertThat(basis(cup)).containsEntry("reason", "NO_USAGE");
    }

    @Test
    void 두_번_돌려도_같은_기준이고_다른_매장_품목은_그대로다() {
        Long otherMember = newMember();
        Long otherStore = newStore(otherMember);
        Long otherMilk = item(otherStore, "옆 가게 우유", ItemUnit.ML, supplier(otherStore, "옆유통", 1));
        InventoryItem preset = inventoryItemRepository.findById(otherMilk).orElseThrow();
        preset.applyPolicy(new BigDecimal("1000"), new BigDecimal("5000"), Map.of("method", "preset"));
        inventoryItemRepository.saveAndFlush(preset);

        Instant first = Instant.now();
        inventoryPolicyService.refresh(storeId, first);
        Map<String, Object> once = policyRow(milk);
        inventoryPolicyService.refresh(storeId, first.plus(1, ChronoUnit.MINUTES));
        Map<String, Object> twice = policyRow(milk);

        assertThat((BigDecimal) twice.get("reorder_point")).isEqualByComparingTo((BigDecimal) once.get("reorder_point"));
        assertThat((BigDecimal) twice.get("target_qty")).isEqualByComparingTo((BigDecimal) once.get("target_qty"));
        assertThat((String) twice.get("basis")).isNotEqualTo(once.get("basis"));   // 산정 시각만 다르다

        Map<String, Object> other = policyRow(otherMilk);
        assertThat((BigDecimal) other.get("reorder_point")).isEqualByComparingTo("1000");
        assertThat((String) other.get("basis")).contains("preset");
    }

    @Test
    void 사용_중지_품목은_건드리지_않는다() {
        InventoryItem stopped = inventoryItemRepository.findById(milk).orElseThrow();
        stopped.applyPolicy(new BigDecimal("1"), new BigDecimal("2"), Map.of("method", "before"));
        stopped.deactivate();
        inventoryItemRepository.saveAndFlush(stopped);

        inventoryPolicyService.refresh(storeId);

        assertThat((BigDecimal) policyRow(milk).get("reorder_point")).isEqualByComparingTo("1");
    }

    @Test
    void 산정한_기준으로_부족_알림이_소진_예상일과_함께_긴급으로_생긴다() {
        inventoryPolicyService.refresh(storeId);

        inventoryStockAlertService.refresh(storeId);

        List<Suggestion> milkAlerts = alerts(milk);
        assertThat(milkAlerts).hasSize(1);
        Suggestion alert = milkAlerts.get(0);
        // 재고는 남아 있지만(16,000ml) 오늘 주문해도 배송 2일 안에 떨어진다 → 긴급, 제목은 '부족'
        assertThat(alert.getUrgency()).isEqualTo(SuggestionUrgency.URGENT);
        assertThat(alert.getTitle()).isEqualTo("우유 재고 부족");
        assertThat(alert.getSummary()).endsWith("%d월 %d일 소진 예상".formatted(today.plusDays(2).getMonthValue(), today.plusDays(2).getDayOfMonth()));
        assertThat(alert.getPayload()).containsEntry("expectedDepletionDate", today.plusDays(2).toString()).containsEntry("leadTimeDays", 2);
        assertThat(alert.getEvidence()).containsKey("policyBasis");
        @SuppressWarnings("unchecked")
        Map<String, Object> basis = (Map<String, Object>) alert.getEvidence().get("policyBasis");
        assertThat(basis).containsEntry("leadTimeDays", 2).containsEntry("forecastModelVersion", VERSION).containsKey("forecastDataAsOf");
        // 여유 · 기준 없는 품목은 알림이 없다
        assertThat(alerts(cream)).isEmpty();
        assertThat(alerts(bean)).isEmpty();
    }

    @Test
    void 기준이_없는_품목만_다시_계산하고_같은_사유면_근거를_그대로_둔다() {
        inventoryPolicyService.refresh(storeId);
        Map<String, Object> milkBefore = policyRow(milk);
        Map<String, Object> cupBefore = policyRow(cup);
        assertThat(policyRow(cake).get("reorder_point")).isNull();   // 판매 기록 없음

        // 하루 예상 사용량이 채워졌다 (10분 회차가 잡는다)
        jdbc.update("update item set expected_daily_use = 2 where item_id = ?", cake);

        // 자동 산정이 꺼져 있으면(테스트 설정) 10분 회차도 계산하지 않는다
        assertThat(inventoryPolicyService.refreshUncalculated(storeId)).isEqualTo(new InventoryPolicyService.RefreshResult(0, 0));
        assertThat(policyRow(cake).get("reorder_point")).isNull();

        withAutoRefresh(() -> inventoryPolicyService.refreshUncalculated(storeId));

        // 2개 × 보호 기간 3일 × 1.5 = 9
        assertThat((BigDecimal) policyRow(cake).get("reorder_point")).isEqualByComparingTo("9");
        assertThat(basis(cake)).containsEntry("method", "OWNER_ESTIMATE");
        assertThat(policyRow(milk).get("basis")).isEqualTo(milkBefore.get("basis"));   // 기준 있는 품목은 매일 회차까지 그대로
        assertThat(policyRow(cup).get("basis")).isEqualTo(cupBefore.get("basis"));     // 같은 사유(NO_USAGE)면 산정 시각도 그대로
    }

    @Test
    void 품목_등록_주_거래처_배송_기간을_저장하면_커밋_뒤_바로_다시_계산한다() {
        withAutoRefresh(() -> {
            Long fast = inventoryItemRepository.findById(milk).orElseThrow().getDefaultSupplierId();
            Long unknown = inventoryItemRepository.findById(syrup).orElseThrow().getDefaultSupplierId();

            // 새 품목 등록 → 그 매장 전체를 바로 계산 (새 품목은 쓰는 레시피가 없어 사유가 남는다)
            Long lemon = inventoryItemService.create(memberId, storeId,
                    new InventoryItemCreateRequest("레몬청", ItemType.INGREDIENT, null, ItemUnit.ML, null, null, null)).id();
            assertThat((String) policyRow(lemon).get("basis")).contains("NO_USAGE");
            assertThat(policyRow(milk).get("reorder_point")).isNotNull();
            assertThat(basis(bean)).containsEntry("leadTimeSource", "DEFAULT").containsEntry("leadTimeDays", 1);

            // 주 거래처 지정 → 원두는 그 거래처 배송 기간(2일)으로 다시 계산
            inventoryItemService.updatePurchaseSetting(memberId, storeId, bean, new InventoryPurchaseSettingRequest(fast, null));
            assertThat(basis(bean)).containsEntry("leadTimeSource", "MANUAL").containsEntry("leadTimeDays", 2);

            // 거래처 배송 기간 입력 → 시럽은 기본 1일 대신 넣은 3일
            purchaseSupplierService.update(memberId, storeId, unknown,
                    new PurchaseSupplierUpdateRequest("배송모름상회", PurchaseOrderChannel.MANUAL, null, 3, null));
            assertThat(basis(syrup)).containsEntry("leadTimeSource", "MANUAL").containsEntry("leadTimeDays", 3);
        });
    }

    @Test
    void 메뉴_레시피를_저장하면_커밋_뒤_바로_다시_계산한다() {
        inventoryPolicyService.refresh(storeId);
        assertThat(basis(cup)).containsEntry("reason", "NO_USAGE");
        jdbc.update("update item set expected_daily_use = 30 where item_id = ?", cup);
        Long newMenu = menu(storeId, "아이스티");

        withAutoRefresh(() -> recipeService.saveRecipe(memberId, storeId, newMenu,
                new RecipeSaveRequest(List.of(new RecipeSaveRequest.Line(cup, BigDecimal.ONE, null)))));

        // 10분 회차를 기다리지 않고 바로: 컵 30개 × 보호 기간 3일 × 1.5 = 135
        assertThat(basis(cup)).containsEntry("method", "OWNER_ESTIMATE").doesNotContainKey("reason");
        assertThat((BigDecimal) policyRow(cup).get("reorder_point")).isEqualByComparingTo("135");
    }

    @Test
    void 거래처에_배송_기간이_없으면_입고_기록으로_추정한다() {
        Long unknown = inventoryItemRepository.findById(syrup).orElseThrow().getDefaultSupplierId();
        // 배송모름상회에 주문해서 3일 뒤 받았다
        Instant orderedAt = today.minusDays(10).atTime(10, 0).atZone(KST).toInstant();
        PurchaseOrder order = purchaseOrderRepository.save(PurchaseOrder.manual(storeId, unknown, new BigDecimal("10000"), null,
                orderedAt, null, null, "TEST:" + UUID.randomUUID()));
        PurchaseOrderItem line = purchaseOrderItemRepository.save(PurchaseOrderItem.ordered(storeId, order.getId(), syrup,
                BigDecimal.ONE, new BigDecimal("1000"), new BigDecimal("10000"), "시럽 1L", null, "병"));
        Instant arrivedAt = orderedAt.plus(3, ChronoUnit.DAYS);
        purchaseReceiptItemRepository.save(PurchaseReceiptItem.confirm(line, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO,
                arrivedAt, null, arrivedAt, "TEST:" + UUID.randomUUID(), null));

        inventoryPolicyService.refresh(storeId);

        assertThat(basis(syrup)).containsEntry("leadTimeDays", 3).containsEntry("leadTimeSource", "RECEIPTS")
                .containsEntry("leadTimeOrderCount", 1).containsEntry("protectionDays", 4);
    }

    @Test
    void 판매_7일_이상_표본_28개_전이면_하루_최대_소모로_정한다() {
        Long fast = inventoryItemRepository.findById(milk).orElseThrow().getDefaultSupplierId();
        Long vanilla = item(storeId, "바닐라빈", ItemUnit.G, fast);
        Long newMenu = menu(storeId, "바닐라빈라떼");
        recipe(newMenu, vanilla, "5");
        // 10일 전부터 팔기 시작: 하루 500g, 하루만 900g
        sales(vanilla, 10, "500");
        jdbc.update("update inventory_transaction set qty_delta = -900 where item_id = ? and occurred_at = (select min(occurred_at) from inventory_transaction where item_id = ?)",
                vanilla, vanilla);

        inventoryPolicyService.refresh(storeId);

        // 하루 최대 900 × 보호 기간 3일 = 2,700
        assertThat((BigDecimal) policyRow(vanilla).get("reorder_point")).isEqualByComparingTo("2700");
        assertThat(basis(vanilla)).containsEntry("method", "EARLY_MAX_USE").containsEntry("salesDays", 10);
    }

    @Test
    void 창_전에_팔린_품목은_창_안에서_뜸했어도_처음_시작하는_품목으로_보지_않는다() {
        Long fast = inventoryItemRepository.findById(milk).orElseThrow().getDefaultSupplierId();
        Long seasonal = item(storeId, "시즌시럽", ItemUnit.ML, fast);
        Long newMenu = menu(storeId, "시즌라떼");
        recipe(newMenu, seasonal, "10");
        sales(seasonal, 10, "100");
        // 120일 전에도 팔았다 (표본 창 시작 하루 전에는 판매 없음)
        jdbc.update("""
                INSERT INTO inventory_transaction (store_id, item_id, txn_type, qty_delta, occurred_at, recorded_at, idempotency_key)
                SELECT store_id, item_id, 'SALE', -100, ?, now(), 'OLD:' || item_id FROM item WHERE item_id = ?
                """, Timestamp.from(today.minusDays(120).atTime(12, 0).atZone(KST).toInstant()), seasonal);

        inventoryPolicyService.refresh(storeId);

        // 표본은 창 시작부터 (판매 없는 날은 0) → 28개 이상이라 과거 실제 소모로 정한다
        assertThat(basis(seasonal)).containsEntry("method", "ACTUAL_USAGE").doesNotContainKey("reason");
    }

    @Test
    void 주문_유형별_판매_비율로_포장재_사용량을_산정하고_미상은_ALL만_쓴다() {
        Long lid = item(storeId, "뚜껑", ItemUnit.EA, null);
        typedRecipe(latte, cup, "1", RecipeAppliesTo.TAKEOUT_DELIVERY);
        Long syrupLatte = jdbc.queryForObject("SELECT menu_id FROM menu WHERE store_id = ? AND name = '바닐라라떼'", Long.class, storeId);
        typedRecipe(syrupLatte, lid, "1", RecipeAppliesTo.TAKEOUT_DELIVERY);
        Long integration = pos(storeId);
        LocalDate day = today.minusDays(1);
        typedSale(integration, latte, day, 20, "DINE_IN", null);
        typedSale(integration, latte, day, 20, "DINE_IN", "TAKEOUT");
        typedSale(integration, latte, day, 10, "UNKNOWN", null);
        typedSale(integration, syrupLatte, day, 2, "TAKEOUT", null);

        inventoryPolicyService.refresh(storeId);

        // 매장 전체 (매장 20 · 포장 22 · 미상 10). 라떼 포장 20/50, 바닐라라떼 2/2 로 메뉴 차이가 있어 섞는 비중 k 가 생긴다.
        // 라떼는 판매가 많아 포장 몫이 메뉴 비율(0.4)에 가깝다. 미상 10개는 포장재를 쓰지 않는다.
        assertThat(basis(cup)).containsEntry("usageScope", "ORDER_TYPE_MIX").containsEntry("orderTypeMixSource", "MENU");
        double k = num(basis(cup), "orderTypeMixWeight").doubleValue();
        // 손 계산: p = 22/52, τ² ≈ 0.1166 → 추정 k = p(1 − p)/τ² − 1 ≈ 1.09 → 하한 5
        assertThat(k).isEqualTo(5.0);   // InventoryPolicyService.MIN_MIX_WEIGHT
        assertThat(new BigDecimal(((List<?>) basis(cup).get("dailyUse")).get(0).toString()).doubleValue())
                .isCloseTo(40 * (20 + k * 22 / 52) / (50 + k), within(0.02));   // 하루 40잔 × 포장 몫
        // 바닐라라떼는 2개뿐이라 매장 전체 비율 쪽으로 크게 당겨진다 (메뉴 비율 1 → 1 보다 작다)
        assertThat(new BigDecimal(((List<?>) basis(lid).get("dailyUse")).get(0).toString()).doubleValue())
                .isCloseTo(10 * (2 + k * 22 / 52) / (2 + k), within(0.02));   // 하루 10잔 × 포장 몫
    }

    // ---- 준비 도우미 ----

    private void typedSale(Long integration, Long menuId, LocalDate day, int qty, String orderType, String lineType) {
        Instant at = day.atTime(12, 0).atZone(KST).toInstant();
        BigDecimal amount = BigDecimal.valueOf(5000L * qty);
        Long orderId = jdbc.queryForObject("""
                INSERT INTO sales_order (store_id, integration_id, external_order_id, ordered_at, business_date, total_amount,
                                         discount_amount, status, order_type, received_at, raw_payload)
                VALUES (?, ?, ?, ?, ?, ?, 0, 'COMPLETED', ?, ?, '{}'::jsonb) RETURNING sales_order_id
                """, Long.class, storeId, integration, UUID.randomUUID().toString(), Timestamp.from(at), Date.valueOf(day), amount,
                orderType, Timestamp.from(at));
        jdbc.update("""
                INSERT INTO sales_order_item (store_id, sales_order_id, line_no, pos_menu_code, menu_id, menu_name,
                                              quantity, canceled_quantity, unit_price, discount_amount, amount, order_type)
                VALUES (?, ?, 1, ?, ?, '테스트 메뉴', ?, 0, 5000, 0, ?, ?)
                """, storeId, orderId, menuId.toString(), menuId, qty, amount, lineType);
    }

    /** 자동 산정을 켜고 돌린다 (테스트 설정 app.inventory.policy-job-enabled=false 라 서비스가 읽어 둔 값만 잠시 바꾼다) */
    private void withAutoRefresh(Runnable body) {
        InventoryPolicyService target = AopTestUtils.getUltimateTargetObject(inventoryPolicyService);
        ReflectionTestUtils.setField(target, "autoRefresh", true);
        try {
            body.run();
        } finally {
            ReflectionTestUtils.setField(target, "autoRefresh", false);
        }
    }

    private Long newMember() {
        return memberRepository.save(Member.create("p" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner) {
        return storeRepository.save(Store.create(owner, "%09d7".formatted(owner), "기준카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    private Long supplier(Long store, String name, Integer leadTimeDays) {
        Long id = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.register(store, name, PurchaseOrderChannel.MANUAL, null, null)).getId();
        jdbc.update("update supplier set lead_time_days = ? where supplier_id = ?", leadTimeDays, id);
        return id;
    }

    private Long item(Long store, String name, ItemUnit unit, Long supplierId) {
        Long id = inventoryItemRepository.saveAndFlush(InventoryItem.create(store, name, ItemType.INGREDIENT, null, unit, null, null)).getId();
        jdbc.update("update item set default_supplier_id = ? where item_id = ?", supplierId, id);
        return id;
    }

    private Long menu(Long store, String name) {
        return menuRepository.save(Menu.create(store, name, "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
    }

    private void recipe(Long menuId, Long itemId, String qty) {
        jdbc.update("INSERT INTO recipe_item (store_id, menu_id, item_id, quantity, applies_to, source, valid_from) "
                        + "SELECT store_id, ?, ?, ?, ?, 'OWNER', ? FROM menu WHERE menu_id = ?",
                menuId, itemId, new BigDecimal(qty), RecipeAppliesTo.ALL.name(), Timestamp.from(Instant.parse("2025-01-01T00:00:00Z")), menuId);
    }

    private void typedRecipe(Long menuId, Long itemId, String qty, RecipeAppliesTo type) {
        jdbc.update("INSERT INTO recipe_item (store_id, menu_id, item_id, quantity, applies_to, source, valid_from) "
                        + "SELECT store_id, ?, ?, ?, ?, 'OWNER', ? FROM menu WHERE menu_id = ?",
                menuId, itemId, new BigDecimal(qty), type.name(), Timestamp.from(Instant.parse("2025-01-01T00:00:00Z")), menuId);
    }

    /** 오늘부터 days 일 같은 예측 */
    private void forecast(Long menuId, int days, String predicted, String upper) {
        Timestamp dataAsOf = Timestamp.from(Instant.now().minus(1, ChronoUnit.HOURS));
        for (int i = 0; i < days; i++) {
            jdbc.update("INSERT INTO demand_forecast (store_id, menu_id, target_date, predicted_qty, upper_qty, model_version, data_as_of) "
                            + "SELECT store_id, ?, ?, ?, ?, ?, ? FROM menu WHERE menu_id = ?",
                    menuId, today.plusDays(i), new BigDecimal(predicted), new BigDecimal(upper), VERSION, dataAsOf, menuId);
        }
    }

    /** 과거 30일(오늘 − 30 ~ 어제) 날마다 그날 새벽 04:00 실행: 그날부터 14일 같은 예측 */
    private void pastRuns(Long menuId, String predicted, String upper) {
        jdbc.update("""
                INSERT INTO demand_forecast (store_id, menu_id, target_date, predicted_qty, upper_qty, model_version, data_as_of)
                SELECT m.store_id, m.menu_id, d::date + k, ?, ?, ?, (d::date + time '04:00') AT TIME ZONE 'Asia/Seoul'
                FROM menu m, generate_series(?::date, ?::date, interval '1 day') AS d, generate_series(0, 13) AS k
                WHERE m.menu_id = ?
                """, new BigDecimal(predicted), new BigDecimal(upper), VERSION,
                Date.valueOf(today.minusDays(30)), Date.valueOf(today.minusDays(1)), menuId);
    }

    /** 과거 30일(오늘 − 30 ~ 어제) 날마다 낮 12시 판매 차감 한 줄 (관리 단위) */
    private void pastSales(Long itemId, String dailyQty) {
        jdbc.update("""
                INSERT INTO inventory_transaction (store_id, item_id, txn_type, qty_delta, occurred_at, recorded_at, idempotency_key)
                SELECT i.store_id, i.item_id, 'SALE', ?, (d::date + time '12:00') AT TIME ZONE 'Asia/Seoul', now(), 'HIST:' || d::date
                FROM item i, generate_series(?::date, ?::date, interval '1 day') AS d
                WHERE i.item_id = ?
                """, new BigDecimal(dailyQty).negate(), Date.valueOf(today.minusDays(30)), Date.valueOf(today.minusDays(1)), itemId);
    }

    /** POS 연동 (판매 수집 완료일 = 어제) */
    private Long pos(Long store) {
        return jdbc.queryForObject("""
                INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at, last_synced_at, sync_state)
                VALUES (?, 'TOSS_PLACE', 'CONNECTED', ?, 'test/ref', now() - interval '60 days', now(), jsonb_build_object('order', jsonb_build_object('completeThrough', ?::text)))
                RETURNING integration_id
                """, Long.class, store, "TP-" + UUID.randomUUID(), today.minusDays(1).toString());
    }

    private void mapPos(Long pos, String code, Long menuId) {
        PosMenuMapping mapping = PosMenuMapping.unmapped(storeId, pos, code, "", code);
        mapping.mapTo(menuId);
        posMenuMappingRepository.save(mapping);
    }

    /** POS 주문 1건 · 줄 1개 (낮 12시) */
    private void posSale(Long pos, String code, LocalDate day, int qty) {
        Instant at = day.atTime(12, 0).atZone(KST).toInstant();
        BigDecimal amount = BigDecimal.valueOf(5000L * qty);
        Long orderId = jdbc.queryForObject("""
                INSERT INTO sales_order (store_id, integration_id, external_order_id, ordered_at, business_date, total_amount,
                                         discount_amount, status, received_at, raw_payload)
                VALUES (?, ?, ?, ?, ?, ?, 0, 'COMPLETED', ?, '{}'::jsonb) RETURNING sales_order_id
                """, Long.class, storeId, pos, code + day, Timestamp.from(at), Date.valueOf(day), amount, Timestamp.from(at));
        jdbc.update("""
                INSERT INTO sales_order_item (store_id, sales_order_id, line_no, pos_menu_code, menu_name, quantity, canceled_quantity,
                                              unit_price, discount_amount, amount)
                VALUES (?, ?, 1, ?, ?, ?, 0, 5000, 0, ?)
                """, storeId, orderId, code, code, qty, amount);
    }

    /** 최근 days 일(오늘 − days ~ 어제) 날마다 낮 12시 판매 차감 한 줄 */
    private void sales(Long itemId, int days, String dailyQty) {
        jdbc.update("""
                INSERT INTO inventory_transaction (store_id, item_id, txn_type, qty_delta, occurred_at, recorded_at, idempotency_key)
                SELECT i.store_id, i.item_id, 'SALE', ?, (d::date + time '12:00') AT TIME ZONE 'Asia/Seoul', now(), 'NEW:' || i.item_id || ':' || d::date
                FROM item i, generate_series(?::date, ?::date, interval '1 day') AS d
                WHERE i.item_id = ?
                """, new BigDecimal(dailyQty).negate(), Date.valueOf(today.minusDays(days)), Date.valueOf(today.minusDays(1)), itemId);
    }

    /** 품목의 policy_basis (DB JSON 그대로) */
    private Map<String, Object> basis(Long itemId) {
        String json = jdbc.queryForObject("select policy_basis::text from item where item_id = ?", String.class, itemId);
        return JsonPath.read(json, "$");
    }

    private void initial(Long itemId, String qty) {
        inventoryStockService.setInitialStock(memberId, storeId, itemId,
                new InventoryStockCountRequest(new BigDecimal(qty), OffsetDateTime.now().minusHours(1), null));
    }

    /** 재고 현황 목록 (GET /stocks) → 품목 번호별 한 줄 */
    private Map<Long, Map<String, Object>> stocks() throws Exception {
        String json = mockMvc.perform(get("/api/stores/" + storeId + "/inventory-items/stocks").param("size", "50")
                        .with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> content = JsonPath.read(json, "$.content");
        Map<Long, Map<String, Object>> rows = new HashMap<>();
        content.forEach(row -> rows.put(((Number) row.get("itemId")).longValue(), row));
        return rows;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> row, String key) {
        return (Map<String, Object>) row.get(key);
    }

    private static BigDecimal num(Map<String, Object> row, String key) {
        return new BigDecimal(row.get(key).toString());
    }

    private Map<String, Object> policyRow(Long itemId) {
        return jdbc.queryForMap("select reorder_point, target_qty, policy_basis::text as basis from item where item_id = ?", itemId);
    }

    private List<Suggestion> alerts(Long itemId) {
        return suggestionRepository.findAll().stream()
                .filter(s -> s.getStoreId().equals(storeId) && s.getWorkflowKey().equals("STOCK_ALERT:" + itemId))
                .toList();
    }
}
