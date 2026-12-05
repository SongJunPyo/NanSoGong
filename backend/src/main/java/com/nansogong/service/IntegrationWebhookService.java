package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.exception.IntegrationWebhookException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

/**
 * 토스플레이스 웹훅 수신 (#353): 서명 확인 → 같은 이벤트는 한 번만 → 처리(handle) → 2xx.
 * 처리는 {@link IntegrationWebhookHandler} (앱 설치 · 삭제 → 연결 · 해제, 카탈로그 → 메뉴 다시 불러오기, 주문 완료 · 취소 → 판매 저장).
 * 중복 표시(Redis)는 처리 중(PROCESSING:{시도 토큰}, 5분) → 성공하면 끝남(DONE, 7일), 실패하면 지운다 (#360 리뷰: 실패한 이벤트의 재전송이 중복으로 버려지지 않게).
 * 끝남 · 지우기는 표시가 아직 이 시도의 토큰일 때만 한다 (#425 리뷰: 5분을 넘긴 앞 시도가 뒤 시도의 표시를 바꾸지 않게).
 * PROCESSING: 으로 시작하지 않는 값(DONE, 1단계 서버가 남긴 이벤트 종류)은 이미 받은 이벤트로 보고 건너뛴다.
 * Redis 와 DB 는 한 트랜잭션이 아니라서, 처리가 커밋된 뒤 DONE 을 남기기 전에 서버가 죽으면 같은 이벤트를 한 번 더 처리할 수 있다.
 * 그래서 handle 의 처리는 두 번 해도 결과가 같아야 한다.
 * 본문 값은 저장 · 로그하지 않는다 (매장 · 주문 이벤트에 사업자번호 · 전화번호가 들어 있을 수 있다).
 */
@Slf4j
@Service
public class IntegrationWebhookService {

