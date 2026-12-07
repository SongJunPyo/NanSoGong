package com.nansogong;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 실행기 결과 받기 · 반영 (#408): 주문서 만들기까지 한 뒤 실행기 토큰으로 결과를 보낸다.
 * 새벽곳간 주문 대기: 우유 B-3101 · OPT-B 9개 / 원두 B-5001 · OPT-A 10개, 상한 431,000
 */
class PurchaseCheckoutResultFlowTest extends PurchaseCheckoutTestBase {

    @Test
    void 주문서를_만들면_결제_기다림이_되고_빠진_줄은_닫고_그_품목을_다시_제안한다() throws Exception {
        Sent sent = checkout();

        result(sent, checkoutResult(sent, 428000, "B-5001")).andExpect(status().isOk());

        Map<String, Object> row = jdbc.queryForMap("SELECT exec_status, external_ref, result_summary->>'checkoutId' AS checkout FROM execution WHERE purchase_order_id = ?", sent.queueId());
        assertThat(row.get("exec_status")).isEqualTo("SUCCEEDED");
        assertThat(row.get("external_ref")).isEqualTo("CK-" + sent.queueId());
        assertThat(row.get("checkout")).isEqualTo("CK-" + sent.queueId());
        assertThat(jdbc.queryForObject("SELECT line_status FROM purchase_order_item WHERE purchase_order_item_id = ?", String.class, lineOf(sent.queueId(), beanId)))
                .isEqualTo("CLOSED_REMAINING");
        assertThat(jdbc.queryForObject("SELECT total_amount FROM purchase_order WHERE purchase_order_id = ?", BigDecimal.class, sent.queueId()))
                .isEqualByComparingTo("228000");
        user(get(orders + "/" + sent.queueId())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.checkout.state").value("AWAITING_PAYMENT"))
                .andExpect(jsonPath("$.checkout.checkoutUrl").value(FakeMallConnect.BROWSER_BASE_URL + "/order/checkout/CK-" + sent.queueId()))
                .andExpect(jsonPath("$.checkout.excludedItems[0].itemName").value("원두"));
        assertThat(AI.bodies).anyMatch(body -> body.contains("PURCHASE_SUGGEST"));
    }

    @Test
    void 같은_결과를_다시_보내면_200_다른_결과면_409_모양이_틀리면_400() throws Exception {
        Sent sent = checkout();
        Map<String, Object> ok = checkoutResult(sent, 428000, null);

        result(sent, ok).andExpect(status().isOk());
        result(sent, ok).andExpect(status().isOk());
        result(sent, failure(sent, "FAILED", "STEP_LIMIT")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RESULT_CONFLICT"));
        Map<String, Object> bad = new LinkedHashMap<>(ok);
        bad.put("status", "MAYBE");
        result(sent, bad).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        Map<String, Object> otherType = new LinkedHashMap<>(ok);
        otherType.put("type", "LIST_ORDERS");
        result(sent, otherType).andExpect(status().isBadRequest());
        // 다른 명령의 토큰은 필터에서 401
        mvc.perform(post("/executor/commands/" + java.util.UUID.randomUUID() + "/result").header("X-Command-Token", sent.token())
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(ok)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 승인_범위와_다르면_발주를_취소하고_모든_품목을_다시_제안한다() throws Exception {
        Sent sent = checkout();

        result(sent, failure(sent, "FAILED", "SCOPE_MISMATCH")).andExpect(status().isOk());

        assertThat(orderStatus(sent.queueId())).isEqualTo("CANCELED");
        assertThat(jdbc.queryForObject("SELECT exec_status FROM execution WHERE purchase_order_id = ?", String.class, sent.queueId())).isEqualTo("FAILED");
        assertThat(AI.bodies.stream().filter(body -> body.contains("PURCHASE_SUGGEST")).count()).isEqualTo(2);
    }

    @Test
    void Spring_대조에서_금액_상한을_넘으면_범위_불일치로_처리한다() throws Exception {
        Sent sent = checkout();

        result(sent, checkoutResult(sent, 431001, null)).andExpect(status().isOk());

        assertThat(orderStatus(sent.queueId())).isEqualTo("CANCELED");
        assertThat(jdbc.queryForObject("SELECT exec_status FROM execution WHERE purchase_order_id = ?", String.class, sent.queueId())).isEqualTo("FAILED");
    }

    @Test
    void 로그인이_필요하면_쇼핑몰_연결을_만료하고_주문_대기로_되돌린다() throws Exception {
        Sent sent = checkout();

        result(sent, failure(sent, "NEEDS_AUTH", "SESSION_EXPIRED")).andExpect(status().isOk());

        assertThat(orderStatus(sent.queueId())).isEqualTo("READY_TO_SEND");
        assertThat(jdbc.queryForObject("SELECT status FROM integration WHERE store_id = ? AND provider = 'SUPPLIER'", String.class, storeId)).isEqualTo("EXPIRED");
        user(get(orders + "/" + sent.queueId())).andExpect(jsonPath("$.checkout.state").value("FAILED"))
                .andExpect(jsonPath("$.checkout.message").value(org.hamcrest.Matchers.containsString("연결")));
    }

    @Test
    void 시간_상한으로_멈추면_주문_대기로_되돌리고_AI_작업을_닫는다() throws Exception {
        Sent sent = checkout();

        result(sent, failure(sent, "FAILED", "STEP_LIMIT")).andExpect(status().isOk());

        assertThat(orderStatus(sent.queueId())).isEqualTo("READY_TO_SEND");
        assertThat(jdbc.queryForObject("SELECT status FROM ai_job WHERE store_id = ? AND job_type = 'PURCHASE_EXECUTE'", String.class, storeId)).isEqualTo("FAILED");
        // 결과를 받은 명령의 mall-session 은 409
        mvc.perform(get("/executor/commands/" + sent.command().get("commandId").asString() + "/mall-session").header("X-Command-Token", sent.token()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COMMAND_FINISHED"));
    }

    @Test
    void 성공하면_AI_작업을_SUCCEEDED_로_닫는다() throws Exception {
        Sent sent = checkout();

        result(sent, checkoutResult(sent, 428000, null)).andExpect(status().isOk());

        assertThat(jdbc.queryForObject("SELECT status FROM ai_job WHERE store_id = ? AND job_type = 'PURCHASE_EXECUTE'", String.class, storeId)).isEqualTo("SUCCEEDED");
    }

    // ---- 결제 확인 (Task 8) ----

    @Test
    void 결제_확인은_LIST_ORDERS_를_보내고_결제된_주문이면_PAID_로_기록한다() throws Exception {
        Sent sent = checkout();
        result(sent, checkoutResult(sent, 428000, null)).andExpect(status().isOk());
        String checkoutId = "CK-" + sent.queueId();

        user(post(orders + "/payment-checks").contentType(MediaType.APPLICATION_JSON).content("{\"checkoutId\":\"" + checkoutId + "\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(sent.queueId()))
                .andExpect(jsonPath("$.checkout.state").value("CHECKING_PAYMENT"));

        Sent list = lastSent(sent.queueId());
        assertThat(list.command().get("type").asString()).isEqualTo("LIST_ORDERS");
        result(list, paidResult(list, checkoutId, 428000)).andExpect(status().isOk());

        Map<String, Object> row = jdbc.queryForMap("SELECT payment_status, paid_amount, paid_at, external_order_ref FROM purchase_order WHERE purchase_order_id = ?", sent.queueId());
        assertThat(row.get("payment_status")).isEqualTo("PAID");
        assertThat((BigDecimal) row.get("paid_amount")).isEqualByComparingTo("428000");
        assertThat(row.get("paid_at")).isNotNull();
        assertThat(row.get("external_order_ref")).isEqualTo("ORD-" + checkoutId);
        user(get(orders + "/" + sent.queueId())).andExpect(jsonPath("$.checkout.state").value("PAID"))
                .andExpect(jsonPath("$.paymentStatus").value("PAID"));
    }

    @Test
    void 결제_확인을_두_번_눌러도_명령은_하나_모르는_주문서는_404_남의_매장은_403() throws Exception {
        Sent sent = checkout();
        result(sent, checkoutResult(sent, 428000, null)).andExpect(status().isOk());
        String body = "{\"checkoutId\":\"CK-" + sent.queueId() + "\"}";

        user(post(orders + "/payment-checks").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isAccepted());
        user(post(orders + "/payment-checks").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isAccepted());

        assertThat(EXECUTOR.received.stream().filter(r -> JSON.readTree(r.body()).get("type").asString().equals("LIST_ORDERS")).count()).isEqualTo(1);
        user(post(orders + "/payment-checks").contentType(MediaType.APPLICATION_JSON).content("{\"checkoutId\":\"CK-NONE\"}")).andExpect(status().isNotFound());
        as(member(), post(orders + "/payment-checks").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
    }

    @Test
    void 결제_기다림_목록은_결제하지_않은_주문서만_준다() throws Exception {
        Sent sent = checkout();
        result(sent, checkoutResult(sent, 428000, null)).andExpect(status().isOk());

        user(get(orders + "/checkouts")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].checkout.checkoutId").value("CK-" + sent.queueId()));

        user(post(orders + "/payment-checks").contentType(MediaType.APPLICATION_JSON).content("{\"checkoutId\":\"CK-" + sent.queueId() + "\"}"));
        Sent list = lastSent(sent.queueId());
        result(list, paidResult(list, "CK-" + sent.queueId(), 428000)).andExpect(status().isOk());
        user(get(orders + "/checkouts")).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void 결제_확인_중_로그인이_필요하면_결제_기다림은_그대로고_재연결을_안내한다() throws Exception {
        Sent sent = checkout();
        result(sent, checkoutResult(sent, 428000, null)).andExpect(status().isOk());
        user(post(orders + "/payment-checks").contentType(MediaType.APPLICATION_JSON).content("{\"checkoutId\":\"CK-" + sent.queueId() + "\"}"));
        Sent list = lastSent(sent.queueId());

        result(list, failure(list, "NEEDS_AUTH", "AUTH_REQUIRED")).andExpect(status().isOk());

        assertThat(orderStatus(sent.queueId())).isEqualTo("REQUESTED");
        user(get(orders + "/" + sent.queueId())).andExpect(jsonPath("$.checkout.state").value("AWAITING_PAYMENT"))
                .andExpect(jsonPath("$.checkout.message").value(org.hamcrest.Matchers.containsString("연결")));
    }

    // ---- 결과 모양 확인 (리뷰 1) ----

    @Test
    void 주문서_결과의_모양이_계약과_다르면_400_이고_실행은_그대로다() throws Exception {
        Sent sent = checkout();
        Map<String, Object> ok = checkoutResult(sent, 428000, null);

        for (var broken : List.<java.util.function.Consumer<Map<String, Object>>>of(
                d -> d.remove("checkoutExpiresAt"),
                d -> d.put("checkoutExpiresAt", "내일"),
                d -> d.put("checkoutId", 12345),
                d -> d.put("checkoutId", " "),
                d -> d.put("totalAmount", 26000.5),
                d -> d.put("shippingFee", null),
                d -> d.put("items", List.of("B-3101")))) {
            Map<String, Object> body = new LinkedHashMap<>(ok);
            @SuppressWarnings("unchecked")
            Map<String, Object> data = new LinkedHashMap<>((Map<String, Object>) ok.get("data"));
            broken.accept(data);
            body.put("data", data);
            result(sent, body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        assertThat(jdbc.queryForObject("SELECT exec_status FROM execution WHERE purchase_order_id = ?", String.class, sent.queueId())).isEqualTo("RUNNING");
        result(sent, ok).andExpect(status().isOk());
    }

    @Test
    void 주문서_링크가_그_쇼핑몰_주소가_아니면_범위_불일치로_처리한다() throws Exception {
        Sent sent = checkout();
        Map<String, Object> body = checkoutResult(sent, 428000, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) body.get("data");
        data.put("checkoutUrl", "https://evil.example/order/checkout/CK-1");

        result(sent, body).andExpect(status().isOk());

        assertThat(orderStatus(sent.queueId())).isEqualTo("CANCELED");
    }
}
