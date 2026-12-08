package com.nansogong;

import com.jayway.jsonpath.JsonPath;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryPurchaseConfig;
import com.nansogong.model.InventoryStockCount;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 목업 주소(app.external.shop-base-url)가 빈 곳(prod)의 발주 제안 상품 확인: 쇼핑몰마다 그 쇼핑몰의 상품 조회 API({serverUrl}/shop/v1)를 부른다.
 * 새벽곳간 · 한바구니는 가짜 쇼핑몰(FakeMall) 두 개, Python 은 가짜 AI 서비스라 실제 외부 호출은 없다.
 * 매장: 바닐라시럽(주 거래처 새벽곳간, 쇼핑몰 키 saebyeok) · 우유(주 거래처 동네마트, 쇼핑몰 키 없는 BROWSER 거래처)
 */
@SpringBootTest(properties = {"app.internal.token=" + PurchaseMallLookupFlowTest.INTERNAL, "app.inventory.deduct-job-enabled=false"})
@Import(TestcontainersConfig.class)
class PurchaseMallLookupFlowTest {

    static final String INTERNAL = "purchase-mall-lookup-internal-token";
    private static final FakeAiService AI = new FakeAiService();
    private static final FakeMall SAEBYEOK = new FakeMall();
    private static final FakeMall HANBAGUNI = new FakeMall();
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Seoul"));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.ai-service.base-url", AI::baseUrl);
        registry.add("app.ai-service.token", () -> "purchase-ai-token");
        registry.add("app.external.shop-base-url", () -> "");
        // 목록은 통째로 바뀐다: 두 쇼핑몰의 칸을 모두 넣는다
        registry.add("app.purchase.partner-malls[0].key", () -> "saebyeok");
        registry.add("app.purchase.partner-malls[0].name", () -> "새벽곳간");
        registry.add("app.purchase.partner-malls[0].base-url", () -> "https://saebyeok.example.com");
        registry.add("app.purchase.partner-malls[0].server-base-url", () -> SAEBYEOK.baseUrl() + "/");
        registry.add("app.purchase.partner-malls[1].key", () -> "hanbaguni");
        registry.add("app.purchase.partner-malls[1].name", () -> "한바구니");
        registry.add("app.purchase.partner-malls[1].base-url", HANBAGUNI::baseUrl);
    }

    @AfterAll
    static void stop() {
        AI.stop();
        SAEBYEOK.stop();
        HANBAGUNI.stop();
    }

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired InventoryStockCountRepository inventoryStockCountRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;

    MockMvc mvc;
    Long memberId, storeId, syrupId, milkId;

    @BeforeEach
    void setUp() {
        AI.reset();
        SAEBYEOK.reset();
        HANBAGUNI.reset();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("m" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d6".formatted(memberId), "쇼핑몰카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        Long saebyeok = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(storeId, "새벽곳간", PurchaseOrderChannel.BROWSER, null, 1, "saebyeok")).getId();
        Long localMart = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(storeId, "동네마트", PurchaseOrderChannel.BROWSER, "02-000-0000", 1)).getId();
        syrupId = item("바닐라시럽", "5100501", "51005011", saebyeok);
        milkId = item("우유", "M-1", null, localMart);

        SAEBYEOK.on("/shop/v1/products/5100501", 200, """
                {"productId":"5100501","name":"[시럽공방] 바닐라 시럽 1L","sellerName":"새벽곳간","options":[{"optionId":"51005011","optionName":"기본"}],
                 "packQty":1000,"packUnit":"mL","price":15000,"shippingFee":3000,"expectedDeliveryDate":"%s","inStock":true}""".formatted(TODAY.plusDays(2)));
        SAEBYEOK.on("/shop/v1/products", 200, """
                {"keyword":"x","products":[{"productId":"5100502","name":"[카페마스터] 바닐라 시럽 1L","sellerName":"새벽곳간","price":12790,"shippingFee":3000,"inStock":true}]}""");
        HANBAGUNI.on("/shop/v1/products/6100501", 200, """
                {"productId":"6100501","name":"[시럽공방] 바닐라 시럽 1L","sellerName":"카페재료창고","options":[{"optionId":"61005011","optionName":"기본"}],
                 "packQty":1000,"packUnit":"mL","price":14500,"shippingFee":0,"expectedDeliveryDate":"%s","inStock":true}""".formatted(TODAY.plusDays(1)));
        HANBAGUNI.on("/shop/v1/products", 200, """
                {"keyword":"x","products":[{"productId":"6100501","name":"[시럽공방] 바닐라 시럽 1L","sellerName":"카페재료창고","price":14500,"shippingFee":0,"inStock":true}]}""");
    }

    @Test
    void 목업_주소가_없으면_주_거래처와_제휴몰을_각자_쇼핑몰의_조회_API_로_확인한다() throws Exception {
        long job = startFor(syrupId);

        // 주 거래처 새벽곳간 → 새벽곳간 API (설정 주소 끝의 / 는 하나로)
        lookup(job, null, "5100501").andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.sellerName").value("새벽곳간"))
                .andExpect(jsonPath("$.data.price").value(15000));
        search(job, null, "바닐라 시럽").andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.keyword").value("바닐라 시럽"))
                .andExpect(jsonPath("$.data.products[0].productId").value("5100502"));
        assertThat(SAEBYEOK.requests).containsExactly("/shop/v1/products/5100501",
                "/shop/v1/products?keyword=%EB%B0%94%EB%8B%90%EB%9D%BC%20%EC%8B%9C%EB%9F%BD");

        // 제휴몰 한바구니 → 한바구니 API (server-base-url 이 비면 base-url)
        lookup(job, "hanbaguni", "6100501").andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.sellerName").value("카페재료창고"));
        search(job, "hanbaguni", "바닐라").andExpect(jsonPath("$.data.products[0].productId").value("6100501"));
        assertThat(HANBAGUNI.requests).hasSize(2).allMatch(r -> r.startsWith("/shop/v1/products"));
        assertThat(SAEBYEOK.requests).hasSize(2);   // 한바구니 조회는 새벽곳간으로 가지 않는다

        // 쇼핑몰마다 없는 상품은 그 쇼핑몰의 404 → 상품 없음
        lookup(job, "hanbaguni", "5100501").andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.errorCode").value("PRODUCT_NOT_FOUND"));
    }

    @Test
    void 쇼핑몰_키가_없는_쇼핑몰_거래처는_조회할_곳이_없어_조회_오류다() throws Exception {
        long job = startFor(milkId);

        lookup(job, null, "M-1").andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.errorCode").value("LOOKUP_ERROR"));
        search(job, null, "우유").andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.errorCode").value("LOOKUP_ERROR"));
        assertThat(SAEBYEOK.requests).isEmpty();
        assertThat(HANBAGUNI.requests).isEmpty();
    }

    // ---- 도우미 ----

    private Long item(String name, String productRef, String optionId, Long supplier) {
        InventoryItem item = inventoryItemRepository.save(InventoryItem.create(storeId, name, ItemType.INGREDIENT, null, ItemUnit.ML, "병",
                new BigDecimal("1000")));
        item.applyPolicy(new BigDecimal("1000"), new BigDecimal("3000"), Map.of());
        item.changePurchaseSetting(supplier, new InventoryPurchaseConfig(productRef, null, optionId, null, null, null, null));
        Long id = inventoryItemRepository.saveAndFlush(item).getId();
        inventoryStockCountRepository.save(InventoryStockCount.initial(storeId, id, new BigDecimal("300"), Instant.now().minusSeconds(3600), null));
        return id;
    }

    private long startFor(Long itemId) throws Exception {
        String body = mvc.perform(post("/api/stores/" + storeId + "/purchase-orders/suggestion-jobs")
                        .with(jwt().jwt(j -> j.subject(String.valueOf(memberId))))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"itemIds\":[" + itemId + "]}"))
                .andReturn().getResponse().getContentAsString();
        return JsonPath.<Number>read(body, "$.started[0].job.jobId").longValue();
    }

    private ResultActions lookup(long job, String mallKey, String productId) throws Exception {
        return lookups(job, "{\"type\":\"LOOKUP_PRODUCT\",\"mallKey\":" + json(mallKey) + ",\"payload\":{\"productId\":\"" + productId + "\"}}");
    }

    private ResultActions search(long job, String mallKey, String keyword) throws Exception {
        return lookups(job, "{\"type\":\"SEARCH_PRODUCTS\",\"mallKey\":" + json(mallKey) + ",\"payload\":{\"keyword\":\"" + keyword + "\"}}");
    }

    private ResultActions lookups(long job, String body) throws Exception {
        return mvc.perform(post("/internal/ai-jobs/" + job + "/purchase-lookups").header("X-Internal-Token", INTERNAL)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
    }

    private static String json(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }
}
