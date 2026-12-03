package com.nansogong;

import com.nansogong.dto.CouponConditionRequest;
import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryStockCount;
import com.nansogong.model.ItemCost;
import com.nansogong.model.ItemCostSource;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuSource;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.RecipeItem;
import com.nansogong.model.RecipeSource;
import com.nansogong.model.Store;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.RecipeItemRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.CouponSuggestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 쿠폰 제안 맥락 · 조건 검증 내부 API (#150). 실제 메뉴 · 레시피 · 단가 · POS 판매 · 승인 쿠폰을 넣고 계산 결과를 본다.
 * 계산식 · 코드: contracts/coupon-suggest/README.md
 */
@SpringBootTest(properties = {"app.internal.token=" + CouponSuggestFlowTest.TOKEN, "app.inventory.deduct-job-enabled=false"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CouponSuggestFlowTest {
    static final String TOKEN = "coupon-internal-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired MenuRepository menus;
    @Autowired InventoryItemRepository items;
    @Autowired ItemCostRepository costs;
    @Autowired RecipeItemRepository recipes;
    @Autowired PosMenuMappingRepository mappings;
    @Autowired AgentJobRepository jobs;
    @Autowired InventoryStockCountRepository stockCounts;
    @Autowired CouponSuggestService couponSuggestService;

    LocalDate today;
    Long memberId, storeId, posId, latteId, croffleId, americanoId, shotId, retiredId;
    Long jobId;

    @BeforeEach
    void setUp() {
        today = LocalDate.now(KST);
        memberId = members.save(Member.create("c" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "01000000000")).getId();
        storeId = stores.save(Store.create(memberId, "%09d4".formatted(memberId), "쿠폰카페", "사장", LocalDate.of(2020, 1, 1))).getId();

        latteId = menu("카페라떼", "커피", "4500");
        croffleId = menu("크로플", "디저트", "3500");
        americanoId = menu("아메리카노", "커피", "4000");
        shotId = menus.save(Menu.createOption(storeId, latteId, "샷 추가", new BigDecimal("500"), MenuSource.POS)).getId();
        retiredId = menu("단종", "커피", "5000");
        Menu retired = menus.findById(retiredId).orElseThrow();   // 테스트는 트랜잭션 밖이라 바꾼 뒤 다시 저장한다
        retired.changeSaleStatus(MenuSaleStatus.INACTIVE);
        menus.save(retired);

        // 라떼 원가 = 우유 200ml × 2.5 + 원두 18g × 25 = 950 / 크로플은 생지 단가가 없어 원가 모름 / 아메리카노 = 원두 18g × 25 = 450
        Instant from = Instant.parse("2020-01-01T00:00:00Z");
        Long milk = items.save(InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, null, null)).getId();
        Long bean = items.save(InventoryItem.create(storeId, "원두", ItemType.INGREDIENT, null, ItemUnit.G, null, null)).getId();
        Long dough = items.save(InventoryItem.create(storeId, "생지", ItemType.INGREDIENT, null, ItemUnit.EA, null, null)).getId();
        costs.save(ItemCost.create(storeId, milk, new BigDecimal("2.5"), from, ItemCostSource.MANUAL, null));
        costs.save(ItemCost.create(storeId, bean, new BigDecimal("25"), from, ItemCostSource.MANUAL, null));
        recipes.save(RecipeItem.create(storeId, latteId, milk, new BigDecimal("200"), RecipeAppliesTo.ALL, RecipeSource.OWNER, from));
        recipes.save(RecipeItem.create(storeId, latteId, bean, new BigDecimal("18"), RecipeAppliesTo.ALL, RecipeSource.OWNER, from));
        recipes.save(RecipeItem.create(storeId, croffleId, dough, new BigDecimal("1"), RecipeAppliesTo.ALL, RecipeSource.OWNER, from));
        recipes.save(RecipeItem.create(storeId, americanoId, bean, new BigDecimal("18"), RecipeAppliesTo.ALL, RecipeSource.OWNER, from));

        // POS 판매: 라떼 5 + 3(1 취소) = 7, 아메리카노 4. 29일 전 판매는 기간(어제까지 28일) 밖
        posId = jdbc.queryForObject("""
                INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at, last_synced_at)
                VALUES (?, 'TOSS_PLACE', 'CONNECTED', ?, 'test/ref', ?, ?) RETURNING integration_id
                """, Long.class, storeId, "TP-" + UUID.randomUUID(), Timestamp.from(Instant.now().minus(Duration.ofDays(60))), Timestamp.from(Instant.now()));
        map("L1", latteId);
        map("A1", americanoId);
        sale("O1", today.minusDays(3), "L1", 4500, 5, 0);
        sale("O2", today.minusDays(10), "L1", 4500, 3, 1);
        sale("O3", today.minusDays(5), "A1", 4000, 4, 0);
        sale("O4", today.minusDays(29), "L1", 4500, 9, 0);

        settings("{\"goal\":\"SLOW_HOURS\",\"monthlyBudget\":100000,\"excludedMenuIds\":[" + americanoId
                + "],\"excludedHours\":[{\"start\":\"12:00\",\"end\":\"13:00\"}],\"readjustLimit\":2}");
        jobId = job(storeId, memberId, AgentJobType.COUPON_SUGGEST);
    }

    @Test
    void 요일마다_받은_날_수가_달라도_하루_평균으로_비교한다() throws Exception {
        jdbc.update("DELETE FROM sales_order_item WHERE store_id = ?", storeId);
        jdbc.update("DELETE FROM sales_order WHERE store_id = ?", storeId);
        sale("FIRST", today.minusDays(10), "L1", 4500, 1, 0);
        sale("SAME", today.minusDays(3), "L1", 4500, 1, 0);
        sale("ONCE", today.minusDays(6), "L1", 4500, 1, 0);

        call(get(url("/coupon-context")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.salesPeriod.receivedDays").value(10))
                .andExpect(jsonPath("$.salesByWeekday[?(@.dayOfWeek == '" + day(today.minusDays(10)) + "')].days").value(contains(2)))
                .andExpect(jsonPath("$.salesByWeekday[?(@.dayOfWeek == '" + day(today.minusDays(10)) + "')].orders").value(contains(2)))
                .andExpect(jsonPath("$.salesByWeekday[?(@.dayOfWeek == '" + day(today.minusDays(10)) + "')].averageOrders").value(contains(1.0)))
                .andExpect(jsonPath("$.salesByWeekday[?(@.dayOfWeek == '" + day(today.minusDays(6)) + "')].days").value(contains(1)))
                .andExpect(jsonPath("$.salesByWeekday[?(@.dayOfWeek == '" + day(today.minusDays(6)) + "')].averageOrders").value(contains(1.0)));
    }

    @Test
    void 맥락_설정_메뉴_원가_판매_진행쿠폰_예산_사전점검() throws Exception {
        // 이번 달 시작 · 진행 중 쿠폰 (아메리카노, 최대 부담 200 × 100 = 20,000)
        coupon("이번달 아메리카노", today, today.plusDays(5), "{\"menuIds\":[" + americanoId + "],\"discountType\":\"AMOUNT\",\"discountValue\":200,\"daysOfWeek\":[\"SAT\",\"SUN\"]}",
                100, null, "SYNCED");
        // POS 등록 실패 쿠폰은 진행 쿠폰 · 예산에 넣지 않는다
        coupon("실패 쿠폰", today, today.plusDays(5), "{\"menuIds\":[" + latteId + "],\"maxDiscountAmount\":50000}", 10, null, "FAILED");
        // 예전 데모 모양: 적용 메뉴가 글자("음료 전체"), 요일 소문자, 최대 부담 = 정액 1,000 × 사용 한도 30
        coupon("데모 쿠폰", today, today.plusDays(2), "{\"menus\":\"음료 전체\",\"discount\":{\"type\":\"AMOUNT\",\"value\":1000},\"days\":[\"mon\",\"tue\"],\"hours\":[\"14:00\",\"17:00\"]}",
                null, 30, "SYNCED");

        call(get(url("/coupon-context"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.couponSettings.configured").value(true))
                .andExpect(jsonPath("$.couponSettings.goal").value("SLOW_HOURS"))
                .andExpect(jsonPath("$.couponSettings.excludedHours[0].start").value("12:00"))
                .andExpect(jsonPath("$.couponSettings.readjustLimit").value(2))
                .andExpect(jsonPath("$.salesPeriod.from").value(today.minusDays(28).toString()))
                .andExpect(jsonPath("$.salesPeriod.to").value(today.minusDays(1).toString()))
                .andExpect(jsonPath("$.salesPeriod.receivedDays").value(28))
                // 판매 중지 · 옵션은 빠지고, 제외 메뉴(아메리카노)는 들어간다
                .andExpect(jsonPath("$.menus[*].menuId").value(contains(latteId.intValue(), croffleId.intValue(), americanoId.intValue())))
                .andExpect(jsonPath("$.menus[0].price").value(4500))
                .andExpect(jsonPath("$.menus[0].unitCost").value(950))
                .andExpect(jsonPath("$.menus[0].maxUnitDiscount").value(1775))      // (4500 − 950) × 50%
                .andExpect(jsonPath("$.menus[1].maxUnitDiscount").value(nullValue()))
                .andExpect(jsonPath("$.menus[0].recentSalesQty").value(7))
                .andExpect(jsonPath("$.menus[1].unitCost").value(nullValue()))
                .andExpect(jsonPath("$.menus[1].recentSalesQty").value(0))     // 판매를 받았는데 안 팔림 = 0
                .andExpect(jsonPath("$.menus[2].recentSalesQty").value(4))
                .andExpect(jsonPath("$.activeCoupons[*].name").value(containsInAnyOrder("이번달 아메리카노", "데모 쿠폰")))
                .andExpect(jsonPath("$.activeCoupons[?(@.name == '이번달 아메리카노')].daysOfWeek[*]").value(contains("SAT", "SUN")))
                .andExpect(jsonPath("$.activeCoupons[?(@.name == '데모 쿠폰')].menuIds").value(contains(nullValue())))   // 글로만 적힌 대상 = 대상 불명
                .andExpect(jsonPath("$.activeCoupons[?(@.name == '데모 쿠폰')].timeRanges[0].start").value(contains("14:00")))
                .andExpect(jsonPath("$.activeCoupons[?(@.name == '데모 쿠폰')].daysOfWeek[*]").value(contains("MON", "TUE")))
                .andExpect(jsonPath("$.salesByHour.length()").value(24))
                .andExpect(jsonPath("$.salesByHour[10].hour").value(10))
                .andExpect(jsonPath("$.salesByHour[10].orders").value(3))                // 기간 안 주문 3건 모두 10시
                .andExpect(jsonPath("$.salesByHour[0].orders").value(0))
                // 요일별 (#258): 28일을 다 받았으니 7줄 월 → 일. 3일 전 · 10일 전은 같은 요일이라 더한다
                .andExpect(jsonPath("$.salesByWeekday.length()").value(7))
                .andExpect(jsonPath("$.salesByWeekday[0].dayOfWeek").value("MON"))
                .andExpect(jsonPath("$.salesByWeekday[0].days").value(4))
                .andExpect(jsonPath("$.salesByWeekday[6].dayOfWeek").value("SUN"))
                .andExpect(jsonPath("$.salesByWeekday[?(@.dayOfWeek == '" + day(today.minusDays(3)) + "')].orders").value(contains(2)))
                .andExpect(jsonPath("$.salesByWeekday[?(@.dayOfWeek == '" + day(today.minusDays(5)) + "')].orders").value(contains(1)))
                .andExpect(jsonPath("$.salesByWeekday[?(@.dayOfWeek == '" + day(today.minusDays(1)) + "')].orders").value(contains(0)))
                .andExpect(jsonPath("$.budget.month").value(YearMonth.from(today).toString()))
                .andExpect(jsonPath("$.budget.usedAmount").value(50000))      // 20,000 + 데모 30,000 (실패 쿠폰 제외)
                .andExpect(jsonPath("$.budget.remainingAmount").value(50000))
                .andExpect(jsonPath("$.precheck.ok").value(true))
                .andExpect(jsonPath("$.precheck.issues").value(empty()))
                .andExpect(jsonPath("$.baseSuggestion").value(nullValue()));
    }

    @Test
    void 사전점검_설정없음_원가없음_판매없음() throws Exception {
        Long otherMember = members.save(Member.create("n" + UUID.randomUUID().toString().substring(0, 20), "hash", "새사장", "01000000002")).getId();
        Long emptyStore = stores.save(Store.create(otherMember, "%09d6".formatted(otherMember), "빈카페", "새사장", LocalDate.of(2020, 1, 1))).getId();
        menus.save(Menu.create(emptyStore, "레시피없는메뉴", "커피", new BigDecimal("4000"), MenuSource.POS));
        Long emptyJob = job(emptyStore, otherMember, AgentJobType.COUPON_SUGGEST);

        call(get("/internal/ai-jobs/" + emptyJob + "/coupon-context")).andExpect(status().isOk())
                .andExpect(jsonPath("$.couponSettings.configured").value(false))
                .andExpect(jsonPath("$.budget.usedAmount").value(nullValue()))
                .andExpect(jsonPath("$.menus[0].recentSalesQty").value(nullValue()))   // 판매를 받지 못함 ≠ 0
                .andExpect(jsonPath("$.salesPeriod.receivedDays").value(0))
                .andExpect(jsonPath("$.salesByHour").value(nullValue()))
                .andExpect(jsonPath("$.salesByWeekday").value(nullValue()))   // 받지 못함 ≠ 0
                .andExpect(jsonPath("$.precheck.ok").value(false))
                .andExpect(jsonPath("$.precheck.issues[*].code").value(contains("NO_COUPON_SETTINGS", "COST_UNKNOWN", "NO_SALES_DATA")));

        // 저장은 됐지만 목표가 예전 한글 문장 → 목표 없음 → 설정 다시 저장 안내
        settings("{\"goal\":\"한가한 시간대 매출\",\"monthlyBudget\":300000,\"excludedMenuIds\":[],\"excludedHours\":[],\"readjustLimit\":1}");
        call(get(url("/coupon-context")))
                .andExpect(jsonPath("$.couponSettings.goal").value(nullValue()))
                .andExpect(jsonPath("$.precheck.issues[*].code").value(contains("NO_COUPON_SETTINGS")));
    }

    @Test
    void 사전점검_할인할_여유가_있는_메뉴가_없으면_NO_DISCOUNTABLE_MENU() throws Exception {
        // 라떼 판매가를 원가(950) 아래로 → 할인 상한 0. 크로플은 원가 모름, 아메리카노는 제외 메뉴 → 할인할 수 있는 메뉴가 없다
        Menu latte = menus.findById(latteId).orElseThrow();
        latte.update("카페라떼", "커피", new BigDecimal("900"), null);
        menus.save(latte);
        call(get(url("/coupon-context")))
                .andExpect(jsonPath("$.menus[0].maxUnitDiscount").value(0))
                .andExpect(jsonPath("$.precheck.ok").value(false))
                .andExpect(jsonPath("$.precheck.issues[*].code").value(contains("NO_DISCOUNTABLE_MENU")));
    }

    @Test
    void 검증_통과_계산값() throws Exception {
        LocalDate from = today.plusDays(1);
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId), "discountValue", "500",
                "validFrom", from.toString(), "validTo", from.plusDays(6).toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.issues").value(empty()))
                .andExpect(jsonPath("$.calculated.menus[0].menuId").value(latteId))
                .andExpect(jsonPath("$.calculated.menus[0].price").value(4500))
                .andExpect(jsonPath("$.calculated.menus[0].discountAmount").value(500))
                .andExpect(jsonPath("$.calculated.menus[0].couponPrice").value(4000))
                .andExpect(jsonPath("$.calculated.menus[0].unitCost").value(950))
                .andExpect(jsonPath("$.calculated.menus[0].marginRate").value(76.3))          // (4000 − 950) ÷ 4000 = 76.25 → 76.3
                .andExpect(jsonPath("$.calculated.maxDiscountAmount").value(15000))           // 30 × 500
                .andExpect(jsonPath("$.calculated.budgetRemainingAfter").value(85000));       // 100,000 − 0 − 15,000

        // 정률: 판매가 × 할인율 원 미만 버림 (4500 × 13% = 585), 사용 한도가 발행 수량보다 작으면 한도 기준
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId), "discountType", "RATE", "discountValue", "13",
                "validFrom", from.toString(), "validTo", from.toString(), "usageLimitQty", 10)))
                .andExpect(jsonPath("$.calculated.menus[0].discountAmount").value(585))
                .andExpect(jsonPath("$.calculated.maxDiscountAmount").value(5850));
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId), "discountType", "RATE", "discountValue", "15",
                "validFrom", from.toString(), "validTo", from.toString())))
                .andExpect(jsonPath("$.calculated.menus[0].discountAmount").value(675));
    }

    @Test
    void 검증_실패_항목() throws Exception {
        LocalDate from = today.plusDays(1);
        // 메뉴 문제: 옵션(모르는 메뉴) · 제외 메뉴 · 원가 모름 · 가격 이상 할인
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId, shotId, americanoId, croffleId),
                "discountValue", "4500", "validFrom", from.toString(), "validTo", from.toString(), "issueQty", 1)))
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.issues[*].code").value(contains("DISCOUNT_EXCEEDS_PRICE", "UNKNOWN_MENU", "EXCLUDED_MENU",
                        "DISCOUNT_EXCEEDS_PRICE", "DISCOUNT_EXCEEDS_PRICE", "COST_UNKNOWN")))
                .andExpect(jsonPath("$.issues[1].menuId").value(shotId))
                .andExpect(jsonPath("$.calculated.menus[*].menuId").value(contains(latteId.intValue(), americanoId.intValue(), croffleId.intValue())))
                .andExpect(jsonPath("$.calculated.menus[0].couponPrice").value(nullValue()))
                .andExpect(jsonPath("$.calculated.menus[0].marginRate").value(nullValue()));

        // 마진 미달: 라떼 1개 최대 할인 = (4500 − 950) × 50% = 1,775원 < 3,500원
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId), "discountValue", "3500",
                "validFrom", from.toString(), "validTo", from.toString(), "issueQty", 1)))
                .andExpect(jsonPath("$.issues[*].code").value(contains("LOW_MARGIN")))
                .andExpect(jsonPath("$.calculated.menus[0].marginRate").value(5.0));

        // 지난 시작일 · 하루 종일(제외 시간대 12~13시와 겹침) · 예산 초과
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId), "discountValue", "500",
                "validFrom", today.minusDays(1).toString(), "validTo", from.toString(), "timeRanges", List.of(), "issueQty", 300)))
                .andExpect(jsonPath("$.issues[*].code").value(contains("PAST_PERIOD", "EXCLUDED_TIME", "OVER_BUDGET")))
                .andExpect(jsonPath("$.calculated.budgetRemainingAfter").value(-50000));      // 100,000 − 150,000

        // 진행 쿠폰과 같은 메뉴 · 날짜가 겹침. 다른 메뉴 쿠폰 · 날짜가 안 겹치는 쿠폰은 괜찮다
        coupon("라떼 행사", from.plusDays(2), from.plusDays(4), "{\"menuIds\":[" + latteId + "],\"maxDiscountAmount\":1000}", 10, null, "SYNCED");
        coupon("크로플 행사", from, from.plusDays(4), "{\"menuIds\":[" + croffleId + "],\"maxDiscountAmount\":1000}", 10, null, "CHECKING");
        coupon("다음달 라떼", from.plusDays(40), from.plusDays(41), "{\"menuIds\":[" + latteId + "],\"maxDiscountAmount\":1000}", 10, null, "PENDING");
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId), "discountValue", "500",
                "validFrom", from.toString(), "validTo", from.plusDays(3).toString(), "daysOfWeek", List.of())))
                .andExpect(jsonPath("$.issues[*].code").value(contains("PERIOD_CONFLICT")))
                .andExpect(jsonPath("$.issues[0].menuId").value(latteId))
                .andExpect(jsonPath("$.issues[*].message").value(hasItem(org.hamcrest.Matchers.containsString("라떼 행사"))));
    }

    @Test
    void 재고가_부족하거나_확인이_필요한_재료를_쓰는_메뉴는_STOCK_CONFLICT() throws Exception {
        LocalDate from = today.plusDays(1);
        Long milk = itemId("우유"), bean = itemId("원두");
        // 재고를 모르는 재료(초기 재고 없음)는 부족한지 판단할 수 없어 충돌이 아니다 → 지금은 모든 재료가 모름
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId), "validFrom", from.toString(), "validTo", from.toString())))
                .andExpect(jsonPath("$.valid").value(true));

        // 우유 0 (부족) · 원두 1,000g (발주 검토 기준 없음 = 판단 불가, 충돌 아님)
        Instant counted = Instant.now().minus(Duration.ofHours(1));
        stockCounts.save(InventoryStockCount.initial(storeId, milk, BigDecimal.ZERO, counted, null));
        stockCounts.save(InventoryStockCount.initial(storeId, bean, new BigDecimal("1000"), counted, null));
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId, croffleId),
                "validFrom", from.toString(), "validTo", from.toString())))
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.issues[?(@.code == 'STOCK_CONFLICT')].menuId").value(contains(latteId.intValue())))   // 크로플(생지 모름)은 아니다
                .andExpect(jsonPath("$.issues[?(@.code == 'STOCK_CONFLICT')].message").value(contains(
                        "카페라떼에 쓰는 우유의 재고가 부족하거나 확인이 필요해요. 재고를 확인하거나 다른 메뉴로 바꿔 주세요")));

        // 원두가 장부상 음수(확인 필요)가 되면 함께 적는다
        jdbc.update("""
                INSERT INTO inventory_transaction (store_id, item_id, txn_type, qty_delta, occurred_at, recorded_at, idempotency_key)
                VALUES (?, ?, 'LOSS', -1500, ?, ?, ?)
                """, storeId, bean, Timestamp.from(Instant.now()), Timestamp.from(Instant.now()), "TEST-LOSS:" + UUID.randomUUID());
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId), "validFrom", from.toString(), "validTo", from.toString())))
                .andExpect(jsonPath("$.issues[*].code").value(contains("STOCK_CONFLICT")))
                .andExpect(jsonPath("$.issues[0].message").value(org.hamcrest.Matchers.startsWith("카페라떼에 쓰는 우유, 원두의 재고가")));

        // 보내기 직전 재검증은 재고를 보지 않는다 (승인한 쿠폰을 재시도 불가 실패로 만들지 않는다)
        CouponConditionRequest request = JSON.readValue(condition(Map.of("menuIds", List.of(latteId), "validFrom", from.toString(),
                "validTo", from.toString())), CouponConditionRequest.class);
        assertThat(couponSuggestService.revalidateApproved(memberId, storeId, request, -1L).valid()).isTrue();
        assertThat(couponSuggestService.validate(memberId, storeId, request).issues())
                .extracting(i -> i.code().name()).containsExactly("STOCK_CONFLICT");
    }

    @Test
    void 발주_검토_기준_이하는_입고_예정을_더해도_부족할_때만_STOCK_CONFLICT() throws Exception {
        LocalDate from = today.plusDays(1);
        Long milk = itemId("우유");
        String latte = condition(Map.of("menuIds", List.of(latteId), "validFrom", from.toString(), "validTo", from.toString()));
        // 우유 3,000ml · 발주 검토 기준 5,000ml → 0 이 아니어도 기준 이하라 부족 (가장 흔한 SHORTAGE). 원두는 재고를 몰라 판단하지 않는다
        stockCounts.save(InventoryStockCount.initial(storeId, milk, new BigDecimal("3000"), Instant.now().minus(Duration.ofHours(1)), null));
        jdbc.update("UPDATE item SET reorder_point = 5000 WHERE item_id = ?", milk);
        call(post(url("/coupon-conditions/validate")), latte)
                .andExpect(jsonPath("$.issues[*].code").value(contains("STOCK_CONFLICT")))
                .andExpect(jsonPath("$.issues[0].message").value(org.hamcrest.Matchers.startsWith("카페라떼에 쓰는 우유의 재고가")));

        // 1L 2팩(2,000ml) 입고 예정 → 3,000 + 2,000 = 5,000 은 아직 기준 이하라 충돌
        Long supplier = jdbc.queryForObject("INSERT INTO supplier (store_id, name, source) VALUES (?, '○○유통', 'REGISTERED') RETURNING supplier_id",
                Long.class, storeId);
        incoming(supplier, milk, 2);
        call(post(url("/coupon-conditions/validate")), latte)
                .andExpect(jsonPath("$.issues[*].code").value(contains("STOCK_CONFLICT")));

        // 1팩 더 → 6,000 > 5,000 이면 이미 발주한 재료라 충돌이 아니다
        incoming(supplier, milk, 1);
        call(post(url("/coupon-conditions/validate")), latte)
                .andExpect(jsonPath("$.valid").value(true));
    }

    @Test
    void 기간_충돌은_요일_시간대까지_겹칠_때만_대상_불명_쿠폰은_보지_않는다() throws Exception {
        LocalDate from = today.plusDays(1);
        LocalDate to = from.plusDays(13);   // 2주 → 모든 요일이 들어간다 (실행 날짜와 무관)
        coupon("주말 오전 라떼", from, to, "{\"menuIds\":[" + latteId + "],\"daysOfWeek\":[\"SAT\",\"SUN\"],\"timeRanges\":[{\"start\":\"09:00\",\"end\":\"12:00\"}],\"maxDiscountAmount\":1000}",
                10, null, "SYNCED");
        coupon("예전 디저트 전체", from, to, "{\"menus\":\"디저트 전체\",\"discount\":{\"type\":\"AMOUNT\",\"value\":100},\"days\":[\"mon\"]}", 10, null, "SYNCED");
        // 평일 오후 후보: 요일이 안 겹침 → 충돌 아님. 대상 불명 쿠폰도 막지 않는다
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId), "validFrom", from.toString(), "validTo", to.toString())))
                .andExpect(jsonPath("$.valid").value(true));
        // 매일 오후: 요일은 겹치지만 시간대가 안 겹침 → 충돌 아님
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId), "validFrom", from.toString(), "validTo", to.toString(),
                "daysOfWeek", List.of())))
                .andExpect(jsonPath("$.valid").value(true));
        // 주말 10~11시: 요일 · 시간대 모두 겹침 → 충돌
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId), "validFrom", from.toString(), "validTo", to.toString(),
                "daysOfWeek", List.of("SAT"), "timeRanges", List.of(Map.of("start", "10:00", "end", "11:00")))))
                .andExpect(jsonPath("$.issues[*].code").value(contains("PERIOD_CONFLICT")));
    }

    @Test
    void 예산_계산_정률_글자_금액_무제한_설정없음() throws Exception {
        LocalDate from = today.plusDays(1);
        // 시작 달 쿠폰: 글자 금액 "15000" + 정률 10% 라떼(4,500원 → 1회 450) × 20장 = 9,000 → 사용액 24,000
        coupon("글자 금액", from, from, "{\"menuIds\":[" + croffleId + "],\"maxDiscountAmount\":\"15000\"}", 10, null, "SYNCED");
        coupon("정률 라떼", from, from, "{\"menuIds\":[" + latteId + "],\"discountType\":\"RATE\",\"discountValue\":10}", 20, null, "SYNCED");
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(croffleId), "discountValue", "100",
                "validFrom", from.plusDays(20).toString(), "validTo", from.plusDays(20).toString())))   // 다른 날짜라 기간 충돌은 없다
                .andExpect(jsonPath("$.calculated.budgetRemainingAfter").value(YearMonth.from(from.plusDays(20)).equals(YearMonth.from(from)) ? 73000 : 97000));

        // 판매가보다 큰 정액 할인은 판매가까지만 부담으로 센다: 4,500원 라떼에 10,000원 × 2장 = 9,000
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId), "discountValue", "10000",
                "validFrom", from.plusDays(20).toString(), "validTo", from.plusDays(20).toString(), "issueQty", 2)))
                .andExpect(jsonPath("$.calculated.maxDiscountAmount").value(9000));

        // 수량 제한이 없는 정률 쿠폰 → 부담 계산 불가 → BUDGET_UNKNOWN, 남은 예산 null
        coupon("무제한 정률", from, from, "{\"menuIds\":[" + latteId + "],\"discountType\":\"RATE\",\"discountValue\":10}", null, null, "SYNCED");
        call(post(url("/coupon-conditions/validate")), condition(Map.of("menuIds", List.of(latteId), "validFrom", from.toString(), "validTo", from.toString(),
                "timeRanges", List.of(Map.of("start", "14:00", "end", "15:00")), "daysOfWeek", List.of())))
                .andExpect(jsonPath("$.issues[*].code").value(hasItem("BUDGET_UNKNOWN")))
                .andExpect(jsonPath("$.calculated.budgetRemainingAfter").value(nullValue()));
        call(get(url("/coupon-context"))).andExpect(jsonPath("$.budget.usedAmount").value(
                YearMonth.from(from).equals(YearMonth.from(today)) ? nullValue() : org.hamcrest.Matchers.anything()));

        // 월 예산이 비면 검증에서도 NO_COUPON_SETTINGS
        settings("{\"goal\":\"SLOW_MENUS\",\"excludedMenuIds\":[],\"excludedHours\":[],\"readjustLimit\":2}");
        call(post(url("/coupon-conditions/validate")), condition(Map.of("validFrom", from.plusDays(20).toString(), "validTo", from.plusDays(20).toString())))
                .andExpect(jsonPath("$.issues[0].code").value("NO_COUPON_SETTINGS"))
                .andExpect(jsonPath("$.valid").value(false));
    }

    @Test
    void 조건_JSON이_객체가_아니어도_조회가_실패하지_않는다() throws Exception {
        coupon("이상한 조건", today, today.plusDays(1), "[1, 2, 3]", 10, null, "SYNCED");
        coupon("글자 조건", today, today.plusDays(1), "\"오래된 값\"", 10, null, "SYNCED");
        call(get(url("/coupon-context"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeCoupons[*].menuIds").value(contains(nullValue(), nullValue())))
                .andExpect(jsonPath("$.budget.usedAmount").value(nullValue()));      // 할인을 몰라 계산 불가
    }

    @Test
    void 형식이_틀리면_400() throws Exception {
        LocalDate from = today.plusDays(1);
        Map<String, Object> base = Map.of("validFrom", from.toString(), "validTo", from.toString());
        List<Map<String, Object>> wrong = List.of(
                Map.of("menuIds", List.of(latteId, latteId)),                                     // 메뉴 중복
                Map.of("discountType", "RATE", "discountValue", "100"),                           // 할인율 99 초과
                Map.of("discountValue", "500.5"),                                                 // 원 미만 할인액
                Map.of("validFrom", from.plusDays(2).toString()),                                 // 기간 역순
                Map.of("timeRanges", List.of(Map.of("start", "17:00", "end", "14:00"))),          // 시간 역순
                Map.of("daysOfWeek", List.of("MON", "MON")),                                      // 요일 중복
                Map.of("daysOfWeek", List.of("MONDAY")),                                          // 모르는 요일
                Map.of("issueQty", 0));
        for (Map<String, Object> override : wrong) {
            Map<String, Object> body = new HashMap<>(base);
            body.putAll(override);
            call(post(url("/coupon-conditions/validate")), condition(body)).andExpect(status().isBadRequest());
        }
    }

    @Test
    void 쿠폰_작업이_아니거나_끝난_작업은_거절() throws Exception {
        Long recipeJob = job(storeId, memberId, AgentJobType.RECIPE_DRAFT);
        call(get("/internal/ai-jobs/" + recipeJob + "/coupon-context")).andExpect(status().isConflict());
        jdbc.update("UPDATE ai_job SET status = 'SUCCEEDED', finished_at = now() WHERE ai_job_id = ?", jobId);
        call(get(url("/coupon-context"))).andExpect(status().isConflict());
        call(get("/internal/ai-jobs/999999/coupon-context")).andExpect(status().isNotFound());
        mvc.perform(get(url("/coupon-context")).header("X-Internal-Token", "wrong")).andExpect(status().isUnauthorized());
    }

    // ---- 도우미 ----

    private Long menu(String name, String category, String price) {
        return menus.save(Menu.create(storeId, name, category, new BigDecimal(price), MenuSource.POS)).getId();
    }

    private void map(String code, Long menuId) {
        PosMenuMapping m = PosMenuMapping.unmapped(storeId, posId, code, "", code);
        m.mapTo(menuId);
        mappings.save(m);
    }

    private void sale(String externalId, LocalDate day, String code, int unitPrice, int quantity, int canceled) {
        Instant at = day.atTime(10, 0).atZone(KST).toInstant();
        BigDecimal amount = BigDecimal.valueOf((long) unitPrice * quantity);
        Long orderId = jdbc.queryForObject("""
                INSERT INTO sales_order (store_id, integration_id, external_order_id, ordered_at, business_date, total_amount,
                                         discount_amount, status, received_at, raw_payload)
                VALUES (?, ?, ?, ?, ?, ?, 0, 'COMPLETED', ?, '{}'::jsonb) RETURNING sales_order_id
                """, Long.class, storeId, posId, externalId, Timestamp.from(at), Date.valueOf(day), amount, Timestamp.from(at));
        jdbc.update("""
                INSERT INTO sales_order_item (store_id, sales_order_id, line_no, pos_menu_code, menu_name, quantity, canceled_quantity,
                                              unit_price, discount_amount, amount)
                VALUES (?, ?, 1, ?, ?, ?, ?, ?, 0, ?)
                """, storeId, orderId, code, code, quantity, canceled, BigDecimal.valueOf(unitPrice), amount);
    }

    private void settings(String json) {
        jdbc.update("UPDATE store SET coupon_settings = ?::jsonb WHERE store_id = ?", json, storeId);
    }

    /** 승인된 쿠폰 1개 (제안 → 승인 → 쿠폰) */
    private void coupon(String name, LocalDate from, LocalDate to, String conditions, Integer issueQty, Integer usageLimit, String posStatus) {
        String key = "coupon-test-" + UUID.randomUUID();
        Long suggestionId = jdbc.queryForObject("""
                INSERT INTO suggestion (store_id, workflow_key, version, change_source, suggestion_type, urgency_level, priority,
                                        title, payload, evidence, status, business_date)
                VALUES (?, ?, 1, 'AI_GENERATED', 'COUPON', 'NORMAL', 1, ?, '{}'::jsonb, '{}'::jsonb, 'APPROVED', current_date)
                RETURNING suggestion_id
                """, Long.class, storeId, key, name);
        Long approvalId = jdbc.queryForObject("""
                INSERT INTO approval (store_id, suggestion_id, decided_by_member_id, decision, decided_at)
                VALUES (?, ?, ?, 'APPROVED', now()) RETURNING approval_id
                """, Long.class, storeId, suggestionId, memberId);
        jdbc.update("""
                INSERT INTO coupon (store_id, approval_id, integration_id, name, conditions, valid_from, valid_to, issue_qty, usage_limit_qty,
                                    pos_sync_status, workflow_key)
                VALUES (?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?)
                """, storeId, approvalId, posId, name, conditions, Date.valueOf(from), Date.valueOf(to), issueQty, usageLimit, posStatus, key);
    }

    /** 아직 도착하지 않은 발주 한 줄 (1L 팩 × packs, 관리 단위 ml) */
    private void incoming(Long supplierId, Long itemId, int packs) {
        Long order = jdbc.queryForObject("""
                INSERT INTO purchase_order (store_id, supplier_id, order_method, status, subtotal, total_amount, ordered_at, workflow_key)
                VALUES (?, ?, 'MANUAL', 'REQUESTED', 0, 0, now(), ?) RETURNING purchase_order_id
                """, Long.class, storeId, supplierId, "test-po:" + UUID.randomUUID());
        jdbc.update("""
                INSERT INTO purchase_order_item (store_id, purchase_order_id, item_id, quantity, units_per_order, unit_price, product_name, purchase_unit)
                VALUES (?, ?, ?, ?, 1000, 2500, '우유 1L', '팩')
                """, storeId, order, itemId, packs);
    }

    private Long itemId(String name) {
        return jdbc.queryForObject("SELECT item_id FROM item WHERE store_id = ? AND name = ?", Long.class, storeId, name);
    }

    private Long job(Long store, Long member, AgentJobType type) {
        return jobs.save(AgentJob.create(store, member, type, "coupon-" + UUID.randomUUID(), Map.of(),
                Instant.now().plus(Duration.ofMinutes(10)))).getId();
    }

    /** 기본 조건 후보 (라떼 500원, 평일 14~17시, 30장) 위에 바꿀 칸만 덮어쓴다 */
    private String condition(Map<String, Object> override) {
        Map<String, Object> body = new HashMap<>(Map.of(
                "name", "평일 오후 라떼 500원 할인", "goal", "SLOW_HOURS", "menuIds", List.of(latteId),
                "discountType", "AMOUNT", "discountValue", "500",
                "timeRanges", List.of(Map.of("start", "14:00", "end", "17:00")),
                "daysOfWeek", List.of("MON", "TUE", "WED", "THU", "FRI"),
                "issueQty", 30, "reason", "한가한 오후 방문을 늘립니다"));
        body.putAll(override);
        return JSON.writeValueAsString(body);
    }

    private String url(String path) {
        return "/internal/ai-jobs/" + jobId + path;
    }

    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Internal-Token", TOKEN));
    }

    private ResultActions call(MockHttpServletRequestBuilder request, String body) throws Exception {
        return call(request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** 한국 날짜의 요일 → 계약 요일 코드 (MON ~ SUN) */
    private static String day(LocalDate date) {
        return com.nansogong.model.CouponDayOfWeek.from(date.getDayOfWeek()).name();
    }

}
