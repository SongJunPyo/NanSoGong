package com.nansogong;

import com.jayway.jsonpath.JsonPath;
import com.nansogong.dto.PurchaseLeadTime;
import com.nansogong.dto.PurchaseSupplierResponse;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.PurchaseOrder;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseOrderItem;
import com.nansogong.model.PurchaseReceiptItem;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PurchaseOrderItemRepository;
import com.nansogong.repository.PurchaseOrderRepository;
import com.nansogong.repository.PurchaseReceiptItemRepository;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 거래처 관리 흐름 (#189): 등록 → 목록 · 상세 → 수정을 실제 DB(Testcontainers)로 확인한다.
 * 같은 이름 409 (공백 차이 · 동시 등록), 다른 매장 403 · 404, 잘못된 입력 400, 직접 발주의 이름 찾기와 이어지는지, 계약 메서드.
 * 삭제 (#567): 쓰이지 않는 거래처만 지우고, 발주 기록 · 주 거래처 품목이 있으면 409.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PurchaseSupplierFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired PurchaseSupplierService purchaseSupplierService;
    @Autowired PurchaseOrderRepository purchaseOrderRepository;
    @Autowired PurchaseOrderItemRepository purchaseOrderItemRepository;
    @Autowired PurchaseReceiptItemRepository purchaseReceiptItemRepository;
    @Autowired JdbcTemplate jdbc;

    MockMvc mockMvc;
    Long memberId, storeId;
    String suppliersUrl;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId, 1);
        suppliersUrl = "/api/stores/" + storeId + "/suppliers";
    }

    // ---- 준비 도우미 ----

    private Long newMember() {
        return memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner, int seq) {
        return storeRepository.save(Store.create(owner, "%09d%d".formatted(owner, seq), "거래처카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception {
        return callAs(memberId, request);
    }

    private ResultActions callAs(Long member, MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(member)))));
    }

    private ResultActions postSupplier(String body) throws Exception {
        return call(post(suppliersUrl).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions putSupplier(Long supplierId, String body) throws Exception {
        return call(put(suppliersUrl + "/" + supplierId).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private Long registered(String name) throws Exception {
        String json = postSupplier("""
                {"name": "%s", "orderChannel": "MANUAL"}""".formatted(name))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(json, "$.id")).longValue();
    }

    private int countByName(String name) {
        return jdbc.queryForObject("select count(*) from supplier where store_id = ? and name = ?", Integer.class, storeId, name);
    }

    // ---- 흐름 ----

    @Test
    void 등록하고_목록_상세에서_보고_수정한다() throws Exception {
        String json = postSupplier("""
                {"name": "  나라유통 ", "orderChannel": "API", "contact": "02-123-4567", "leadTimeDays": 2}""")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("나라유통"))             // 앞뒤 공백은 지운다
                .andExpect(jsonPath("$.source").value("REGISTERED"))
                .andExpect(jsonPath("$.orderChannel").value("API"))
                .andExpect(jsonPath("$.contact").value("02-123-4567"))
                .andExpect(jsonPath("$.leadTimeDays").value(2))
                .andExpect(jsonPath("$.createdAt").exists())
                .andReturn().getResponse().getContentAsString();
        Long id = ((Number) JsonPath.read(json, "$.id")).longValue();
        registered("가나식자재");

        call(get(suppliersUrl))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].name").value("가나식자재"))   // 기본은 이름순
                .andExpect(jsonPath("$.content[1].name").value("나라유통"));
        call(get(suppliersUrl).param("name", "유통"))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(id));
        call(get(suppliersUrl + "/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.leadTimeDays").value(2));

        // 통째로 바꾼다: 주문 방식 변경, 배송 기간 당일(0), 연락처는 비워서 지운다
        putSupplier(id, """
                {"name": "나라유통", "orderChannel": "BROWSER", "contact": "  ", "leadTimeDays": 0}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderChannel").value("BROWSER"))
                .andExpect(jsonPath("$.contact").doesNotExist())
                .andExpect(jsonPath("$.leadTimeDays").value(0))
                .andExpect(jsonPath("$.source").value("REGISTERED"));
        // 배송 기간을 비우면 모르는 값(null)으로 저장된다. 재고 운영 기준(leadTimeDaysOf)에서도 빠진다
        putSupplier(id, """
                {"name": "나라유통", "orderChannel": "BROWSER"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.leadTimeDays").doesNotExist());
        assertThat(purchaseSupplierService.leadTimeDaysOf(storeId, List.of(id))).isEmpty();
    }

    @Test
    void 제휴_쇼핑몰은_설정에_있는_키로_쇼핑몰_거래처로만_매장에_하나씩_등록한다() throws Exception {
        // 설정(application.yml)의 제휴몰: saebyeok(새벽곳간) · hanbaguni(한바구니)
        String json = postSupplier("""
                {"name": "새벽곳간", "orderChannel": "BROWSER", "mallKey": " saebyeok "}""")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.mallKey").value("saebyeok"))
                .andExpect(jsonPath("$.source").value("REGISTERED"))
                .andReturn().getResponse().getContentAsString();
        Long id = ((Number) JsonPath.read(json, "$.id")).longValue();
        assertThat(purchaseSupplierService.getSuppliersByMallKeys(storeId, List.of("saebyeok", "hanbaguni")).keySet())
                .containsExactly("saebyeok");
        // 목록에서 제휴몰 키로 찾기 (거래처가 많아도 한 번에): 그 키 거래처만, 없는 키는 빈 목록
        registered("새벽곳간 동네점");
        call(get(suppliersUrl).param("mallKey", "saebyeok"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(id))
                .andExpect(jsonPath("$.totalElements").value(1));
        call(get(suppliersUrl).param("mallKey", "hanbaguni"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0));

        postSupplier("""
                {"name": "모르는몰", "orderChannel": "BROWSER", "mallKey": "unknown"}""").andExpect(status().isBadRequest());
        postSupplier("""
                {"name": "한바구니 매장", "orderChannel": "MANUAL", "mallKey": "hanbaguni"}""").andExpect(status().isBadRequest());
        postSupplier("""
                {"name": "새벽곳간 2", "orderChannel": "BROWSER", "mallKey": "saebyeok"}""").andExpect(status().isConflict());

        // 수정: 다른 거래처가 쓰는 키로 바꾸면 409, 비우면 지운다
        Long other = registered("한바구니");
        putSupplier(other, """
                {"name": "한바구니", "orderChannel": "BROWSER", "mallKey": "saebyeok"}""").andExpect(status().isConflict());
        putSupplier(other, """
                {"name": "한바구니", "orderChannel": "BROWSER", "mallKey": "hanbaguni"}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.mallKey").value("hanbaguni"));
        putSupplier(id, """
                {"name": "새벽곳간", "orderChannel": "BROWSER"}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.mallKey").doesNotExist());

        // 그 제휴몰 거래처가 없으면 DISCOVERED 로 만들고, 있으면 그 거래처를 준다
        PurchaseSupplierService.Discovered made = purchaseSupplierService.findOrCreateMallSupplier(storeId, "saebyeok");
        assertThat(made.created()).isTrue();
        assertThat(made.supplier().source()).isEqualTo(com.nansogong.model.PurchaseSupplierSource.DISCOVERED);
        assertThat(made.supplier().orderChannel()).isEqualTo(PurchaseOrderChannel.BROWSER);
        assertThat(made.supplier().name()).isEqualTo("새벽곳간");
        assertThat(purchaseSupplierService.findOrCreateMallSupplier(storeId, "hanbaguni").supplier().id()).isEqualTo(other);
    }

    @Test
    void 같은_이름은_409_앞뒤_공백만_다른_이름도_같은_이름이다() throws Exception {
        Long milk = registered("○○유통");
        Long other = registered("가나식자재");

        postSupplier("""
                {"name": " ○○유통  ", "orderChannel": "MANUAL"}""")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));
        // 다른 거래처를 같은 이름으로 바꾸려 하면 409, 아무것도 바뀌지 않는다
        putSupplier(other, """
                {"name": "○○유통", "orderChannel": "API"}""")
                .andExpect(status().isConflict());
        call(get(suppliersUrl + "/" + other)).andExpect(jsonPath("$.name").value("가나식자재"))
                .andExpect(jsonPath("$.orderChannel").value("MANUAL"));
        // 이름을 그대로 두고 다른 칸만 고치는 것은 된다
        putSupplier(milk, """
                {"name": "○○유통", "orderChannel": "API", "leadTimeDays": 1}""")
                .andExpect(status().isOk());
        assertThat(countByName("○○유통")).isEqualTo(1);
    }

    @Test
    void 이미_같은_이름이_둘_있어도_이름을_그대로_두면_다른_칸은_고칠_수_있다() throws Exception {
        // 잠금이 생기기 전에 만들어진 중복 같은 경우: DB 에 직접 두 개를 넣는다
        Long first = purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.manual(storeId, "중복유통")).getId();
        purchaseSupplierRepository.saveAndFlush(PurchaseSupplier.manual(storeId, "중복유통"));

        putSupplier(first, """
                {"name": "중복유통", "orderChannel": "MANUAL", "leadTimeDays": 3}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.leadTimeDays").value(3));
    }

    @Test
    void 동시에_같은_이름을_등록해도_하나만_생긴다() throws Exception {
        String body = """
                {"name": "동시유통", "orderChannel": "MANUAL"}""";
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> results = List.of(1, 2).stream().map(i -> pool.submit(() -> {
                start.await();
                return postSupplier(body).andReturn().getResponse().getStatus();
            })).toList();
            start.countDown();
            assertThat(List.of(results.get(0).get(), results.get(1).get())).containsExactlyInAnyOrder(201, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(countByName("동시유통")).isEqualTo(1);
    }

    @Test
    void 다른_매장은_403_다른_매장_거래처는_404() throws Exception {
        Long mine = registered("○○유통");
        Long otherMember = newMember();
        Long otherStore = newStore(otherMember, 2);
        Long othersSupplier = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(otherStore, "남의유통", PurchaseOrderChannel.MANUAL, null, 1)).getId();
        String body = """
                {"name": "새유통", "orderChannel": "MANUAL"}""";

        // 남의 매장 주소로는 아무것도 못 한다
        callAs(otherMember, get(suppliersUrl)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        callAs(otherMember, get(suppliersUrl + "/" + mine)).andExpect(status().isForbidden());
        callAs(otherMember, post(suppliersUrl).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        callAs(otherMember, put(suppliersUrl + "/" + mine).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        // 내 매장 주소에 남의 거래처 번호를 넣으면 없는 것과 같다
        call(get(suppliersUrl + "/" + othersSupplier)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        putSupplier(othersSupplier, body).andExpect(status().isNotFound());
        // 다른 매장에는 같은 이름이 있어도 된다
        postSupplier("""
                {"name": "남의유통", "orderChannel": "MANUAL"}""").andExpect(status().isCreated());
        call(get(suppliersUrl)).andExpect(jsonPath("$.content.length()").value(2));
    }

    @Test
    void 쓰이지_않는_거래처는_삭제하고_다시_같은_이름으로_등록할_수_있다() throws Exception {
        Long id = registered("지울유통");

        call(delete(suppliersUrl + "/" + id)).andExpect(status().isNoContent());

        call(get(suppliersUrl + "/" + id)).andExpect(status().isNotFound());
        assertThat(countByName("지울유통")).isZero();
        call(delete(suppliersUrl + "/" + id)).andExpect(status().isNotFound());   // 두 번 지우면 없는 것과 같다
        registered("지울유통");                                                    // 이름이 비었으니 다시 등록된다
    }

    @Test
    void 발주_기록이_있거나_주_거래처로_둔_품목이_있으면_409이고_지우지_않는다() throws Exception {
        Long ordered = registered("주문한유통");
        Long milk = inventoryItemRepository.save(InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, null, null)).getId();
        order(ordered, milk, Instant.parse("2026-12-01T00:00:00Z"));

        Long defaulted = registered("주거래유통");
        InventoryItem cup = InventoryItem.create(storeId, "컵", ItemType.PACKAGING, null, ItemUnit.EA, null, null);
        cup.changePurchaseSetting(defaulted, null);
        cup.deactivate();                                                          // 사용 중지 품목도 참조한다
        inventoryItemRepository.saveAndFlush(cup);

        call(delete(suppliersUrl + "/" + ordered)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("주문한 기록")));
        call(delete(suppliersUrl + "/" + defaulted)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("품목 1개")));
        assertThat(countByName("주문한유통")).isOne();
        assertThat(countByName("주거래유통")).isOne();
    }

    @Test
    void 다른_매장_거래처는_삭제할_수_없다() throws Exception {
        Long mine = registered("내유통");
        Long otherMember = newMember();
        Long otherStore = newStore(otherMember, 2);
        Long othersSupplier = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(otherStore, "남의유통", PurchaseOrderChannel.MANUAL, null, 1)).getId();

        callAs(otherMember, delete(suppliersUrl + "/" + mine)).andExpect(status().isForbidden());   // 남의 매장 주소
        call(delete(suppliersUrl + "/" + othersSupplier)).andExpect(status().isNotFound());        // 내 매장 주소 + 남의 거래처
        assertThat(countByName("내유통")).isOne();
        assertThat(purchaseSupplierRepository.findById(othersSupplier)).isPresent();
    }

    @Test
    void 잘못된_입력은_400이고_저장하지_않는다() throws Exception {
        for (String body : Arrays.asList(
                "{\"name\": \"  \", \"orderChannel\": \"MANUAL\"}",                         // 이름 비움
                "{\"name\": \"" + "가".repeat(101) + "\", \"orderChannel\": \"MANUAL\"}",   // 이름 101자
                "{\"name\": \"잘못유통\"}",                                                  // 주문 방식 없음
                "{\"name\": \"잘못유통\", \"orderChannel\": \"PHONE\"}",                     // 없는 주문 방식
                "{\"name\": \"잘못유통\", \"orderChannel\": \"MANUAL\", \"leadTimeDays\": -1}",
                "{\"name\": \"잘못유통\", \"orderChannel\": \"MANUAL\", \"leadTimeDays\": 366}")) {
            postSupplier(body).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        assertThat(countByName("잘못유통")).isZero();
    }

    @Test
    void 등록한_거래처_이름으로_직접_발주하면_새로_만들지_않고_그_거래처를_쓴다() throws Exception {
        Long registeredId = registered("○○유통");
        Long milkId = inventoryItemRepository.save(
                InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, "팩", new BigDecimal("1000"))).getId();

        call(post("/api/stores/" + storeId + "/purchase-orders").header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"supplierName": "○○유통", "lines": [{"itemId": %d, "quantity": 2, "unitPrice": 2500, "productName": "서울우유 1L"}]}""".formatted(milkId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.supplierId").value(registeredId));
        assertThat(countByName("○○유통")).isEqualTo(1);
        // 직접 발주가 이름만으로 만든 거래처와 같은 이름은 등록할 수 없다 (그 거래처를 고쳐 쓴다)
        call(post("/api/stores/" + storeId + "/purchase-orders").header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"supplierName": "동네마트", "lines": [{"itemId": %d, "quantity": 1, "unitPrice": 2800, "productName": "우유 1L"}]}""".formatted(milkId)))
                .andExpect(status().isCreated());
        postSupplier("""
                {"name": "동네마트", "orderChannel": "MANUAL"}""").andExpect(status().isConflict());
    }

    @Test
    void 계약_getSuppliersByIds_는_그_매장_거래처만_준다() throws Exception {
        Long milk = registered("○○유통");
        Long otherStore = newStore(memberId, 2);
        Long others = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(otherStore, "남의유통", PurchaseOrderChannel.API, null, 1)).getId();

        Map<Long, PurchaseSupplierResponse> found = purchaseSupplierService.getSuppliersByIds(storeId,
                Arrays.asList(milk, others, 999_999_999L, null, milk));

        assertThat(found).containsOnlyKeys(milk);
        assertThat(found.get(milk).name()).isEqualTo("○○유통");
        assertThat(found.get(milk).orderChannel()).isEqualTo(PurchaseOrderChannel.MANUAL);
        assertThat(purchaseSupplierService.getSuppliersByIds(storeId, List.of())).isEmpty();
        assertThat(purchaseSupplierService.getSuppliersByIds(storeId, null)).isEmpty();
    }

    // ---- 배송 기간 추정 (#327 후속): 직접 입력 > 최근 입고 기록 중앙값 ----

    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final LocalDate D = LocalDate.of(2026, 10, 1);

    @Test
    void 배송_기간은_직접_입력이_먼저고_없으면_최근_입고_기록의_중앙값이다() throws Exception {
        Long typed = registered("입력유통");
        jdbc.update("update supplier set lead_time_days = 3 where supplier_id = ?", typed);
        Long learned = registered("기록유통");
        Long none = registered("기록없음상회");
        Long item = inventoryItemRepository.save(InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, null, null)).getId();

        // 기록유통: 2일 · 1일(밤 11시 주문 → 다음 날 아침, 한국 날짜로 센다) · 4일(두 번 나눠 받으면 첫 도착)
        order(learned, item, at(D, 10), at(D.plusDays(2), 9));
        order(learned, item, at(D.plusDays(10), 23), at(D.plusDays(11), 9));
        order(learned, item, at(D.plusDays(20), 10), at(D.plusDays(24), 9), at(D.plusDays(27), 9));
        order(learned, item, at(D.plusDays(30), 10));            // 아직 안 온 주문은 세지 않는다
        order(typed, item, at(D, 10), at(D.plusDays(1), 9));     // 직접 입력이 있으면 기록보다 먼저다

        Map<Long, PurchaseLeadTime> leadTimes = purchaseSupplierService.leadTimesOf(storeId, List.of(typed, learned, none));

        assertThat(leadTimes.get(typed)).isEqualTo(new PurchaseLeadTime(3, PurchaseLeadTime.Source.MANUAL, 0));
        assertThat(leadTimes.get(learned)).isEqualTo(new PurchaseLeadTime(2, PurchaseLeadTime.Source.RECEIPTS, 3));
        assertThat(leadTimes).doesNotContainKey(none);   // 둘 다 없으면 모른다 (기본값은 부르는 쪽이 정한다)
        // 다른 매장에서는 이 거래처를 읽지 못한다
        assertThat(purchaseSupplierService.leadTimesOf(newStore(memberId, 2), List.of(learned))).isEmpty();
    }

    @Test
    void 입고_기록은_최근_10건만_보고_가운데가_둘이면_올린다() throws Exception {
        Long learned = registered("기록유통");
        Long item = inventoryItemRepository.save(InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, null, null)).getId();
        order(learned, item, at(D, 10), at(D.plusDays(1), 10));   // 가장 오래된 1일 (11번째라 빠진다)
        for (int i = 1; i <= 10; i++) {
            LocalDate day = D.plusDays(i * 5L);
            order(learned, item, at(day, 10), at(day.plusDays(i <= 5 ? 1 : 2), 10));   // 1일 다섯 번 · 2일 다섯 번
        }

        // 최근 10건 중앙값 = (1 + 2) / 2 = 1.5 → 2일 (모자라지 않게 올린다). 11건을 다 보면 1일이 된다
        assertThat(purchaseSupplierService.leadTimesOf(storeId, List.of(learned)).get(learned))
                .isEqualTo(new PurchaseLeadTime(2, PurchaseLeadTime.Source.RECEIPTS, 10));
    }

    private static Instant at(LocalDate day, int hour) {
        return LocalDateTime.of(day, java.time.LocalTime.of(hour, 0)).atZone(KST).toInstant();
    }

    /** 직접 발주 한 건 (줄 하나) + 도착 시각마다 입고 확정 한 줄 */
    private void order(Long supplierId, Long itemId, Instant orderedAt, Instant... arrivals) {
        PurchaseOrder order = purchaseOrderRepository.save(PurchaseOrder.manual(storeId, supplierId, new BigDecimal("10000"), null,
                orderedAt, null, null, "TEST:" + UUID.randomUUID()));
        PurchaseOrderItem line = purchaseOrderItemRepository.save(PurchaseOrderItem.ordered(storeId, order.getId(), itemId,
                BigDecimal.ONE, new BigDecimal("1000"), new BigDecimal("10000"), "우유 1L", null, "팩"));
        for (Instant arrivedAt : arrivals) {
            purchaseReceiptItemRepository.save(PurchaseReceiptItem.confirm(line, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO,
                    arrivedAt, null, arrivedAt, "TEST:" + UUID.randomUUID(), null));
        }
    }
}
