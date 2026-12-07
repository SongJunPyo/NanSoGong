package com.nansogong.service;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Redis 에 닿지 못하면 제한을 건너뛰고 로그인은 허용한다 (fail-open, #533) */
class AuthFailureLimiterTest {

    @Test
    void redisFailureLetsTheAttemptThrough() {
        var redis = mock(StringRedisTemplate.class);
        var credentials = mock(AuthCredentialService.class);
        when(credentials.fingerprint(anyString(), anyString())).thenReturn("fingerprint");
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new RedisConnectionFailureException("down"));
        var limiter = new AuthFailureLimiter(redis, credentials);

        assertThatCode(() -> {
            var attempt = limiter.begin("login", "someone");
            attempt.failed();
            attempt.passed();
        }).doesNotThrowAnyException();
    }
}
