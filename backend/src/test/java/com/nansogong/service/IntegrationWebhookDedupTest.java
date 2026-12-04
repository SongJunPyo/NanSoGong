package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.exception.IntegrationWebhookException;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 토스플레이스 웹훅 중복 표시 (#353, #360 리뷰): 처리가 실패하면 표시를 지워 재전송을 다시 처리한다 */
class IntegrationWebhookDedupTest {

    static final String SECRET = "test-webhook-secret";
    static final Instant NOW = Instant.parse("2026-12-04T00:00:00Z");
    static final byte[] BODY = "{\"id\":\"w1\",\"type\":\"_test.v1\"}".getBytes(StandardCharsets.UTF_8);
    static final String KEY = IntegrationWebhookService.DEDUP_KEY_PREFIX + "w1";

    @SuppressWarnings("unchecked")
    final ValueOperations<String, String> ops = mock(ValueOperations.class);
    final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    @Test
    void 처리가_실패하면_표시를_지우고_DONE_을_남기지_않는다() {
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(KEY, IntegrationWebhookService.PROCESSING, IntegrationWebhookService.PROCESSING_TTL)).thenReturn(true);
        var service = new IntegrationWebhookService(props(), redis, JsonMapper.builder().build(), null, Clock.fixed(NOW, ZoneOffset.UTC)) {
            @Override
            void handle(String type, String id, String deliveryId, String merchantId, JsonNode event) {
                throw new IllegalStateException("처리 실패");
            }
        };

        String ts = String.valueOf(NOW.toEpochMilli());
        assertThatThrownBy(() -> service.receive("w1", "d1", ts, IntegrationWebhookSignature.sign(SECRET, ts, BODY), BODY))
                .isInstanceOf(IntegrationWebhookException.class)
                .satisfies(e -> assertThat(((IntegrationWebhookException) e).getStatusCode().value()).isEqualTo(503));
        verify(redis).delete(KEY);
        verify(ops, never()).set(anyString(), anyString(), any(java.time.Duration.class));
    }

    private static AppProperties props() {
        return new AppProperties(null, null, null, null, null, null, null, null, null, null, null, null,
                new AppProperties.Tossplace(SECRET));
    }
}
