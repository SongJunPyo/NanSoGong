package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.exception.IntegrationWebhookException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 토스플레이스 웹훅 서명 · 칸 구조 (#353). DB · Redis 없이 */
class IntegrationWebhookSignatureTest {

    static final String SECRET = "test-webhook-secret";
    static final Instant NOW = Instant.parse("2026-12-03T00:00:00Z");
    static final byte[] BODY = "{\"id\":\"w1\",\"type\":\"_test.v1\"}".getBytes(StandardCharsets.UTF_8);

    @Test
    void 같은_secret_시각_본문으로_만든_서명만_맞다() {
        String ts = String.valueOf(NOW.toEpochMilli());
        String sig = IntegrationWebhookSignature.sign(SECRET, ts, BODY);

        assertThat(sig).startsWith("v1=").hasSize(3 + 64);
        assertThat(IntegrationWebhookSignature.verify(SECRET, ts, sig, BODY, NOW)).isTrue();
        assertThat(IntegrationWebhookSignature.verify(SECRET, ts, sig.toUpperCase().replace("V1=", "v1="), BODY, NOW)).isTrue();   // hex 대소문자
        assertThat(IntegrationWebhookSignature.verify("other", ts, sig, BODY, NOW)).isFalse();
        assertThat(IntegrationWebhookSignature.verify(SECRET, ts, sig, "{}".getBytes(StandardCharsets.UTF_8), NOW)).isFalse();
        assertThat(IntegrationWebhookSignature.verify(SECRET, String.valueOf(NOW.toEpochMilli() + 1), sig, BODY, NOW)).isFalse();
        assertThat(IntegrationWebhookSignature.verify(SECRET, ts, "v1=00" + sig.substring(5), BODY, NOW)).isFalse();
        assertThat(IntegrationWebhookSignature.verify(SECRET, ts, sig.substring(3), BODY, NOW)).isFalse();   // v1= 없음
        assertThat(IntegrationWebhookSignature.verify(SECRET, ts, "v0=abc, " + sig, BODY, NOW)).isTrue();     // 여러 개 중 하나
    }

    @Test
    void 시각은_앞뒤_5분까지만_받는다() {
        Instant sent = NOW.minus(IntegrationWebhookSignature.TOLERANCE);
        String ts = String.valueOf(sent.toEpochMilli());
        String sig = IntegrationWebhookSignature.sign(SECRET, ts, BODY);
        assertThat(IntegrationWebhookSignature.verify(SECRET, ts, sig, BODY, NOW)).isTrue();
        assertThat(IntegrationWebhookSignature.verify(SECRET, ts, sig, BODY, NOW.plusMillis(1))).isFalse();

        String future = String.valueOf(NOW.plus(IntegrationWebhookSignature.TOLERANCE).plusMillis(1).toEpochMilli());
        assertThat(IntegrationWebhookSignature.verify(SECRET, future, IntegrationWebhookSignature.sign(SECRET, future, BODY), BODY, NOW)).isFalse();
    }

    @Test
    void 헤더가_없거나_숫자가_아니면_틀린_서명() {
        String ts = String.valueOf(NOW.toEpochMilli());
        String sig = IntegrationWebhookSignature.sign(SECRET, ts, BODY);
        assertThat(IntegrationWebhookSignature.verify(SECRET, null, sig, BODY, NOW)).isFalse();
        assertThat(IntegrationWebhookSignature.verify(SECRET, ts, null, BODY, NOW)).isFalse();
        assertThat(IntegrationWebhookSignature.verify(SECRET, "abc", sig, BODY, NOW)).isFalse();
        assertThat(IntegrationWebhookSignature.verify("", ts, sig, BODY, NOW)).isFalse();
    }

    @Test
    void 칸_구조는_값_없이_이름만() {
        var node = JsonMapper.builder().build().readTree("""
                {"id":"w1","merchantId":42,"data":{"item":{"title":"아메리카노","price":4500,
                 "options":[{"name":"샷","price":500},{"name":"시럽","extra":true}],"tags":[]},"meta":{}}}
                """);

        assertThat(IntegrationWebhookService.shape(node)).containsExactly(
                "data.item.options[].extra", "data.item.options[].name", "data.item.options[].price",
                "data.item.price", "data.item.tags[]", "data.item.title", "data.meta{}", "id", "merchantId");
        assertThat(String.join(",", IntegrationWebhookService.shape(node))).doesNotContain("아메리카노", "4500");
    }

    @Test
    void 본문은_1MB_까지만_읽는다() throws Exception {
        var service = new IntegrationWebhookService(props(SECRET), null, JsonMapper.builder().build(), null);
        int max = IntegrationWebhookService.MAX_BODY_BYTES;

        assertThat(service.readBody(max, new java.io.ByteArrayInputStream(new byte[max]))).hasSize(max);
        assertThat(service.readBody(-1, new java.io.ByteArrayInputStream(BODY))).isEqualTo(BODY);     // 길이 없음(chunked)
        assertThatThrownBy(() -> service.readBody(max + 1L, new java.io.ByteArrayInputStream(new byte[0])))   // 길이만 보고 막음
                .isInstanceOf(IntegrationWebhookException.class)
                .satisfies(e -> assertThat(((IntegrationWebhookException) e).getStatusCode().value()).isEqualTo(413));
        assertThatThrownBy(() -> service.readBody(-1, new java.io.ByteArrayInputStream(new byte[max + 1])))  // 길이 없으면 읽으면서 셈
                .isInstanceOf(IntegrationWebhookException.class);
    }

    @Test
    void secret_이_없으면_503() {
        var service = new IntegrationWebhookService(props(null), null, JsonMapper.builder().build(), null);

        assertThatThrownBy(() -> service.receive("w1", "d1", "1", "v1=00", BODY))
                .isInstanceOf(IntegrationWebhookException.class)
                .satisfies(e -> assertThat(((IntegrationWebhookException) e).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    private static AppProperties props(String secret) {
        return new AppProperties(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                new AppProperties.Sales(false), new AppProperties.Tossplace(secret));
    }
}