    /** 토스는 최소 한 번 보내고 재시도 기간을 문서에 적지 않았다. 처리를 끝낸 뒤 이 기간 안에 다시 온 같은 이벤트는 건너뛴다 */
    static final Duration DEDUP_TTL = Duration.ofDays(7);
    /** 처리 중 표시. 처리 도중 서버가 죽어도 이 시간이 지나면 재전송을 다시 처리한다 */
    static final Duration PROCESSING_TTL = Duration.ofMinutes(5);
    static final String PROCESSING = "PROCESSING:";
    static final String DONE = "DONE";
    /** 표시가 이 시도의 토큰이면 DONE 으로 바꾼다 (KEYS[1] 키, ARGV[1] 토큰, ARGV[2] DONE, ARGV[3] 보존 초) */
    static final RedisScript<Long> FINISH = RedisScript.of(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then redis.call('SET', KEYS[1], ARGV[2], 'EX', ARGV[3]) return 1 end return 0",
            Long.class);
    /** 표시가 이 시도의 토큰이면 지운다 (KEYS[1] 키, ARGV[1] 토큰) */
    static final RedisScript<Long> RELEASE = RedisScript.of(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end return 0", Long.class);
    static final String DEDUP_KEY_PREFIX = "integration:webhook:tossplace:";
    /** 토스 이벤트는 크지 않다. 이보다 큰 본문은 서명 확인 전에 413 */
    static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final int MAX_WEBHOOK_ID_LENGTH = 100;
    private static final int MAX_SHAPE_PATHS = 300;

    public enum Result { RECEIVED, DUPLICATE }

    private final AppProperties props;
    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final IntegrationWebhookHandler handler;
    private final Clock clock;

    @Autowired
    public IntegrationWebhookService(AppProperties props, StringRedisTemplate redis, JsonMapper json, IntegrationWebhookHandler handler) {
        this(props, redis, json, handler, Clock.systemUTC());
    }

    IntegrationWebhookService(AppProperties props, StringRedisTemplate redis, JsonMapper json, IntegrationWebhookHandler handler, Clock clock) {
        this.props = props;
        this.redis = redis;
        this.json = json;
        this.handler = handler;
        this.clock = clock;
    }

    /**
     * @param webhookId   x-toss-webhook-id (이벤트 ID, 재시도해도 같다)
     * @param deliveryId  x-toss-delivery-id (보낼 때마다 새 값, 로그용)
     * @param timestamp   x-toss-timestamp (epoch 밀리초)
     * @param signature   x-toss-signature ("v1=<hex>")
     * @param body        원문 본문 (서명을 이 바이트로 확인한다)
     */
    public Result receive(String webhookId, String deliveryId, String timestamp, String signature, byte[] body) {
        String secret = props.tossplace() == null ? null : props.tossplace().webhookSecret();
        if (secret == null || secret.isBlank()) {
            log.warn("토스플레이스 웹훅 secret 이 없어 받지 않음 (TOSSPLACE_WEBHOOK_SECRET)");
            throw IntegrationWebhookException.notConfigured();
        }
        if (!IntegrationWebhookSignature.verify(secret, timestamp, signature, body, clock.instant())) {
            log.warn("토스플레이스 웹훅 서명 확인 실패 deliveryId={}", safe(deliveryId));
            throw IntegrationWebhookException.invalidSignature();
        }

        JsonNode event;
        try {
            event = json.readTree(body);
        } catch (JacksonException e) {
            throw IntegrationWebhookException.invalidPayload("웹훅 본문이 JSON 이 아닙니다");
        }
        String id = text(event, "id");
        String type = text(event, "type");
        if (id == null || type == null) throw IntegrationWebhookException.invalidPayload("웹훅 본문에 id · type 이 없습니다");
        if (id.length() > MAX_WEBHOOK_ID_LENGTH) throw IntegrationWebhookException.invalidPayload("웹훅 id 가 너무 깁니다");
        if (webhookId != null && !webhookId.isBlank() && !webhookId.equals(id)) {
            throw IntegrationWebhookException.invalidPayload("웹훅 id 가 헤더와 다릅니다");
        }
        JsonNode merchant = event.get("merchantId");
        String merchantId = merchant != null && merchant.isIntegralNumber() ? String.valueOf(merchant.asLong()) : null;

        String key = DEDUP_KEY_PREFIX + id;
        String token = PROCESSING + UUID.randomUUID();
        Boolean first = redis.opsForValue().setIfAbsent(key, token, PROCESSING_TTL);
        if (!Boolean.TRUE.equals(first)) {
            String current = redis.opsForValue().get(key);
            if (current == null || current.startsWith(PROCESSING)) {   // 사이에 지워졌으면 다음 재전송이 처리한다
                log.info("토스플레이스 웹훅 처리 중이라 다음 재전송으로 미룸 type={} webhookId={} deliveryId={}", type, id, safe(deliveryId));
                throw IntegrationWebhookException.inProgress();   // 앞의 처리가 실패할 수 있으니 200 으로 답하지 않는다
            }
            log.info("토스플레이스 웹훅 중복 건너뜀 type={} webhookId={} deliveryId={}", type, id, safe(deliveryId));
            return Result.DUPLICATE;
        }
        try {
            handle(type, id, deliveryId, merchantId, event);
        } catch (RuntimeException e) {
            redis.execute(RELEASE, List.of(key), token);
            log.warn("토스플레이스 웹훅 처리 실패, 재전송을 기다림 type={} webhookId={} error={}", type, id, e.getClass().getSimpleName());
            throw IntegrationWebhookException.processingFailed();
        }
        Long finished = redis.execute(FINISH, List.of(key), token, DONE, String.valueOf(DEDUP_TTL.toSeconds()));
        if (finished == null || finished == 0) {
            // 처리는 끝났으니 200. 표시가 5분을 넘겨 사라졌거나 재전송 시도가 잡았다: 그쪽이 끝남을 남기거나, 다시 처리해도 결과가 같다
            log.warn("토스플레이스 웹훅 처리 뒤 끝남 표시를 남기지 못함 (표시가 다른 시도로 넘어감) type={} webhookId={}", type, id);
        }
        return Result.RECEIVED;
    }

    /** 이벤트 처리. 두 번 해도 결과가 같아야 한다 */
    void handle(String type, String id, String deliveryId, String merchantId, JsonNode event) {
        log.info("토스플레이스 웹훅 받음 type={} webhookId={} deliveryId={} merchantId={} createdAt={} shape={}",
                type, id, safe(deliveryId), merchantId, text(event, "createdAt"), shape(event));
        handler.handle(type, merchantId, event);
    }

    /**
     * 본문을 상한(1MB)까지만 읽는다. 로그인 없이 여는 주소라 서명을 확인하기 전에 큰 본문을 메모리에 올리지 않게 한다.
     * Content-Length 가 넘으면 읽지 않고 413, 길이가 없으면(chunked) 읽으면서 세다가 넘으면 413.
     */
    public byte[] readBody(long contentLength, InputStream in) throws IOException {
        if (contentLength > MAX_BODY_BYTES) throw IntegrationWebhookException.tooLarge();
        byte[] body = in.readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) throw IntegrationWebhookException.tooLarge();
        return body;
    }

    /** 칸 이름 구조만 (값 없음). 예: [app, createdAt, data.item.id, data.item.options[].name, id, merchantId, type] */
    static TreeSet<String> shape(JsonNode node) {
        TreeSet<String> paths = new TreeSet<>();
        collect(node, "", paths);
        return paths;
    }

    private static void collect(JsonNode node, String path, TreeSet<String> paths) {
        if (paths.size() >= MAX_SHAPE_PATHS) return;
        if (node.isObject()) {
            if (node.isEmpty() && !path.isEmpty()) paths.add(path + "{}");
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                collect(e.getValue(), path.isEmpty() ? e.getKey() : path + "." + e.getKey(), paths);
            }
        } else if (node.isArray()) {
            if (node.isEmpty()) paths.add(path + "[]");
            for (JsonNode child : node) collect(child, path + "[]", paths);
        } else if (!path.isEmpty()) {
            paths.add(path);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v != null && v.isString() && !v.asString().isBlank() ? v.asString() : null;
    }

    /** 헤더 값은 로그에 넣기 전에 길이 · 줄바꿈을 정리한다 (로그 위조 막기) */
    private static String safe(String header) {
        if (header == null) return null;
        String s = header.replaceAll("[\\r\\n]", "");
        return s.length() > MAX_WEBHOOK_ID_LENGTH ? s.substring(0, MAX_WEBHOOK_ID_LENGTH) : s;
    }
}
