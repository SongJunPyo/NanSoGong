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
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 명령 전용 토큰 (#465, #457 결정 8). Spring 이 실행기 명령을 보낼 때(#408) 명령마다 발급한다.
 * 실행기는 이 토큰으로 쇼핑몰 연결 토큰을 받고(/executor/commands/{id}/mall-session), AI 워커는 실행기 브라우저 도구를 부른다.
 * Redis purchase:command-token:{sha256(토큰)} = { commandId, storeId, mallKey, commandType }, TTL = 명령 만료까지. 원문은 저장하지 않는다.
 */
@Service
@RequiredArgsConstructor
public class PurchaseCommandTokenService {

    private static final String PREFIX = "purchase:command-token:";
    /** 쇼핑몰 로그인이 필요한 실행기 명령 (contracts/executor). 그 밖의 종류로는 토큰을 발급 · 인정하지 않는다 (#496 리뷰 3) */
    static final Set<String> COMMAND_TYPES = Set.of("LOOKUP_PRODUCT", "SEARCH_PRODUCTS", "LIST_ORDERS", "CREATE_CHECKOUT");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final StringRedisTemplate redis;
    private final JsonMapper json;

    /** 토큰 원문을 돌려준다 (명령과 함께 실행기 · AI 워커에만 전달). 만료가 지났거나 모르는 명령 종류면 IllegalArgumentException */
    public String issue(UUID commandId, Long storeId, String mallKey, String commandType, Instant expiresAt) {
        if (!COMMAND_TYPES.contains(commandType)) {
            throw new IllegalArgumentException("명령 전용 토큰을 발급할 수 없는 명령 종류입니다");
        }
        Duration ttl = Duration.between(Instant.now(), expiresAt);
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("이미 만료된 명령입니다");
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String claims = json.writeValueAsString(Map.of(
                "commandId", commandId.toString(), "storeId", storeId, "mallKey", mallKey, "commandType", commandType));
        redis.opsForValue().set(PREFIX + sha256(token), claims, ttl);
        return token;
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
            PurchaseCommandTokenClaims claims = new PurchaseCommandTokenClaims(UUID.fromString(node.get("commandId").asString()),
                    node.get("storeId").asLong(), node.get("mallKey").asString(), node.get("commandType").asString());
            return claims.commandId().equals(commandId) && COMMAND_TYPES.contains(claims.commandType()) ? Optional.of(claims) : Optional.empty();
        } catch (JacksonException | IllegalArgumentException | NullPointerException e) {
            return Optional.empty();
        }
    }

    /** 명령 결과를 받으면(#408) 더는 쓰지 못하게 지운다 */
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
