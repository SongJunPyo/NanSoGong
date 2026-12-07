package com.nansogong.service;

import com.nansogong.dto.PurchaseCommandTokenClaims;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 명령 전용 토큰 (#465, #457 결정 8). Spring 이 실행기 명령을 보낼 때(#408) 명령마다 발급한다.
 * 실행기는 이 토큰으로 쇼핑몰 연결 토큰을 받고(/executor/commands/{id}/mall-session), AI 워커는 실행기 브라우저 도구를 부른다.
 * Redis purchase:command-token:{sha256(토큰)} = { commandId, storeId, mallKey, commandType, executionId, commandExpiresAt },
 * TTL = 명령 만료 + 10분 (contracts/executor 주고받기). 원문은 저장하지 않는다.
 * 한 명령의 토큰은 하나다 (#408): 실행기는 명령과 함께 받은 토큰으로만 브라우저 도구를 열어 주므로(contracts/browser-tools) AI 워커 · 재전송도 같은 토큰을 쓴다.
 * 그래서 원문을 Redis purchase:command:{commandId}:secret 에 암호문으로 둔다 (CREDENTIAL_ENCRYPTION_KEY, 같은 TTL. DB · 로그에는 두지 않는다).
 * "결과 받음"은 명령 키 purchase:command:{commandId}:finished 에 둔다.
 */
@Service
@RequiredArgsConstructor
public class PurchaseCommandTokenService {

    private static final String PREFIX = "purchase:command-token:";
    private static final String COMMAND_PREFIX = "purchase:command:";
    /** 토큰은 명령 만료 뒤에도 이만큼 쓸 수 있다 (실행기가 늦은 결과를 보고할 수 있게, contracts/executor 주고받기) */
    public static final Duration GRACE = Duration.ofMinutes(10);
    private static final Duration FINISHED_TTL = Duration.ofMinutes(30);
    /** 쇼핑몰 로그인이 필요한 실행기 명령 (contracts/executor). 그 밖의 종류로는 토큰을 발급 · 인정하지 않는다 (#496 리뷰 3) */
    static final Set<String> COMMAND_TYPES = Set.of("LOOKUP_PRODUCT", "SEARCH_PRODUCTS", "LIST_ORDERS", "CREATE_CHECKOUT");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final IntegrationTokenCipher cipher;

    /**
     * 토큰 원문을 돌려준다 (명령과 함께 실행기 · AI 워커에만 전달). 같은 명령에 다시 부르면 같은 토큰을 돌려준다.
     * @param executionId      주문서 실행 번호 (조회 명령은 null)
     * @param commandExpiresAt 명령 expiresAt. 토큰은 이 시각 + 10분까지 유효하다
     * @throws IllegalArgumentException 모르는 명령 종류이거나 토큰 유효 시간이 이미 지났을 때
     */
    public String issue(UUID commandId, Long storeId, String mallKey, String commandType, Long executionId, Instant commandExpiresAt) {
        if (!COMMAND_TYPES.contains(commandType)) {
            throw new IllegalArgumentException("명령 전용 토큰을 발급할 수 없는 명령 종류입니다");
        }
        Duration ttl = Duration.between(Instant.now(), commandExpiresAt.plus(GRACE));
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("이미 만료된 명령입니다");
        }
        String existing = secretOf(commandId);
        if (existing != null) {
            return existing;   // 같은 명령은 같은 토큰 (재전송 · AI 워커)
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("commandId", commandId.toString());
        claims.put("storeId", storeId);
        claims.put("mallKey", mallKey);
        claims.put("commandType", commandType);
        claims.put("executionId", executionId);
        claims.put("commandExpiresAt", commandExpiresAt.toString());
        redis.opsForValue().set(PREFIX + sha256(token), json.writeValueAsString(claims), ttl);
        if (cipher.configured()) {
            redis.opsForValue().set(COMMAND_PREFIX + commandId + ":secret", cipher.encrypt(token, "command:" + commandId), ttl);
        }
        return token;
    }

    /** 그 명령의 토큰 원문 (없거나 만료 · 복호화 실패면 null) */
    private String secretOf(UUID commandId) {
        String stored = redis.opsForValue().get(COMMAND_PREFIX + commandId + ":secret");
        if (stored == null || !cipher.configured()) {
            return null;
        }
        try {
            return cipher.decrypt(stored, "command:" + commandId);
        } catch (IllegalStateException e) {
            return null;
        }
    }

    /** 없음 · 만료 · 폐기 · 다른 명령의 토큰 · 모르는 명령 종류면 empty */
    public Optional<PurchaseCommandTokenClaims> verify(UUID commandId, String token) {
        if (commandId == null || token == null || token.isBlank() || token.length() > 200) {
            return Optional.empty();
        }
        String saved = redis.opsForValue().get(PREFIX + sha256(token));
        if (saved == null) {
            return Optional.empty();
        }
        try {
            JsonNode node = json.readTree(saved);
            JsonNode execution = node.get("executionId");
            JsonNode expires = node.get("commandExpiresAt");
            PurchaseCommandTokenClaims claims = new PurchaseCommandTokenClaims(UUID.fromString(node.get("commandId").asString()),
                    node.get("storeId").asLong(), node.get("mallKey").asString(), node.get("commandType").asString(),
                    execution == null || execution.isNull() ? null : execution.asLong(),
                    expires == null || expires.isNull() ? null : Instant.parse(expires.asString()));
            return claims.commandId().equals(commandId) && COMMAND_TYPES.contains(claims.commandType()) ? Optional.of(claims) : Optional.empty();
        } catch (JacksonException | IllegalArgumentException | NullPointerException e) {
            return Optional.empty();
        }
    }

    /**
     * 실행기 결과를 받았다고 표시한다 (#408). 그 뒤 mall-session 은 409 COMMAND_FINISHED, AI 워커 토큰 API 도 409.
     * 결과는 토큰이 살아 있을 때만 온다 (명령 만료 ≤ 발급 + 10분, 토큰 = 명령 만료 + 10분). 그래서 표시는 30분이면 그 명령의 모든 토큰보다 오래 남는다.
     */
    public void markFinished(UUID commandId) {
        redis.opsForValue().set(COMMAND_PREFIX + commandId + ":finished", "1", FINISHED_TTL);
    }

    public boolean isFinished(UUID commandId) {
        return Boolean.TRUE.equals(redis.hasKey(COMMAND_PREFIX + commandId + ":finished"));
    }

    /** 토큰 하나를 더는 쓰지 못하게 지운다 */
    public void revoke(String token) {
        if (token != null && !token.isBlank()) {
            redis.delete(PREFIX + sha256(token));
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
