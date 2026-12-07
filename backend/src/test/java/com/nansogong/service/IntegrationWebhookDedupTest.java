package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.common.AppProperties;
import com.nansogong.exception.IntegrationWebhookException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 토스플레이스 웹훅 중복 표시 (#353): 처리가 실패하면 표시를 지워 재전송을 다시 처리한다 (#360 리뷰).
 * 끝남 · 지우기는 표시가 아직 그 시도의 토큰일 때만 한다 (#425 리뷰). Redis 는 Testcontainers.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class IntegrationWebhookDedupTest {

    static final String SECRET = "test-webhook-secret";
    static final Instant NOW = Instant.parse("2026-12-04T00:00:00Z");

    @Autowired StringRedisTemplate redis;

    @Test
    void 처리가_실패하면_표시를_지우고_503() {
        String id = UUID.randomUUID().toString();
        byte[] body = ("{\"id\":\"" + id + "\",\"type\":\"_test.v1\"}").getBytes(StandardCharsets.UTF_8);
        var service = new IntegrationWebhookService(props(), redis, JsonMapper.builder().build(), null, Clock.fixed(NOW, ZoneOffset.UTC)) {
            @Override
            void handle(String type, String eventId, String deliveryId, String merchantId, JsonNode event) {
                throw new IllegalStateException("처리 실패");
            }
        };

        String ts = String.valueOf(NOW.toEpochMilli());
        assertThatThrownBy(() -> service.receive(id, "d1", ts, IntegrationWebhookSignature.sign(SECRET, ts, body), body))
                .isInstanceOf(IntegrationWebhookException.class)
                .satisfies(e -> assertThat(((IntegrationWebhookException) e).getStatusCode().value()).isEqualTo(503));
        assertThat(redis.hasKey(IntegrationWebhookService.DEDUP_KEY_PREFIX + id)).isFalse();
    }

    @Test
    void 표시가_다른_시도의_것이면_끝남으로_바꾸지도_지우지도_않는다() {
        String key = IntegrationWebhookService.DEDUP_KEY_PREFIX + UUID.randomUUID();
        String mine = IntegrationWebhookService.PROCESSING + "mine";
        String newer = IntegrationWebhookService.PROCESSING + "newer";
        redis.opsForValue().set(key, newer, Duration.ofMinutes(5));   // 내 표시가 5분 지나 사라진 뒤 재전송이 다시 잡았다

        assertThat(redis.execute(IntegrationWebhookService.RELEASE, List.of(key), mine)).isZero();
        assertThat(redis.execute(IntegrationWebhookService.FINISH, List.of(key), mine, IntegrationWebhookService.DONE, "604800")).isZero();
        assertThat(redis.opsForValue().get(key)).isEqualTo(newer);

        assertThat(redis.execute(IntegrationWebhookService.FINISH, List.of(key), newer, IntegrationWebhookService.DONE, "604800")).isEqualTo(1L);
        assertThat(redis.opsForValue().get(key)).isEqualTo(IntegrationWebhookService.DONE);
        assertThat(redis.getExpire(key)).isGreaterThan(24 * 60 * 60L);
    }

    private static AppProperties props() {
        return new AppProperties(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                new AppProperties.Sales(false), new AppProperties.Tossplace(SECRET));
    }
}
