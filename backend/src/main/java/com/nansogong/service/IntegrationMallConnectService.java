package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.common.AppProperties.Purchase.PartnerMall;
import com.nansogong.dto.IntegrationMallConnectStartResponse;
import com.nansogong.dto.IntegrationMallConnectionResponse;
import com.nansogong.dto.MallSessionToken;
import com.nansogong.exception.IntegrationMallException;
import com.nansogong.exception.MallAuthRequiredException;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationMallStatus;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.service.IntegrationMallClient.MallTokenGrant;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 제휴 쇼핑몰 연결 "난소공과 연결하기" (#465, #457 결정 11, OAuth 흉내).
 * 연결 시작 → state(Redis, 한 번만) → 쇼핑몰 허락 화면 → 콜백(code) → 쇼핑몰 서버와 토큰 교환 → Redis 암호문 보관 · integration 행.
 * 비밀번호는 받지 않는다. 토큰 원문 · state · code 는 DB · 로그 · 예외 메시지에 남기지 않는다.
 */
@Service
@RequiredArgsConstructor
public class IntegrationMallConnectService {

    private static final String STATE_PREFIX = "integration:mall-connect:";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final IntegrationRepository integrationRepository;
    private final StoreService storeService;
    private final IntegrationMallClient mallClient;
    private final IntegrationMallTokenStore tokenStore;
    private final StringRedisTemplate redis;
    private final TransactionTemplate transactionTemplate;
    private final JsonMapper json;
    private final AppProperties props;

    /** 제휴몰별 연결 상태 (설정 순서). 내 매장만 */
    public List<IntegrationMallConnectionResponse> getMallConnections(Long memberId, Long storeId) {
        storeService.checkOwner(memberId, storeId);
        return connectionsOf(storeId);
    }

    /**
     * 제휴몰별 연결 상태 (설정 순서, 발주 화면 안내용). 매장 권한은 부르는 쪽이 확인한다.
     * 연결 중인데 토큰이 만료됐거나 Redis 값이 없으면 행을 EXPIRED 로 바꾸고 그렇게 보여 준다.
     */
    public List<IntegrationMallConnectionResponse> connectionsOf(Long storeId) {
        return props.purchase().partnerMalls().stream().map(mall -> connectionOf(storeId, mall)).toList();
    }

    public IntegrationMallConnectStartResponse startConnect(Long memberId, Long storeId, String mallKey) {
        storeService.checkOwner(memberId, storeId);
        PartnerMall mall = configuredMall(mallKey);
        String state = randomToken();
        AppProperties.MallConnect connect = props.mallConnect();
        try {
            redis.opsForValue().set(STATE_PREFIX + sha256(state),
                    json.writeValueAsString(Map.of("memberId", memberId, "storeId", storeId, "mallKey", mallKey)), connect.stateTtl());
        } catch (RuntimeException e) {
            throw IntegrationMallException.unavailable();
        }
        String authorizeUrl = UriComponentsBuilder.fromUriString(mall.baseUrl()).path("/connect/authorize")
                .queryParam("client_id", connect.clientId())
                .queryParam("redirect_uri", redirectUri(mallKey))
                .queryParam("state", state)
                .queryParam("return_url", returnUrl())
                .encode().build().toUriString();
        return new IntegrationMallConnectStartResponse(authorizeUrl, Instant.now().plus(connect.stateTtl()));
    }

    /**
     * 콜백. state 를 소비하고(한 번만) 쇼핑몰과 토큰을 교환한 뒤 행 저장과 Redis 저장을 **같은 행 잠금 안에서** 한다.
     * 그래서 커밋된 CONNECTED 행에는 항상 그 행의 계정 토큰이 Redis 에 있다 (#496 리뷰 1 · 2: 동시 다시 연결 · 목록 조회와 어긋나지 않게).
     * 같은 매장 · 쇼핑몰의 행이 있으면 다시 연결한다 (integration_id 유지). Redis 저장이 실패하면 행은 바뀌지 않고 503.
     */
    public IntegrationMallConnectionResponse completeConnect(Long memberId, Long storeId, String mallKey, String state, String code) {
        storeService.checkOwner(memberId, storeId);
        PartnerMall mall = configuredMall(mallKey);
        consumeState(memberId, storeId, mallKey, state);
        MallTokenGrant grant = mallClient.exchangeCode(mall, code, redirectUri(mallKey));
        if (!grant.expiresAt().isAfter(Instant.now())) {
            throw IntegrationMallException.unavailable();
        }
        try {
            saveConnection(storeId, mallKey, grant);
        } catch (RuntimeException e) {
            throw IntegrationMallException.unavailable();
        }
        return connectionOf(storeId, mall);
    }

    /**
     * 실행기가 쓸 연결 토큰 원문 (#465). 연결한 적 없음 · 끊음 → MALL_AUTH_REQUIRED.
     * 만료 · Redis 값 없음 → 행 잠금 아래에서 다시 확인한 뒤 EXPIRED 로 바꾸고 MALL_SESSION_EXPIRED. 매장 권한은 부르는 쪽(명령 토큰)이 정한다
     */
    public MallSessionToken sessionTokenFor(Long storeId, String mallKey) {
        Integration integration = findMall(storeId, mallKey)
                .filter(i -> i.getStatus() != IntegrationStatus.DISCONNECTED)
                .orElseThrow(MallAuthRequiredException::authRequired);
        Optional<String> token = integration.getStatus() == IntegrationStatus.CONNECTED && !expired(integration)
                ? tokenStore.find(storeId, mallKey) : Optional.empty();
        if (token.isPresent()) {
            return new MallSessionToken(token.get(), integration.getTokenExpiresAt());
        }
        if (expireIfStale(storeId, mallKey)) {
            throw MallAuthRequiredException.sessionExpired();
        }
        return sessionTokenFor(storeId, mallKey);       // 그사이 다시 연결됨: 새 행 · 새 토큰으로 한 번 더
    }

    /**
     * 실행기가 쇼핑몰 로그인이 풀렸다고 보고함 (#408 결과 반영). Redis 값을 지우고 연결 중이면 EXPIRED.
     * sessionFetchedBefore = 그 명령이 연결 토큰을 받기 전 시각 (명령 발급 시각). 그 뒤에 다시 연결했으면 새 연결이므로 그대로 둔다
     */
    public void markExpired(Long storeId, String mallKey, Instant sessionFetchedBefore) {
        transactionTemplate.executeWithoutResult(tx -> lockMall(storeId, mallKey).ifPresent(i -> {
            if (i.getStatus() == IntegrationStatus.CONNECTED && i.getConnectedAt().isAfter(sessionFetchedBefore)) {
                return;
            }
            tokenStore.delete(storeId, mallKey);
            i.markExpired();
        }));
    }

    // ---- 내부

    /** 화면에 줄 쇼핑몰 주소: 앞뒤 공백 · 끝의 / 를 뺀다. 비면 null */
    private static String browserUrl(PartnerMall mall) {
        String url = mall.baseUrl() == null ? "" : mall.baseUrl().strip().replaceAll("/+$", "");
        return url.isEmpty() ? null : url;
    }

    private IntegrationMallConnectionResponse connectionOf(Long storeId, PartnerMall mall) {
        Optional<Integration> found = findMall(storeId, mall.key());
        if (found.isPresent() && found.get().getStatus() == IntegrationStatus.CONNECTED
                && (expired(found.get()) || !tokenStore.exists(storeId, mall.key()))) {
            expireIfStale(storeId, mall.key());
            found = findMall(storeId, mall.key());      // 잠금 아래에서 다시 확인한 결과로 보여 준다
        }
        if (found.isEmpty()) {
            return new IntegrationMallConnectionResponse(mall.key(), mall.name(), browserUrl(mall), null, IntegrationMallStatus.NOT_CONNECTED, null, null, null);
        }
        Integration i = found.get();
        IntegrationMallStatus status = switch (i.getStatus()) {
            case DISCONNECTED -> IntegrationMallStatus.NOT_CONNECTED;
            case CONNECTED -> IntegrationMallStatus.CONNECTED;
            case EXPIRED, ERROR -> IntegrationMallStatus.EXPIRED;
        };
        return new IntegrationMallConnectionResponse(mall.key(), mall.name(), browserUrl(mall), i.getId(), status, i.getExternalUserRef(),
                i.getConnectedAt(), i.getTokenExpiresAt());
    }

    /**
     * 잠금 없이 읽은 값으로 "만료 같다" 고 본 뒤, 행을 잠그고 지금 값으로 다시 확인한다.
     * 정말 연결 중인데 만료 · 토큰 없음일 때만 토큰을 지우고 EXPIRED. 이미 EXPIRED 면 true, 그사이 다시 연결됐으면 false
     */
    private boolean expireIfStale(Long storeId, String mallKey) {
        Boolean expired = transactionTemplate.execute(tx -> lockMall(storeId, mallKey).map(i -> {
            if (i.getStatus() != IntegrationStatus.CONNECTED) {
                return true;
            }
            if (expired(i) || !tokenStore.exists(storeId, mallKey)) {
                tokenStore.delete(storeId, mallKey);
                i.markExpired();
                return true;
            }
            return false;
        }).orElse(true));
        return Boolean.TRUE.equals(expired);
    }

    private void saveConnection(Long storeId, String mallKey, MallTokenGrant grant) {
        String authRef = IntegrationMallTokenStore.authRef(storeId, mallKey);
        try {
            upsert(storeId, mallKey, authRef, grant);
        } catch (DataIntegrityViolationException e) {
            upsert(storeId, mallKey, authRef, grant);      // 같은 매장 · 쇼핑몰을 동시에 처음 연결: 먼저 만든 행을 잠그고 다시 연결한다
        }
    }

    /** 행을 잠그거나(없으면 만들어 잠긴 상태로) 그 안에서 Redis 토큰 → 행 순서로 바꾼다. 커밋 전에는 다른 요청이 이 행을 읽어 바꾸지 못한다 */
    private void upsert(Long storeId, String mallKey, String authRef, MallTokenGrant grant) {
        transactionTemplate.executeWithoutResult(tx -> {
            Optional<Integration> locked = lockMall(storeId, mallKey);
            if (locked.isPresent()) {
                tokenStore.save(storeId, mallKey, grant.accessToken(), grant.expiresAt(), Instant.now());
                locked.get().reconnectMall(grant.accountRef(), grant.expiresAt());
            } else {
                integrationRepository.saveAndFlush(Integration.connectMall(storeId, mallKey, authRef, grant.accountRef(), grant.expiresAt()));
                tokenStore.save(storeId, mallKey, grant.accessToken(), grant.expiresAt(), Instant.now());
            }
        });
    }

    private Optional<Integration> lockMall(Long storeId, String mallKey) {
        return integrationRepository.findByProviderAndExternalStoreIdForUpdate(IntegrationProvider.SUPPLIER,
                Integration.mallExternalStoreId(storeId, mallKey));
    }

    private Optional<Integration> findMall(Long storeId, String mallKey) {
        return integrationRepository.findByProviderAndExternalStoreId(IntegrationProvider.SUPPLIER,
                Integration.mallExternalStoreId(storeId, mallKey));
    }

    private static boolean expired(Integration integration) {
        return integration.getTokenExpiresAt() == null || !integration.getTokenExpiresAt().isAfter(Instant.now());
    }

    private PartnerMall configuredMall(String mallKey) {
        PartnerMall mall = props.purchase().partnerMall(mallKey).orElseThrow(IntegrationMallException::notFound);
        if (!props.mallConnect().configured() || !tokenStore.configured() || mall.baseUrl() == null || mall.baseUrl().isBlank()) {
            throw IntegrationMallException.notConfigured();
        }
        return mall;
    }

    private void consumeState(Long memberId, Long storeId, String mallKey, String state) {
        String saved = redis.opsForValue().getAndDelete(STATE_PREFIX + sha256(state));
        if (saved == null) {
            throw IntegrationMallException.invalidState();
        }
        try {
            JsonNode node = json.readTree(saved);
            if (node.get("memberId").asLong() != memberId || node.get("storeId").asLong() != storeId
                    || !mallKey.equals(node.get("mallKey").asString())) {
                throw IntegrationMallException.invalidState();
            }
        } catch (JacksonException | NullPointerException e) {
            throw IntegrationMallException.invalidState();
        }
    }

    private String redirectUri(String mallKey) {
        return trimSlash(props.mallConnect().redirectBaseUrl()) + "/settings/integrations/malls/" + mallKey + "/callback";
    }

    /** 결제 뒤 쇼핑몰이 돌려보낼 화면 = 결제 돌아오기 (#408). 쇼핑몰이 ?checkoutId= 를 붙인다 (#482) */
    private String returnUrl() {
        return trimSlash(props.mallConnect().redirectBaseUrl()) + "/orders/checkout/return";
    }

    private static String trimSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
