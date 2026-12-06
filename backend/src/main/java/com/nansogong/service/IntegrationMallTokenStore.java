package com.nansogong.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * 쇼핑몰 연결 토큰 보관 (#465, #457 결정 11). Redis integration:mall-token:{storeId}:{mallKey} 에 암호문만 두고 TTL = 토큰 만료.
 * DB(integration.auth_ref)에는 이 위치(authRef)만 둔다. 원문은 로그 · 다른 저장소에 남기지 않는다.
 */
@Component
@RequiredArgsConstructor
public class IntegrationMallTokenStore {

    static final String KEY_PREFIX = "integration:mall-token:";
    static final String AUTH_REF_PREFIX = "redis:" + KEY_PREFIX;

    private final StringRedisTemplate redis;
    private final IntegrationTokenCipher cipher;

    public static String authRef(Long storeId, String mallKey) {
        return AUTH_REF_PREFIX + storeId + ":" + mallKey;
    }

    public static boolean isMallAuthRef(String authRef) {
        return authRef != null && authRef.startsWith(AUTH_REF_PREFIX);
    }

    private static String key(Long storeId, String mallKey) {
        return KEY_PREFIX + storeId + ":" + mallKey;
    }

    private static String aad(Long storeId, String mallKey) {
        return storeId + ":" + mallKey;
    }

    public void save(Long storeId, String mallKey, String accessToken, Instant expiresAt, Instant now) {
        Duration ttl = Duration.between(now, expiresAt);
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("이미 만료된 연결 토큰입니다");
        }
        redis.opsForValue().set(key(storeId, mallKey), cipher.encrypt(accessToken, aad(storeId, mallKey)), ttl);
    }

    /** 없으면 empty. 복호화할 수 없는 값(키가 바뀜 · 변조)은 지우고 empty → 사장님이 다시 연결한다 */
    public Optional<String> find(Long storeId, String mallKey) {
        String stored = redis.opsForValue().get(key(storeId, mallKey));
        if (stored == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(cipher.decrypt(stored, aad(storeId, mallKey)));
        } catch (IllegalStateException e) {
            redis.delete(key(storeId, mallKey));
            return Optional.empty();
        }
    }

    /** 암호화 키가 올바를 때만 true. false 면 쇼핑몰 연결 시작 · 콜백은 503 INTEGRATION_MALL_NOT_CONFIGURED */
    public boolean configured() {
        return cipher.configured();
    }

    public boolean exists(Long storeId, String mallKey) {
        return Boolean.TRUE.equals(redis.hasKey(key(storeId, mallKey)));
    }

    public void delete(Long storeId, String mallKey) {
        redis.delete(key(storeId, mallKey));
    }

    /** integration.auth_ref 로 지운다 (연결 끊기). 쇼핑몰 연결 위치가 아니면 아무것도 하지 않는다 */
    public void deleteByAuthRef(String authRef) {
        if (isMallAuthRef(authRef)) {
            redis.delete(authRef.substring("redis:".length()));
        }
    }
}
