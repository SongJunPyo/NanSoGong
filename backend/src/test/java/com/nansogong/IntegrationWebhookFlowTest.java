package com.nansogong;

import com.nansogong.service.IntegrationWebhookService;
import com.nansogong.service.IntegrationWebhookService.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 토스플레이스 웹훅 수신 1단계 (#353): 로그인 없이 받되 서명으로 확인 · 같은 이벤트는 한 번만 · 모르는 이벤트도 200.
 * 서명은 토스 문서대로 테스트에서 직접 만든다 (secret 은 src/test/resources/config/application.yml).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class IntegrationWebhookFlowTest {

    static final String SECRET = "test-webhook-secret";
    static final String URL = "/api/webhooks/tossplace";

    @Autowired WebApplicationContext context;
    @Autowired StringRedisTemplate redis;
    @Autowired IntegrationWebhookService webhookService;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void 서명이_맞으면_로그인_없이_200_같은_이벤트는_한_번만() throws Exception {
        String id = UUID.randomUUID().toString();
        String body = event(id, "catalog.item.created.v1");

        send(id, body, now(), null).andExpect(status().isOk());
        assertThat(redis.opsForValue().get("integration:webhook:tossplace:" + id)).isEqualTo("DONE");
        assertThat(redis.getExpire("integration:webhook:tossplace:" + id)).isGreaterThan(24 * 60 * 60L);   // 처리 중(5분)이 아니라 7일

        send(id, body, now(), null).andExpect(status().isOk());       // 토스 재시도: 다시 200
        String ts = now();
        assertThat(webhookService.receive(id, "d-3", ts, sign(ts, body), body.getBytes(StandardCharsets.UTF_8)))
                .isEqualTo(Result.DUPLICATE);
    }

    @Test
    void 같은_이벤트를_처리_중이면_409_로_답해_토스가_다시_보내게_한다() throws Exception {
        String id = UUID.randomUUID().toString();
        String body = event(id, "order.order.created.v1");
        redis.opsForValue().set("integration:webhook:tossplace:" + id, "PROCESSING:other-attempt", java.time.Duration.ofMinutes(5));

        send(id, body, now(), null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INTEGRATION_WEBHOOK_IN_PROGRESS"));
        assertThat(redis.opsForValue().get("integration:webhook:tossplace:" + id)).isEqualTo("PROCESSING:other-attempt");   // 앞의 처리 표시는 그대로

        redis.delete("integration:webhook:tossplace:" + id);           // 앞의 처리가 실패해 표시가 지워진 뒤
        send(id, body, now(), null).andExpect(status().isOk());       // 재전송은 다시 처리한다
    }

    @Test
    void 일단계_서버가_남긴_표시는_이미_받은_이벤트로_보고_200() throws Exception {
        String id = UUID.randomUUID().toString();
        String body = event(id, "catalog.item.created.v1");
        redis.opsForValue().set("integration:webhook:tossplace:" + id, "catalog.item.created.v1", java.time.Duration.ofDays(7));   // 1단계 값: 이벤트 종류

        String ts = now();
        assertThat(webhookService.receive(id, "d-1", ts, sign(ts, body), body.getBytes(StandardCharsets.UTF_8)))
                .isEqualTo(Result.DUPLICATE);
    }

    @Test
    void 모르는_이벤트도_200() throws Exception {
        String id = UUID.randomUUID().toString();
        send(id, event(id, "something.new.v9"), now(), null).andExpect(status().isOk());
    }

    @Test
    void 서명이_틀리거나_없거나_오래되면_401_이고_기록하지_않는다() throws Exception {
        String id = UUID.randomUUID().toString();
        String body = event(id, "order.order.created.v1");

        send(id, body, now(), "v1=" + "0".repeat(64))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INTEGRATION_WEBHOOK_INVALID_SIGNATURE"));
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body).header("x-toss-webhook-id", id))
                .andExpect(status().isUnauthorized());
        send(id, body, String.valueOf(Instant.now().minusSeconds(600).toEpochMilli()), null)
                .andExpect(status().isUnauthorized());

        assertThat(redis.hasKey("integration:webhook:tossplace:" + id)).isFalse();
    }

    @Test
    void 헤더와_본문_id_가_다르거나_JSON_이_아니면_400() throws Exception {
        String id = UUID.randomUUID().toString();
        send("other-id", event(id, "_test.v1"), now(), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INTEGRATION_WEBHOOK_INVALID_PAYLOAD"));
        send(id, "not json", now(), null).andExpect(status().isBadRequest());
        send(id, "{\"type\":\"_test.v1\"}", now(), null).andExpect(status().isBadRequest());   // id 없음
    }

    @Test
    void 본문이_1MB_를_넘으면_서명_확인_전에_413() throws Exception {
        String id = UUID.randomUUID().toString();
        String big = event(id, "_test.v1").replace("\"data\":{", "\"data\":{\"pad\":\"" + "a".repeat(1024 * 1024) + "\",");

        send(id, big, now(), null)          // 서명은 맞지만 크기에서 먼저 막는다
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("INTEGRATION_WEBHOOK_TOO_LARGE"));
        assertThat(redis.hasKey("integration:webhook:tossplace:" + id)).isFalse();
    }

    @Test
    void 열어_둔_것은_웹훅_POST_하나뿐() throws Exception {
        mvc.perform(post("/api/webhooks/other").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    private ResultActions send(String webhookId, String body, String timestamp, String signature) throws Exception {
        return mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body)
                .header("x-toss-webhook-id", webhookId)
                .header("x-toss-delivery-id", UUID.randomUUID().toString())
                .header("x-toss-timestamp", timestamp)
                .header("x-toss-signature", signature != null ? signature : sign(timestamp, body)));
    }

    private static String event(String id, String type) {
        return """
                {"id":"%s","type":"%s","createdAt":"2026-01-01T00:00:00.000Z","merchantId":42,"app":"nansogong","data":{"item":{"id":"1","title":"아메리카노"}}}
                """.formatted(id, type).strip();
    }

    private static String now() {
        return String.valueOf(Instant.now().toEpochMilli());
    }

    /** 토스 문서의 서명: "v1=" + hex(HMAC-SHA256(secret, "{timestamp}.{본문}")). 운영 코드와 따로 만든다 */
    private static String sign(String timestamp, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "v1=" + HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
    }
}
