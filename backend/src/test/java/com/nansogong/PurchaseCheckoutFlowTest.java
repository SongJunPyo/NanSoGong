package com.nansogong;

import com.jayway.jsonpath.JsonPath;
import com.nansogong.service.AgentJobExpireJob;
import com.nansogong.service.PurchaseCommandTokenService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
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

    @Autowired PurchaseCommandTokenService commandTokens;
    @Autowired AgentJobExpireJob agentJobExpireJob;

    @Test
    void 주문서_만들기는_실행기에_CREATE_CHECKOUT_을_보내고_발주는_REQUESTED_가_된다() throws Exception {
        connectSaebyeok();
        long queueId = saebyeokQueue();

        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.checkout.state").value("CREATING"));
        // 발주 목록(발주 현황)에도 주문서 상태가 실린다 (결제 대기와 만드는 중을 나눠 보여 주려고)
        user(get(orders + "?status=REQUESTED")).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[?(@.id == %s)].checkoutState", queueId).value(org.hamcrest.Matchers.contains("CREATING")))
                .andExpect(jsonPath("$.content[?(@.id == %s)].sendStatus", queueId).value(org.hamcrest.Matchers.contains((Object) null)));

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

    // ---- 주문서 AI 작업 · 워커 토큰 (Task 6) ----

    @Test
    void 실행기가_받으면_주문서_AI_작업을_시작하고_명령에_작업_번호를_남긴다() throws Exception {
        connectSaebyeok();
        long queueId = saebyeokQueue();

        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isCreated());

        String commandId = JSON.readTree(EXECUTOR.received.get(0).body()).get("commandId").asString();
        Map<String, Object> job = jdbc.queryForMap("SELECT ai_job_id, job_type, request_params->>'commandId' AS command_id, execution_id, status FROM ai_job WHERE store_id = ? AND job_type = 'PURCHASE_EXECUTE'", storeId);
        assertThat(job.get("command_id")).isEqualTo(commandId);
        assertThat(job.get("execution_id")).isNotNull();
        assertThat(AI.bodies).anyMatch(body -> body.contains(commandId) && body.contains("PURCHASE_EXECUTE"));
        JsonNode submitted = AI.bodies.stream().map(JSON::readTree).filter(b -> "PURCHASE_EXECUTE".equals(b.get("jobType").asString())).findFirst().orElseThrow();
        JsonNode params = JSON.readTree(java.nio.file.Files.readString(java.nio.file.Path.of("../contracts/purchase-execute/job.params.json")));
        assertThat(keys(submitted.get("input"))).isEqualTo(keys(params));
        String ctx = jdbc.queryForObject("SELECT runtime_context::text FROM execution WHERE purchase_order_id = ?", String.class, queueId);
        assertThat(JsonPath.<Number>read(ctx, "$.commands[0].jobId").longValue()).isEqualTo(((Number) job.get("ai_job_id")).longValue());
    }

    @Test
    void 워커_토큰_API_는_명령_본문과_그_명령_토큰을_준다() throws Exception {
        connectSaebyeok();
        long queueId = saebyeokQueue();
        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isCreated());
        String commandId = JSON.readTree(EXECUTOR.received.get(0).body()).get("commandId").asString();
        long jobId = jdbc.queryForObject("SELECT ai_job_id FROM ai_job WHERE store_id = ? AND job_type = 'PURCHASE_EXECUTE'", Long.class, storeId);

        String body = mvc.perform(get("/internal/ai-jobs/" + jobId + "/commands/" + commandId + "/token").header("X-Internal-Token", "test-internal-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commandId").value(commandId))
                .andExpect(jsonPath("$.command.type").value("CREATE_CHECKOUT"))
                .andExpect(jsonPath("$.command.payload.items.length()").value(2))
                .andExpect(jsonPath("$.expiresAt").isString())
                .andReturn().getResponse().getContentAsString();
        JsonNode contract = JSON.readTree(java.nio.file.Files.readString(java.nio.file.Path.of("../contracts/purchase-execute/token.response.json")));
        assertThat(keys(JSON.readTree(body))).isEqualTo(keys(contract));
        assertThat(keys(JSON.readTree(body).get("command"))).isEqualTo(keys(contract.get("command")));
        // expiresAt 은 토큰 만료 = 명령 expiresAt + 10분 (contracts/purchase-execute)
        OffsetDateTime commandExpires = OffsetDateTime.parse(JSON.readTree(body).get("command").get("expiresAt").asString());
        assertThat(OffsetDateTime.parse(JSON.readTree(body).get("expiresAt").asString()).toInstant())
                .isEqualTo(commandExpires.toInstant().plus(java.time.Duration.ofMinutes(10)));
        String workerToken = JSON.readTree(body).get("commandToken").asString();
        // 실행기는 명령과 함께 받은 토큰으로만 브라우저 도구를 열어 준다 → 워커는 같은 토큰을 받아야 한다 (contracts/browser-tools)
        assertThat(workerToken).isEqualTo(EXECUTOR.received.get(0).token());
        assertThat(jdbc.queryForObject("SELECT runtime_context::text FROM execution WHERE purchase_order_id = ?", String.class, queueId)).doesNotContain(workerToken);
        mvc.perform(get("/executor/commands/" + commandId + "/mall-session").header("X-Command-Token", workerToken)).andExpect(status().isOk());

        // 다른 명령 · 사용자 토큰은 안 된다
        mvc.perform(get("/internal/ai-jobs/" + jobId + "/commands/" + UUID.randomUUID() + "/token").header("X-Internal-Token", "test-internal-token"))
                .andExpect(status().isNotFound());
        // 결과를 받은 명령은 409
        commandTokens.markFinished(UUID.fromString(commandId));
        mvc.perform(get("/internal/ai-jobs/" + jobId + "/commands/" + commandId + "/token").header("X-Internal-Token", "test-internal-token"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COMMAND_FINISHED"));
    }

    @Test
    void 주문서_AI_작업도_기한이_지나면_시간_초과로_닫힌다() throws Exception {
        connectSaebyeok();
        long queueId = saebyeokQueue();
        user(post(orders + "/" + queueId + "/checkouts")).andExpect(status().isCreated());
        jdbc.update("UPDATE ai_job SET expires_at = now() - interval '1 minute' WHERE store_id = ? AND job_type = 'PURCHASE_EXECUTE'", storeId);

        agentJobExpireJob.expireOverdue(Instant.now());

        Map<String, Object> job = jdbc.queryForMap("SELECT status, error_code FROM ai_job WHERE store_id = ? AND job_type = 'PURCHASE_EXECUTE'", storeId);
        assertThat(job.get("status")).isEqualTo("FAILED");
        assertThat(job.get("error_code")).isEqualTo("TIMED_OUT");
    }

    private static java.util.Set<String> keys(JsonNode node) {
        java.util.Set<String> keys = new java.util.TreeSet<>();
        node.propertyNames().forEach(keys::add);
        return keys;
    }
}
