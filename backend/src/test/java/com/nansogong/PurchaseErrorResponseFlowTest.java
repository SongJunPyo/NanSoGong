package com.nansogong;

import com.jayway.jsonpath.JsonPath;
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

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 발주 · 입고 API 실패 응답이 { code, message } 모양인지 확인한다 (PurchaseExceptionHandler, #110).
 * 상태 코드 자체는 PurchaseReceiptFlowTest 가 보고, 여기서는 화면이 읽는 code · message 를 본다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PurchaseErrorResponseFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;

    MockMvc mockMvc;
    Long memberId, storeId, milkId;
    String ordersUrl;

    final Instant t0 = Instant.now().minus(Duration.ofDays(3)).truncatedTo(ChronoUnit.HOURS);

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId);
        milkId = inventoryItemRepository.save(
                InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, "팩", new BigDecimal("1000"))).getId();
        ordersUrl = "/api/stores/" + storeId + "/purchase-orders";
    }

    private Long newMember() {
        return memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner) {
        return storeRepository.save(Store.create(owner, "%09d1".formatted(owner), "테스트카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }

    private String kst(Instant at) {
        return at.atOffset(ZoneOffset.ofHours(9)).toString();
    }

    /** 우유 qty 팩 직접 발주 → 발주 번호 */
    private Long milkOrder(String qty) throws Exception {
        String body = call(post(ordersUrl).header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"supplierName": "○○유통", "orderedAt": "%s",
                         "lines": [{"itemId": %d, "quantity": %s, "unitPrice": 2500, "productName": "서울우유 1L"}]}
                        """.formatted(kst(t0), milkId, qty)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private Long lineId(Long orderId) throws Exception {
        String body = call(get(ordersUrl + "/" + orderId)).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.lines[0].id")).longValue();
    }

    private ResultActions postReceipt(Long orderId, String key, String linesJson) throws Exception {
        return call(post(ordersUrl + "/" + orderId + "/receipts").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"lines\": " + linesJson + "}"));
    }

    /** 줄 하나 정상 입고 JSON (파손 · 오배송 0) */
    private String receiptLine(Long lineId, String qty) {
        return """
                [{"purchaseOrderItemId": %d, "arrivedQty": %s, "normalQty": %s, "arrivedAt": "%s"}]
                """.formatted(lineId, qty, qty, kst(t0.plus(Duration.ofHours(1))));
    }

    private static void expectError(ResultActions result, String code, String message) throws Exception {
        result.andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").value(message));
    }

    @Test
    void 남은_수량보다_많이_입고하면_400_INVALID_REQUEST_와_서버_사유_문구() throws Exception {
        Long orderId = milkOrder("2");
        Long lineId = lineId(orderId);

        expectError(postReceipt(orderId, UUID.randomUUID().toString(), receiptLine(lineId, "3"))
                        .andExpect(status().isBadRequest()),
                "INVALID_REQUEST", "남은 수량(2)보다 많이 받을 수 없습니다: 줄 " + lineId);
    }

    @Test
    void Valid_실패는_400_과_첫_번째_칸_이름() throws Exception {
        Long orderId = milkOrder("2");

        expectError(postReceipt(orderId, UUID.randomUUID().toString(), "[]").andExpect(status().isBadRequest()),
                "INVALID_REQUEST", "입력값을 확인해 주세요: lines");
        // 줄 안의 칸은 경로째 알려 준다
        expectError(postReceipt(orderId, UUID.randomUUID().toString(), """
                        [{"purchaseOrderItemId": %d, "arrivedQty": 1, "normalQty": -1}]
                        """.formatted(lineId(orderId))).andExpect(status().isBadRequest()),
                "INVALID_REQUEST", "입력값을 확인해 주세요: lines[0].normalQty");
    }

    @Test
    void 형식이_틀린_요청은_400_INVALID_REQUEST() throws Exception {
        expectError(call(get(ordersUrl).param("status", "WRONG")).andExpect(status().isBadRequest()),
                "INVALID_REQUEST", "입력값을 확인해 주세요");
        expectError(call(get(ordersUrl + "/abc")).andExpect(status().isBadRequest()),
                "INVALID_REQUEST", "입력값을 확인해 주세요");
    }

    @Test
    void 없는_발주면_404_NOT_FOUND() throws Exception {
        expectError(call(get(ordersUrl + "/999999999")).andExpect(status().isNotFound()),
                "NOT_FOUND", "발주를 찾을 수 없습니다: 999999999");
        expectError(postReceipt(999999999L, UUID.randomUUID().toString(), receiptLine(1L, "1"))
                        .andExpect(status().isNotFound()),
                "NOT_FOUND", "발주를 찾을 수 없습니다: 999999999");
    }

    @Test
    void 남의_매장이면_403_FORBIDDEN() throws Exception {
        Long otherStore = newStore(newMember());

        expectError(call(get("/api/stores/" + otherStore + "/purchase-orders")).andExpect(status().isForbidden()),
                "FORBIDDEN", "내 매장만 조회하거나 수정할 수 있어요");
    }

    @Test
    void 같은_키로_다른_수량을_입고_확정하면_409_CONFLICT() throws Exception {
        Long orderId = milkOrder("3");
        Long lineId = lineId(orderId);
        String key = UUID.randomUUID().toString();
        postReceipt(orderId, key, receiptLine(lineId, "1")).andExpect(status().isCreated());

        expectError(postReceipt(orderId, key, receiptLine(lineId, "2")).andExpect(status().isConflict()),
                "CONFLICT", "Idempotency-Key 가 다른 수량의 입고 확정에 이미 쓰였습니다");
    }
}
