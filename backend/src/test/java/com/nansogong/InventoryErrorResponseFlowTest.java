package com.nansogong;

import com.nansogong.model.InventoryItem;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 재고 API 실패 응답이 { code, message } 모양인지 확인한다 (InventoryExceptionHandler, #110).
 * 상태 코드 자체는 기존 흐름 테스트가 보고, 여기서는 화면이 읽는 code · message 를 본다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class InventoryErrorResponseFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;

    MockMvc mockMvc;
    Long memberId, storeId, itemId;
    String itemsUrl, itemUrl;

    /** 초기 재고 기준 시각: 사흘 전 정각 */
    final Instant t0 = Instant.now().minus(Duration.ofDays(3)).truncatedTo(ChronoUnit.HOURS);

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId);
        itemId = newItem(storeId, "우유");
        itemsUrl = "/api/stores/" + storeId + "/inventory-items";
        itemUrl = itemsUrl + "/" + itemId;
    }

    private Long newMember() {
        return memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner) {
        return storeRepository.save(Store.create(owner, "%09d1".formatted(owner), "테스트카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    private Long newItem(Long store, String name) {
        return inventoryItemRepository.save(
                InventoryItem.create(store, name, ItemType.INGREDIENT, null, ItemUnit.ML, "팩", new BigDecimal("1000"))).getId();
    }

    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }

    private ResultActions postJson(String url, String body) throws Exception {
        return call(post(url).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String kst(Instant at) {
        return at.atOffset(ZoneOffset.ofHours(9)).toString();
    }

    private ResultActions postInitial(String url, Instant at) throws Exception {
        return postJson(url + "/initial-stock", """
                {"countedQty": 1000, "countedAt": "%s"}
                """.formatted(kst(at)));
    }

    private ResultActions postAdjustment(String type, String qty, Instant at) throws Exception {
        return postJson(itemUrl + "/stock-adjustments", """
                {"type": "%s", "qty": %s, "occurredAt": "%s"}
                """.formatted(type, qty, kst(at)));
    }

    private static void expectError(ResultActions result, String code, String message) throws Exception {
        result.andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").value(message));
    }

    @Test
    void 초기_재고를_두_번_넣으면_409_CONFLICT_와_서버_사유_문구() throws Exception {
        postInitial(itemUrl, t0).andExpect(status().isCreated());

        expectError(postInitial(itemUrl, t0.plus(Duration.ofHours(1))).andExpect(status().isConflict()),
                "CONFLICT", "초기 재고가 이미 있습니다. 수량을 고치려면 실사를 등록하세요: " + itemId);
    }

    @Test
    void 같은_이름의_품목을_또_등록하면_409_CONFLICT() throws Exception {
        expectError(postJson(itemsUrl, """
                {"name": "우유", "itemType": "INGREDIENT", "unit": "ML"}
                """).andExpect(status().isConflict()), "CONFLICT", "같은 이름의 사용 중인 품목이 있습니다: 우유");
    }

    @Test
    void 업무_검증에_걸리면_400_INVALID_REQUEST_와_서버_사유_문구() throws Exception {
        postInitial(itemUrl, t0).andExpect(status().isCreated());

        postAdjustment("DISPOSAL", "100", Instant.now().plus(Duration.ofHours(1)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value(containsString("미래일 수 없습니다")));
    }

    @Test
    void Valid_실패는_400_과_첫_번째_칸_이름() throws Exception {
        postInitial(itemUrl, t0).andExpect(status().isCreated());

        expectError(postAdjustment("DISPOSAL", "0", t0.plus(Duration.ofHours(1))).andExpect(status().isBadRequest()),
                "INVALID_REQUEST", "입력값을 확인해 주세요: qty");
    }

    @Test
    void 형식이_틀린_요청은_400_INVALID_REQUEST() throws Exception {
        postInitial(itemUrl, t0).andExpect(status().isCreated());

        // enum 에 없는 값 (판매는 사장님이 직접 등록하는 종류가 아님)
        expectError(postAdjustment("SALE", "100", t0.plus(Duration.ofHours(1))).andExpect(status().isBadRequest()),
                "INVALID_REQUEST", "입력값을 확인해 주세요");
        // JSON 이 깨짐
        expectError(postJson(itemUrl + "/stock-adjustments", "{\"type\": ").andExpect(status().isBadRequest()),
                "INVALID_REQUEST", "입력값을 확인해 주세요");
        // 쿼리 값 형식
        expectError(call(get(itemUrl + "/stock").param("at", "abc")).andExpect(status().isBadRequest()),
                "INVALID_REQUEST", "입력값을 확인해 주세요");
        expectError(call(get(itemsUrl + "/stocks").param("status", "WRONG")).andExpect(status().isBadRequest()),
                "INVALID_REQUEST", "입력값을 확인해 주세요");
        // 경로 값 형식 (품목 화면 컨트롤러)
        expectError(call(get(itemsUrl + "/abc")).andExpect(status().isBadRequest()),
                "INVALID_REQUEST", "입력값을 확인해 주세요");
    }

    @Test
    void 남의_매장이면_403_FORBIDDEN() throws Exception {
        Long otherStore = newStore(newMember());
        String otherItem = "/api/stores/" + otherStore + "/inventory-items/" + newItem(otherStore, "원두");

        expectError(call(get(otherItem + "/stock")).andExpect(status().isForbidden()),
                "FORBIDDEN", "내 매장만 조회하거나 수정할 수 있어요");
        expectError(call(get("/api/stores/" + otherStore + "/inventory-items")).andExpect(status().isForbidden()),
                "FORBIDDEN", "내 매장만 조회하거나 수정할 수 있어요");
    }

    @Test
    void 없는_품목이나_다른_매장_품목이면_404_NOT_FOUND() throws Exception {
        expectError(call(get(itemsUrl + "/999999999")).andExpect(status().isNotFound()),
                "NOT_FOUND", "품목을 찾을 수 없습니다: 999999999");

        // 내 매장 URL 에 다른 매장 품목 번호
        Long otherItemId = newItem(newStore(newMember()), "원두");
        expectError(call(get(itemsUrl + "/" + otherItemId + "/stock")).andExpect(status().isNotFound()),
                "NOT_FOUND", "품목을 찾을 수 없습니다: " + otherItemId);
    }

    @Test
    void 다른_도메인_API_오류는_이_변환기를_타지_않는다() throws Exception {
        // 매출 입출금(SalesCashflowController)은 재고 변환기 대상이 아니라 { code, message } 본문이 없다
        Long otherStore = newStore(newMember());
        String body = call(get("/api/stores/" + otherStore + "/sales/cashflow")
                .param("from", "2026-11-01").param("to", "2026-11-02"))
                .andExpect(status().isForbidden())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("\"code\"");
    }
}
