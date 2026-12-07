package com.nansogong;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * [주문서 만들기] (#408): 주문 대기 → 실행 기록 · 명령 → 가짜 실행기가 CREATE_CHECKOUT 을 받는다.
 */
class PurchaseCheckoutFlowTest extends PurchaseCheckoutTestBase {

    @Test
    void 주문서_만들기는_실행기에_CREATE_CHECKOUT_을_보내고_발주는_REQUESTED_가_된다() throws Exception {
        connectSaebyeok();
        long queueId = saebyeokQueue();

        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.checkout.state").value("CREATING"));

        assertThat(EXECUTOR.received).hasSize(1);
        JsonNode command = JSON.readTree(EXECUTOR.received.get(0).body());
        assertThat(command.get("type").asString()).isEqualTo("CREATE_CHECKOUT");
        assertThat(command.get("storeId").asLong()).isEqualTo(storeId);
        JsonNode payload = command.get("payload");
        assertThat(payload.get("maxTotalAmount").asLong()).isEqualTo(431000);
        assertThat(payload.get("items")).hasSize(2);
        assertThat(payload.get("items").get(0).get("approvalId").isIntegralNumber()).isTrue();
        assertThat(payload.get("items").get(0).get("optionName").asString()).isEqualTo("기본");
        Long executionId = jdbc.queryForObject("SELECT execution_id FROM execution WHERE purchase_order_id = ? AND operation = 'PURCHASE_CHECKOUT'",
                Long.class, queueId);
        assertThat(payload.get("executionId").asLong()).isEqualTo(executionId);
        // 실행기가 받은 토큰으로 mall-session 을 부를 수 있다 (그 명령 · 매장 · 쇼핑몰)
        String token = EXECUTOR.received.get(0).token();
        mvc.perform(get("/executor/commands/" + command.get("commandId").asString() + "/mall-session").header("X-Command-Token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commandType").value("CREATE_CHECKOUT"))
                .andExpect(jsonPath("$.commandStoreId").value(storeId));
        String ctx = jdbc.queryForObject("SELECT runtime_context::text FROM execution WHERE execution_id = ?", String.class, executionId);
        assertThat(JsonPath.<String>read(ctx, "$.commands[0].dispatch")).isEqualTo("ACCEPTED");
        assertThat(JsonPath.<Integer>read(ctx, "$.commands[0].sendAttempts")).isEqualTo(1);
        assertThat(ctx).doesNotContain(token);
    }

    @Test
    void 두_번_눌러도_실행과_명령은_하나다() throws Exception {
        connectSaebyeok();
        long queueId = saebyeokQueue();

        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isCreated());
        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isOk())
                .andExpect(jsonPath("$.checkout.state").value("CREATING"));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM execution WHERE purchase_order_id = ?", Integer.class, queueId)).isEqualTo(1);
        assertThat(EXECUTOR.received).hasSize(1);
    }

    @Test
    void 쇼핑몰을_연결하지_않았으면_409_MALL_AUTH_REQUIRED_이고_주문_대기는_그대로다() throws Exception {
        long queueId = saebyeokQueue();

        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MALL_AUTH_REQUIRED"));

        assertThat(orderStatus(queueId)).isEqualTo("READY_TO_SEND");
        assertThat(EXECUTOR.received).isEmpty();
    }

    @Test
    void 실행기가_400_이면_주문서_실행은_실패하고_주문_대기로_돌아간다() throws Exception {
        connectSaebyeok();
        long queueId = saebyeokQueue();
        EXECUTOR.respond(400);

        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isCreated());

        assertThat(orderStatus(queueId)).isEqualTo("READY_TO_SEND");
        assertThat(jdbc.queryForObject("SELECT exec_status FROM execution WHERE purchase_order_id = ?", String.class, queueId)).isEqualTo("FAILED");
        user(get(orders + "/" + queueId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.checkout.state").value("FAILED"))
                .andExpect(jsonPath("$.checkout.message").isString());
    }

    @Test
    void 실행기가_꺼져_있으면_다시_보낼_차례로_남기고_발주는_REQUESTED_다() throws Exception {
        connectSaebyeok();
        long queueId = saebyeokQueue();
        EXECUTOR.respond(500);

        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isCreated());

        assertThat(orderStatus(queueId)).isEqualTo("REQUESTED");
        String ctx = jdbc.queryForObject("SELECT runtime_context::text FROM execution WHERE purchase_order_id = ?", String.class, queueId);
        assertThat(JsonPath.<String>read(ctx, "$.commands[0].dispatch")).isEqualTo("PENDING");
    }

    @Test
    void 다른_매장은_403_주문_대기가_아니면_409() throws Exception {
        connectSaebyeok();
        long queueId = saebyeokQueue();

        as(member(), post(orders + "/" + queueId + "/checkouts")).andExpect(status().isForbidden());
        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isCreated());
        // 이미 REQUESTED 인 발주는 진행 중 실행을 돌려준다. 끝난 · 다른 발주는 409
        jdbc.update("UPDATE execution SET exec_status = 'FAILED' WHERE purchase_order_id = ?", queueId);
        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isConflict());
        List<String> types = EXECUTOR.received.stream().map(r -> JSON.readTree(r.body()).get("type").asString()).toList();
        assertThat(types).containsExactly("CREATE_CHECKOUT");
        assertThat(UUID.fromString(JSON.readTree(EXECUTOR.received.get(0).body()).get("commandId").asString())).isNotNull();
    }
}
