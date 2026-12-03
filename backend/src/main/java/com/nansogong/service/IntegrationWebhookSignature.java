package com.nansogong.service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

/**
 * 토스플레이스 웹훅 서명 확인 (#353, docs.tossplace.com/reference/open-api/webhook.html).
 * 서명 = "v1=" + hex(HMAC-SHA256(웹훅 secret, "{x-toss-timestamp}.{원문 본문}")). 시각은 epoch 밀리초.
 */
final class IntegrationWebhookSignature {

    /** 보낸 시각과 지금이 이보다 멀면 거절한다 (오래된 요청 재사용 막기). 토스 문서에 정한 값은 없다 */
    static final Duration TOLERANCE = Duration.ofMinutes(5);
    private static final String PREFIX = "v1=";

    private IntegrationWebhookSignature() {}

    /** 서명 · 시각이 맞으면 true. 헤더가 없거나 형식이 틀려도 false */
    static boolean verify(String secret, String timestampHeader, String signatureHeader, byte[] body, Instant now) {
        if (secret == null || secret.isBlank() || timestampHeader == null || signatureHeader == null || body == null) return false;
        long sentAt;
        try {
            sentAt = Long.parseLong(timestampHeader.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        if (Duration.between(Instant.ofEpochMilli(sentAt), now).abs().compareTo(TOLERANCE) > 0) return false;

        byte[] expected = sign(secret, timestampHeader.trim(), body).getBytes(StandardCharsets.US_ASCII);
        for (String part : signatureHeader.split(",")) {       // secret 을 바꾸는 동안 여러 개가 올 수 있게
            String candidate = part.trim().toLowerCase();
            if (candidate.startsWith(PREFIX) && MessageDigest.isEqual(expected, candidate.getBytes(StandardCharsets.US_ASCII))) return true;
        }
        return false;
    }

    /** "v1=<hex>" (테스트에서 요청을 만들 때도 쓴다) */
    static String sign(String secret, String timestamp, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return PREFIX + HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 을 쓸 수 없습니다", e);
        }
    }
}
