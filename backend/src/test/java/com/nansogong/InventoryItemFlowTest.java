package com.nansogong;

import com.jayway.jsonpath.JsonPath;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.ItemCost;
import com.nansogong.model.ItemCostSource;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 품목 등록 흐름 (구현-3-1): 요청 → 저장 → 조회 결과까지 실제 DB(Testcontainers)로 따라간다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class InventoryItemFlowTest {

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private StoreRepository storeRepository;
    @Autowired
    private InventoryItemRepository inventoryItemRepository;
    @Autowired
    private ItemCostRepository itemCostRepository;

    private MockMvc mockMvc;
    private Long memberId;
    private Long storeId;
    private String baseUrl;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        Member member = memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000"));
        Store store = storeRepository.save(Store.create(member.getId(), "%09d1".formatted(member.getId()), "테스트카페", "테스트", LocalDate.of(2026, 1, 1)));
        memberId = member.getId();
        storeId = store.getId();
        baseUrl = "/api/stores/" + storeId + "/inventory-items";
    }

    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }

    private ResultActions postJson(String url, String body) throws Exception {
        return call(post(url).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private Long createItem(String name) throws Exception {
        String body = postJson(baseUrl, """
                {"name": "%s", "itemType": "INGREDIENT", "category": "커피", "unit": "G", "purchaseUnit": "봉", "packSize": 1000}
                """.formatted(name))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return Long.valueOf(JsonPath.read(body, "$.id").toString());
    }

    @Test
    void 등록하고_조회하고_수정한다() throws Exception {
        // 등록: 이름 앞뒤 공백은 지운다
        String body = postJson(baseUrl, """
                {"name": "  원두  ", "itemType": "INGREDIENT", "category": "커피", "unit": "G", "purchaseUnit": "봉", "packSize": 1000.5}
                """)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("원두"))
                .andExpect(jsonPath("$.unit").value("G"))
                .andExpect(jsonPath("$.packSize").value(1000.5))
                .andExpect(jsonPath("$.active").value(true))
                .andReturn().getResponse().getContentAsString();
        Long itemId = Long.valueOf(JsonPath.read(body, "$.id").toString());

        // 하나 조회: 저장된 값이 그대로 나온다 (소수 자릿수 유지)
        call(get(baseUrl + "/" + itemId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("원두"))
                .andExpect(jsonPath("$.packSize").value(1000.5));

        // 목록: 이름 부분 검색
        call(get(baseUrl).param("name", "원"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].name").value(hasItem("원두")));

        // 수정: unit 을 보내도 관리 단위는 바뀌지 않는다
        call(put(baseUrl + "/" + itemId).contentType(MediaType.APPLICATION_JSON).content("""
                {"name": "원두(케냐)", "itemType": "INGREDIENT", "category": null, "unit": "ML", "purchaseUnit": "봉", "packSize": 500}
                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("원두(케냐)"))
                .andExpect(jsonPath("$.unit").value("G"))
                .andExpect(jsonPath("$.category").doesNotExist())
                .andExpect(jsonPath("$.packSize").value(500));

        call(get(baseUrl + "/" + itemId))
                .andExpect(jsonPath("$.unit").value("G"))
                .andExpect(jsonPath("$.name").value("원두(케냐)"));
    }

    @Test
    void 사용중지하면_목록에서_빠지고_같은_이름으로_다시_등록할_수_있다() throws Exception {
        Long itemId = createItem("우유");

        // 사용 중 품목과 같은 이름은 409 (등록 · 수정 모두)
        postJson(baseUrl, """
                {"name": "우유", "itemType": "INGREDIENT", "unit": "ML"}
                """).andExpect(status().isConflict());
        Long otherId = createItem("두유");
        call(put(baseUrl + "/" + otherId).contentType(MediaType.APPLICATION_JSON).content("""
                {"name": "우유", "itemType": "INGREDIENT"}
                """)).andExpect(status().isConflict());

        // 사용 중지 → 204, 두 번 해도 204 (한 번만 반영)
        call(patch(baseUrl + "/" + itemId + "/deactivate")).andExpect(status().isNoContent());
        call(patch(baseUrl + "/" + itemId + "/deactivate")).andExpect(status().isNoContent());

        call(get(baseUrl + "/" + itemId)).andExpect(jsonPath("$.active").value(false));
        call(get(baseUrl).param("active", "true"))
                .andExpect(jsonPath("$.content[*].id").value(not(hasItem(itemId.intValue()))));
        call(get(baseUrl).param("active", "false"))
                .andExpect(jsonPath("$.content[*].id").value(hasItem(itemId.intValue())));

        // 지운 게 아니라서 같은 이름으로 새 품목을 만들 수 있다
        Long newMilkId = createItem("우유");

        // 같은 이름의 사용 중 품목이 있으면 다시 사용은 409 이고 그대로 중지 상태다
        call(patch(baseUrl + "/" + itemId + "/reactivate")).andExpect(status().isConflict());
        call(get(baseUrl + "/" + itemId)).andExpect(jsonPath("$.active").value(false));

        // 새 품목을 중지하면 옛 품목을 다시 쓸 수 있다 → 204, 두 번 해도 204
        call(patch(baseUrl + "/" + newMilkId + "/deactivate")).andExpect(status().isNoContent());
        call(patch(baseUrl + "/" + itemId + "/reactivate")).andExpect(status().isNoContent());
        call(patch(baseUrl + "/" + itemId + "/reactivate")).andExpect(status().isNoContent());
        call(get(baseUrl + "/" + itemId)).andExpect(jsonPath("$.active").value(true));
        call(get(baseUrl).param("active", "true"))
                .andExpect(jsonPath("$.content[*].id").value(hasItem(itemId.intValue())));

        // 없는 품목 → 404
        call(patch(baseUrl + "/999999999/reactivate")).andExpect(status().isNotFound());
    }

    @Test
    void 실패_경로() throws Exception {
        // 필수값 누락 · 포장 규격 0 → 400
        postJson(baseUrl, """
                {"name": "컵", "itemType": "PACKAGING"}
                """).andExpect(status().isBadRequest());
        postJson(baseUrl, """
                {"name": "컵", "itemType": "PACKAGING", "unit": "EA", "packSize": 0}
                """).andExpect(status().isBadRequest());

        // 없는 품목 → 404
        call(get(baseUrl + "/999999999")).andExpect(status().isNotFound());

        // 다른 매장 품목을 내 매장 주소로 부르면 → 404 (다른 매장 품목은 보이지 않는다)
        Long itemId = createItem("시럽");
        Store otherStore = storeRepository.save(Store.create(memberId, "%09d2".formatted(memberId), "다른카페", "테스트", LocalDate.of(2026, 1, 1)));
        call(get("/api/stores/" + otherStore.getId() + "/inventory-items/" + itemId)).andExpect(status().isNotFound());

        // 토큰 없음 → 401
        mockMvc.perform(get(baseUrl)).andExpect(status().isUnauthorized());
    }

    @Test
    void 남의_매장이면_403이고_아무것도_바뀌지_않는다() throws Exception {
        Member stranger = memberRepository.save(
                Member.create("s" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-1111-1111"));
        Store theirStore = storeRepository.save(Store.create(stranger.getId(), "%09d1".formatted(stranger.getId()), "남의카페", "남", LocalDate.of(2026, 1, 1)));
        InventoryItem theirItem = inventoryItemRepository.save(
                InventoryItem.create(theirStore.getId(), "남의 우유", ItemType.INGREDIENT, null, ItemUnit.ML, null, null));
        String theirUrl = "/api/stores/" + theirStore.getId() + "/inventory-items";
        String theirItemUrl = theirUrl + "/" + theirItem.getId();

        // 내 토큰으로 남의 매장 주소를 부르면 모두 403
        postJson(theirUrl, """
                {"name": "몰래 등록", "itemType": "INGREDIENT", "unit": "G"}
                """).andExpect(status().isForbidden());
        call(get(theirUrl)).andExpect(status().isForbidden());
        call(get(theirItemUrl)).andExpect(status().isForbidden());
        call(put(theirItemUrl).contentType(MediaType.APPLICATION_JSON).content("""
                {"name": "몰래 수정", "itemType": "INGREDIENT"}
                """)).andExpect(status().isForbidden());
        call(patch(theirItemUrl + "/deactivate")).andExpect(status().isForbidden());
        call(patch(theirItemUrl + "/reactivate")).andExpect(status().isForbidden());
        // 없는 매장도 403 (있는 매장인지 알려 주지 않는다)
        call(get("/api/stores/999999999/inventory-items")).andExpect(status().isForbidden());

        // 남의 매장 품목은 그대로다
        InventoryItem after = inventoryItemRepository.findById(theirItem.getId()).orElseThrow();
        assertThat(after.getName()).isEqualTo("남의 우유");
        assertThat(after.isActive()).isTrue();
        assertThat(inventoryItemRepository.findByStoreIdAndNameContainingIgnoreCase(theirStore.getId(), "", Pageable.unpaged())
                .getTotalElements()).isEqualTo(1);
    }

    // ---- 구매 단가 (#91) ----

    private ResultActions putJson(Long itemId, String body) throws Exception {
        return call(put(baseUrl + "/" + itemId).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** 품목의 단가 이력 (적용 시작 순) */
    private List<ItemCost> costs(Long itemId) {
        return itemCostRepository.findAll().stream().filter(c -> c.getItemId().equals(itemId))
                .sorted(java.util.Comparator.comparing(ItemCost::getEffectiveFrom)).toList();
    }

    private Long beanWithPrice(String packPrice) throws Exception {
        String body = postJson(baseUrl, """
                {"name": "원두-%s", "itemType": "INGREDIENT", "unit": "G", "purchaseUnit": "봉", "packSize": 1000, "packPrice": %s}
                """.formatted(UUID.randomUUID().toString().substring(0, 8), packPrice))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return Long.valueOf(JsonPath.read(body, "$.id").toString());
    }

    @Test
    void 구매_단가로_등록하면_관리_단위_단가를_이력과_사본에_남긴다() throws Exception {
        java.time.Instant before = java.time.Instant.now();
        Long itemId = beanWithPrice("25000");   // 1봉(1000g) 25,000원 → 1g 25원

        call(get(baseUrl + "/" + itemId))
                .andExpect(jsonPath("$.unitCost").value(25))
                .andExpect(jsonPath("$.packPrice").value(25000));
        assertThat(costs(itemId)).singleElement().satisfies(c -> {
            assertThat(c.getUnitCost()).isEqualByComparingTo("25");
            assertThat(c.getSource()).isEqualTo(ItemCostSource.MANUAL);
            assertThat(c.getEffectiveFrom()).isAfterOrEqualTo(before.truncatedTo(java.time.temporal.ChronoUnit.MICROS));   // 서버 저장 시각
        });
        assertThat(inventoryItemRepository.findById(itemId).orElseThrow().getUnitCost()).isEqualByComparingTo("25");
    }

    @Test
    void 단가가_바뀌면_새_이력을_남기고_같은_값이면_이력이_늘지_않는다() throws Exception {
        Long itemId = beanWithPrice("25000");

        putJson(itemId, """
                {"name": "원두A", "itemType": "INGREDIENT", "purchaseUnit": "봉", "packSize": 1000, "packPrice": 30000}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.unitCost").value(30))
                .andExpect(jsonPath("$.packPrice").value(30000));
        assertThat(costs(itemId)).extracting(c -> c.getUnitCost().stripTrailingZeros().toPlainString()).containsExactly("25", "30");

        // 같은 구매 단가 · 같은 규격으로 다시 저장 → 이력 그대로
        putJson(itemId, """
                {"name": "원두A", "itemType": "INGREDIENT", "purchaseUnit": "봉", "packSize": 1000, "packPrice": 30000}
                """).andExpect(status().isOk());
        assertThat(costs(itemId)).hasSize(2);

        // 구매 단가는 같아도 규격이 바뀌면 관리 단위 단가가 바뀐다 (30000 ÷ 500 = 60)
        putJson(itemId, """
                {"name": "원두A", "itemType": "INGREDIENT", "purchaseUnit": "봉", "packSize": 500, "packPrice": 30000}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.unitCost").value(60));
        assertThat(costs(itemId)).hasSize(3);
        assertThat(inventoryItemRepository.findById(itemId).orElseThrow().getUnitCost()).isEqualByComparingTo("60");
    }

    @Test
    void 포장_규격_없이_구매_단가를_보내면_400_이고_아무것도_저장하지_않는다() throws Exception {
        postJson(baseUrl, """
                {"name": "규격없는우유", "itemType": "INGREDIENT", "unit": "ML", "packPrice": 2500}
                """).andExpect(status().isBadRequest());
        assertThat(inventoryItemRepository.findByStoreIdAndNameContainingIgnoreCase(storeId, "규격없는우유", Pageable.unpaged())).isEmpty();

        Long itemId = beanWithPrice("25000");
        putJson(itemId, """
                {"name": "원두B", "itemType": "INGREDIENT", "packPrice": 30000}
                """).andExpect(status().isBadRequest());
        call(get(baseUrl + "/" + itemId))
                .andExpect(jsonPath("$.packSize").value(1000))
                .andExpect(jsonPath("$.unitCost").value(25));
        assertThat(costs(itemId)).hasSize(1);
    }

    @Test
    void 구매_단가_없이_수정하면_단가는_그대로다_규격을_바꾸거나_지워도() throws Exception {
        Long itemId = beanWithPrice("25000");

        // 이름만 수정 → 단가 그대로
        putJson(itemId, """
                {"name": "원두C", "itemType": "INGREDIENT", "purchaseUnit": "봉", "packSize": 1000}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.unitCost").value(25));

        // 규격만 500 으로 → 관리 단위 단가 그대로, 구매 단가는 다시 계산 (25 × 500)
        putJson(itemId, """
                {"name": "원두C", "itemType": "INGREDIENT", "purchaseUnit": "봉", "packSize": 500}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.unitCost").value(25))
                .andExpect(jsonPath("$.packPrice").value(12500));

        // 규격을 지워도 관리 단위 단가 그대로, 구매 단가는 계산할 수 없어 null
        putJson(itemId, """
                {"name": "원두C", "itemType": "INGREDIENT"}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.unitCost").value(25))
                .andExpect(jsonPath("$.packPrice").doesNotExist());
        assertThat(costs(itemId)).hasSize(1);
    }

    @Test
    void 관리_단위_단가는_소수_넷째_자리에서_반올림한다() throws Exception {
        String body = postJson(baseUrl, """
                {"name": "시럽", "itemType": "INGREDIENT", "unit": "ML", "purchaseUnit": "병", "packSize": 3, "packPrice": 10000}
                """).andExpect(status().isCreated())
                .andExpect(jsonPath("$.unitCost").value(3333.3333))
                .andExpect(jsonPath("$.packPrice").value(10000))   // 3333.3333 × 3 = 9999.9999 → 원 단위 반올림
                .andReturn().getResponse().getContentAsString();
        Long itemId = Long.valueOf(JsonPath.read(body, "$.id").toString());
        assertThat(costs(itemId)).singleElement().satisfies(c -> assertThat(c.getUnitCost()).isEqualByComparingTo("3333.3333"));
    }

    @Test
    void 구매_단가_없이_등록하면_단가는_비어_있다() throws Exception {
        Long itemId = createItem("단가없는원두");
        call(get(baseUrl + "/" + itemId))
                .andExpect(jsonPath("$.unitCost").doesNotExist())
                .andExpect(jsonPath("$.packPrice").doesNotExist());
        assertThat(costs(itemId)).isEmpty();
    }
}
