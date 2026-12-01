package com.nansogong;

import com.nansogong.model.InventoryItem;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.PurchaseSupplierService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 품목 구매 설정 흐름 (#189): 주 거래처 + 구매 설정을 저장 · 조회 · 비우기를 실제 DB(Testcontainers)로 확인한다.
 * 다른 매장 거래처 400, 지정 상품만 있고 거래처 없음 400, 잘못된 설정 400, 다른 매장 403 · 404, JSONB 키 모양, 운영 기준의 배송 기간 연결,
 * 주문 방법 (단골 가게 연락처 · 쇼핑몰 검색어).
 *
 * 예) 우유: ○○유통(쇼핑몰, 배송 2일) · 상품 P-1001 · 1ml 당 최대 3원 · 가격 상승 10% 까지 · 대체는 냉장 우유 1L 만
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class InventoryPurchaseSettingFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired PurchaseSupplierService purchaseSupplierService;
    @Autowired JdbcTemplate jdbc;

    MockMvc mockMvc;
    Long memberId, storeId, milkId, supplierId;
    String settingUrl;

    static final String MILK_SETTING = """
            {"defaultSupplierId": %d,
             "purchaseConfig": {"productRef": " P-1001 ", "productUrl": "https://shop.example.com/p/1001", "optionId": "1L",
                                "maxUnitPrice": 3, "allowedPriceIncreaseRate": 0.1,
                                "substitutes": {"specs": ["1L", "1L"], "storageTypes": ["REFRIGERATED"]}}}""";

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId, 1);
        milkId = inventoryItemRepository.save(
                InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, "팩", new BigDecimal("1000"))).getId();
        supplierId = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(storeId, "○○유통", PurchaseOrderChannel.BROWSER, null, 2)).getId();
        settingUrl = "/api/stores/" + storeId + "/inventory-items/" + milkId + "/purchase-setting";
    }

    // ---- 준비 도우미 ----

    private Long newMember() {
        return memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner, int seq) {
        return storeRepository.save(Store.create(owner, "%09d%d".formatted(owner, seq), "구매설정카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    private ResultActions callAs(Long member, MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(member)))));
    }

    private ResultActions putSetting(String body) throws Exception {
        return callAs(memberId, put(settingUrl).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private Map<String, Object> row() {
        return jdbc.queryForMap("select default_supplier_id, purchase_config::text as config from item where item_id = ?", milkId);
    }

    // ---- 흐름 ----

    @Test
    void 주_거래처와_구매_설정을_저장하고_조회한다() throws Exception {
        callAs(memberId, get(settingUrl))   // 처음에는 아무것도 없다
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.itemId").value(milkId))
                .andExpect(jsonPath("$.defaultSupplierId").doesNotExist())
                .andExpect(jsonPath("$.purchaseConfig").doesNotExist());

        putSetting(MILK_SETTING.formatted(supplierId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultSupplierId").value(supplierId))
                .andExpect(jsonPath("$.supplierName").value("○○유통"))
                .andExpect(jsonPath("$.orderChannel").value("BROWSER"))
                .andExpect(jsonPath("$.leadTimeDays").value(2))
                .andExpect(jsonPath("$.purchaseConfig.productRef").value("P-1001"))   // 앞뒤 공백은 지운다
                .andExpect(jsonPath("$.purchaseConfig.maxUnitPrice").value(3))
                .andExpect(jsonPath("$.purchaseConfig.allowedPriceIncreaseRate").value(0.1))
                .andExpect(jsonPath("$.purchaseConfig.substitutes.specs.length()").value(1))   // 같은 값은 한 번만
                .andExpect(jsonPath("$.purchaseConfig.substitutes.storageTypes[0]").value("REFRIGERATED"))
                .andExpect(jsonPath("$.purchaseConfig.substitutes.brands").doesNotExist());

        callAs(memberId, get(settingUrl))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.supplierName").value("○○유통"))
                .andExpect(jsonPath("$.purchaseConfig.optionId").value("1L"))
                .andExpect(jsonPath("$.purchaseConfig.productUrl").value("https://shop.example.com/p/1001"));

        // DB 에는 칸 하나(JSONB)에 camelCase 키로 남는다
        Map<String, Object> saved = row();
        assertThat(((Number) saved.get("default_supplier_id")).longValue()).isEqualTo(supplierId);
        assertThat((String) saved.get("config")).contains("\"productRef\": \"P-1001\"", "\"allowedPriceIncreaseRate\": 0.1",
                "\"storageTypes\": [\"REFRIGERATED\"]");
        // 재고 운영 기준(#118)이 주 거래처로 배송 기간을 찾을 수 있다
        assertThat(purchaseSupplierService.leadTimeDaysOf(storeId, List.of(supplierId))).containsEntry(supplierId, 2);
    }

    @Test
    void 비워서_보내면_주_거래처와_설정을_지운다() throws Exception {
        putSetting(MILK_SETTING.formatted(supplierId)).andExpect(status().isOk());

        // 모든 칸이 빈 설정도 지운 것으로 본다
        putSetting("""
                {"purchaseConfig": {"productRef": "  ", "searchKeyword": " ", "substitutes": {"brands": []}}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultSupplierId").doesNotExist())
                .andExpect(jsonPath("$.supplierName").doesNotExist())
                .andExpect(jsonPath("$.purchaseConfig").doesNotExist());
        Map<String, Object> cleared = row();
        assertThat(cleared.get("default_supplier_id")).isNull();
        assertThat(cleared.get("config")).isNull();

        // 가격 기준만 두고 지정 상품 없이 쓰는 것은 된다 (주 거래처 없어도)
        putSetting("""
                {"purchaseConfig": {"maxUnitPrice": 2.5}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.purchaseConfig.maxUnitPrice").value(2.5));
    }

    @Test
    void 단골_가게는_연락처를_쇼핑몰은_검색어를_돌려준다() throws Exception {
        // 단골 가게: 직접 주문(MANUAL) + 전화번호 → 부족할 때 화면이 전화번호를 보여 준다
        Long shopId = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(storeId, "동네우유상회", PurchaseOrderChannel.MANUAL, "010-1234-5678", 0)).getId();
        putSetting("""
                {"defaultSupplierId": %d}""".formatted(shopId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderChannel").value("MANUAL"))
                .andExpect(jsonPath("$.contact").value("010-1234-5678"))
                .andExpect(jsonPath("$.purchaseConfig").doesNotExist());

        // 온라인 쇼핑몰 + 상품 주소 없음 → 검색어로 최저가를 찾는다 (앞뒤 공백은 지운다)
        putSetting("""
                {"defaultSupplierId": %d, "purchaseConfig": {"searchKeyword": " 서울우유 1L ", "maxUnitPrice": 3}}""".formatted(supplierId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderChannel").value("BROWSER"))
                .andExpect(jsonPath("$.contact").doesNotExist())
                .andExpect(jsonPath("$.purchaseConfig.searchKeyword").value("서울우유 1L"))
                .andExpect(jsonPath("$.purchaseConfig.productUrl").doesNotExist());
        assertThat((String) row().get("config")).contains("\"searchKeyword\": \"서울우유 1L\"");

        // 검색어는 지정 상품이 아니라 주 거래처 없이도 저장된다 (대안을 찾을 때도 쓴다)
        putSetting("""
                {"purchaseConfig": {"searchKeyword": "서울우유 1L"}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultSupplierId").doesNotExist())
                .andExpect(jsonPath("$.purchaseConfig.searchKeyword").value("서울우유 1L"));
    }

    @Test
    void 다른_매장_거래처나_없는_거래처는_주_거래처로_정할_수_없다() throws Exception {
        Long otherStore = newStore(memberId, 2);
        Long othersSupplier = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(otherStore, "남의유통", PurchaseOrderChannel.MANUAL, null, 1)).getId();
        putSetting(MILK_SETTING.formatted(supplierId)).andExpect(status().isOk());

        putSetting("""
                {"defaultSupplierId": %d}""".formatted(othersSupplier))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        putSetting("""
                {"defaultSupplierId": 999999999}""").andExpect(status().isBadRequest());
        // 앞의 설정은 그대로다
        assertThat(((Number) row().get("default_supplier_id")).longValue()).isEqualTo(supplierId);
    }

    @Test
    void 지정_상품은_주_거래처가_있어야_한다() throws Exception {
        for (String config : List.of("{\"productRef\": \"P-1001\"}", "{\"productUrl\": \"https://shop.example.com/p/1\"}",
                "{\"optionId\": \"1L\"}")) {
            putSetting("{\"purchaseConfig\": " + config + "}")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("지정 상품을 넣으려면 주 거래처를 먼저 정해 주세요"));
        }
        assertThat(row().get("config")).isNull();
    }

    @Test
    void 잘못된_설정은_400이고_저장하지_않는다() throws Exception {
        for (String config : List.of(
                "{\"maxUnitPrice\": -1}",
                "{\"maxUnitPrice\": 1.23456}",                      // 소수 넷째 자리까지
                "{\"allowedPriceIncreaseRate\": 1.5}",              // 0 ~ 1
                "{\"allowedPriceIncreaseRate\": -0.1}",
                "{\"productUrl\": \"ftp://shop.example.com/p/1\"}", // http · https 만
                "{\"productUrl\": \"FTP://shop.example.com/p/1\"}",
                "{\"productUrl\": \"shop.example.com\"}",
                "{\"productRef\": \"" + "P".repeat(101) + "\"}",
                "{\"searchKeyword\": \"" + "가".repeat(101) + "\"}",
                "{\"substitutes\": {\"storageTypes\": [\"HOT\"]}}",  // 없는 보관 방식
                "{\"substitutes\": {\"brands\": [\"  \"]}}")) {      // 빈 브랜드 이름
            putSetting("{\"defaultSupplierId\": " + supplierId + ", \"purchaseConfig\": " + config + "}")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        assertThat(row().get("default_supplier_id")).isNull();
        assertThat(row().get("config")).isNull();
    }

    @Test
    void 상품_주소는_대문자_HTTPS_도_받는다() throws Exception {
        putSetting("{\"defaultSupplierId\": " + supplierId + ", \"purchaseConfig\": {\"productUrl\": \" HTTPS://Shop.example.com/p/1 \"}}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.purchaseConfig.productUrl").value("HTTPS://Shop.example.com/p/1"));   // 앞뒤 공백만 지운다
    }

    @Test
    void 예전_모양의_설정이_남아_있어도_품목을_읽는_API_가_깨지지_않는다() throws Exception {
        // 이 API 전에 데모 데이터가 넣던 모양 (모르는 키: productName · maxUnitCost · compareBy · substitute)
        jdbc.update("""
                update item set default_supplier_id = ?, purchase_config = jsonb_build_object(
                  'productName', '우유 1L', 'productRef', 'SKU-MILK-1L', 'maxUnitCost', 3.105, 'allowedPriceIncreaseRate', 0.10,
                  'compareBy', 'UNIT_COST', 'substitute', jsonb_build_object('storage', 'REFRIGERATED', 'packSizeMl', jsonb_build_array(900, 1000)))
                where item_id = ?""", supplierId, milkId);

        callAs(memberId, get(settingUrl))   // 아는 키만 읽는다
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.purchaseConfig.productRef").value("SKU-MILK-1L"))
                .andExpect(jsonPath("$.purchaseConfig.allowedPriceIncreaseRate").value(0.1))
                .andExpect(jsonPath("$.purchaseConfig.maxUnitPrice").doesNotExist())
                .andExpect(jsonPath("$.purchaseConfig.maxUnitCost").doesNotExist());
        callAs(memberId, get("/api/stores/" + storeId + "/inventory-items/stocks")).andExpect(status().isOk());
        callAs(memberId, get("/api/stores/" + storeId + "/inventory-items/" + milkId)).andExpect(status().isOk());

        // 다시 저장하면 지금 모양만 남는다
        putSetting(MILK_SETTING.formatted(supplierId)).andExpect(status().isOk());
        assertThat((String) row().get("config")).doesNotContain("maxUnitCost", "compareBy", "productName");
    }

    @Test
    void 다른_매장은_403_다른_매장_품목은_404() throws Exception {
        Long otherMember = newMember();
        callAs(otherMember, get(settingUrl)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        callAs(otherMember, put(settingUrl).contentType(MediaType.APPLICATION_JSON).content(MILK_SETTING.formatted(supplierId)))
                .andExpect(status().isForbidden());

        // 내 다른 매장 주소에 이 품목 번호를 넣으면 없는 것과 같다
        Long myOtherStore = newStore(memberId, 2);
        String wrongUrl = "/api/stores/" + myOtherStore + "/inventory-items/" + milkId + "/purchase-setting";
        callAs(memberId, get(wrongUrl)).andExpect(status().isNotFound());
        callAs(memberId, put(wrongUrl).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isNotFound());
        assertThat(row().get("default_supplier_id")).isNull();
    }
}
