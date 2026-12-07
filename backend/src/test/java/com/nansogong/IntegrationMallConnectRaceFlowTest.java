package com.nansogong;

import com.nansogong.dto.IntegrationMallConnectStartResponse;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.IntegrationMallConnectService;
import com.nansogong.service.IntegrationMallTokenStore;
import com.nansogong.service.IntegrationService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/**
 * 쇼핑몰 연결 동시성 (#465 PR #496 리뷰 1 · 2): DB 연결 상태와 Redis 토큰이 서로 어긋나지 않는다.
 * - 동시에 다시 연결해도 DB 계정과 Redis 토큰의 계정이 같다
 * - 끊기와 다시 연결이 겹쳐도 CONNECTED ⇔ Redis 토큰 있음
 * - 처음 연결하는 동안 목록을 읽어도 방금 연결이 EXPIRED 가 되지 않는다
 * - 다시 연결 전에 시작한 명령의 "로그인 풀림" 보고는 새 연결을 만료시키지 않는다
 * 가짜 쇼핑몰은 code 를 계정으로 보고 토큰 "tok-{계정}" 을 준다. 경쟁이 생기는 순간을 토큰 저장소 spy 로 멈춰 순서를 정한다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class IntegrationMallConnectRaceFlowTest {

    private static final FakeMallConnect MALL = new FakeMallConnect();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        MALL.register(registry);
    }

    @AfterAll
    static void stop() {
        MALL.stop();
        POOL.shutdownNow();
    }

    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired IntegrationMallConnectService mallConnectService;
    @Autowired IntegrationService integrationService;
    @MockitoSpyBean IntegrationMallTokenStore tokenStore;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;

    Long memberId, storeId;

    @BeforeEach
    void setUp() {
        memberId = newMember();
        storeId = newStore(memberId);
        MALL.replyByCode(code -> "{\"accessToken\":\"tok-" + code + "\",\"tokenType\":\"Bearer\",\"expiresAt\":\""
                + Instant.now().plus(7, ChronoUnit.DAYS) + "\",\"accountRef\":\"" + code + "\"}");
    }

    @Test
    void concurrentReconnectsKeepTokenAndAccountTogether() throws Exception {
        connect(storeId, "first");
        String stateA = start(storeId);
        String stateB = start(storeId);
        CountDownLatch aSaving = new CountDownLatch(1);
        CountDownLatch bDone = new CountDownLatch(1);
        // A 가 토큰을 저장하려는 순간 멈추고, 그사이 B 가 끝까지 가게 한다 (고치기 전: B 의 계정 + A 의 토큰으로 어긋남)
        doAnswer(inv -> {
            if ("tok-acct-a".equals(inv.getArgument(2))) {
                aSaving.countDown();
                bDone.await(2, TimeUnit.SECONDS);
            }
            return inv.callRealMethod();
        }).when(tokenStore).save(any(), any(), any(), any(), any());

        Future<?> a = POOL.submit(() -> safely(() -> complete(storeId, stateA, "acct-a")));
        assertThat(aSaving.await(5, TimeUnit.SECONDS)).isTrue();
        Future<?> b = POOL.submit(() -> {
            try {
                return safely(() -> complete(storeId, stateB, "acct-b"));
            } finally {
                bDone.countDown();
            }
        });
        a.get(10, TimeUnit.SECONDS);
        b.get(10, TimeUnit.SECONDS);

        String account = jdbc.queryForObject("SELECT external_user_ref FROM integration WHERE store_id = ?", String.class, storeId);
        assertThat(mallConnectService.sessionTokenFor(storeId, "saebyeok").accessToken()).isEqualTo("tok-" + account);
    }

    @Test
    void disconnectRacingReconnectLeavesConsistentState() throws Exception {
        long id = connect(storeId, "first");
        String state = start(storeId);
        CountDownLatch deleting = new CountDownLatch(1);
        CountDownLatch reconnected = new CountDownLatch(1);
        // 끊기가 토큰을 지우려는 순간 멈추고, 그사이 다시 연결이 끝나게 한다 (고치기 전: 새 토큰이 지워져 CONNECTED 인데 토큰 없음)
        doAnswer(inv -> {
            deleting.countDown();
            reconnected.await(2, TimeUnit.SECONDS);
            return inv.callRealMethod();
        }).when(tokenStore).deleteByAuthRef(any());

        Future<?> disconnecting = POOL.submit(() -> safely(() -> integrationService.disconnect(memberId, storeId, id)));
        assertThat(deleting.await(5, TimeUnit.SECONDS)).isTrue();
        Future<?> reconnecting = POOL.submit(() -> {
            try {
                return safely(() -> complete(storeId, state, "acct-new"));
            } finally {
                reconnected.countDown();
            }
        });
        disconnecting.get(10, TimeUnit.SECONDS);
        reconnecting.get(10, TimeUnit.SECONDS);

        String status = jdbc.queryForObject("SELECT status FROM integration WHERE integration_id = ?", String.class, id);
        assertThat(redis.hasKey(redisKey(storeId))).as("status %s", status).isEqualTo("CONNECTED".equals(status));
    }

    @Test
    void listReadDuringFirstConnectDoesNotExpireIt() throws Exception {
        String state = start(storeId);
        CountDownLatch saving = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // 처음 연결이 토큰을 저장하는 도중에 목록을 읽는다 (고치기 전: 행만 보이고 토큰이 없어 방금 연결이 EXPIRED)
        doAnswer(inv -> {
            saving.countDown();
            release.await(5, TimeUnit.SECONDS);
            return inv.callRealMethod();
        }).when(tokenStore).save(any(), any(), any(), any(), any());

        Future<?> connecting = POOL.submit(() -> safely(() -> complete(storeId, state, "acct")));
        assertThat(saving.await(5, TimeUnit.SECONDS)).isTrue();
        mallConnectService.connectionsOf(storeId);
        release.countDown();
        connecting.get(10, TimeUnit.SECONDS);

        assertThat(jdbc.queryForObject("SELECT status FROM integration WHERE store_id = ?", String.class, storeId)).isEqualTo("CONNECTED");
        assertThat(redis.hasKey(redisKey(storeId))).isTrue();
    }

    @Test
    void sessionExpiredReportFromBeforeReconnectIsIgnored() throws Exception {
        connect(storeId, "first");
        Instant commandIssuedAt = Instant.now();
        Thread.sleep(5);
        connect(storeId, "second");
        mallConnectService.markExpired(storeId, "saebyeok", commandIssuedAt);
        assertThat(jdbc.queryForObject("SELECT status FROM integration WHERE store_id = ?", String.class, storeId)).isEqualTo("CONNECTED");
        assertThat(mallConnectService.sessionTokenFor(storeId, "saebyeok").accessToken()).isEqualTo("tok-second");

        mallConnectService.markExpired(storeId, "saebyeok", Instant.now());
        assertThat(jdbc.queryForObject("SELECT status FROM integration WHERE store_id = ?", String.class, storeId)).isEqualTo("EXPIRED");
        assertThat(redis.hasKey(redisKey(storeId))).isFalse();
    }

    // ---- 도우미

    private String start(Long store) {
        IntegrationMallConnectStartResponse started = mallConnectService.startConnect(memberId, store, "saebyeok");
        return URLDecoder.decode(UriComponentsBuilder.fromUriString(started.authorizeUrl()).build().getQueryParams().getFirst("state"),
                StandardCharsets.UTF_8);
    }

    private Object complete(Long store, String state, String account) {
        return mallConnectService.completeConnect(memberId, store, "saebyeok", state, account);
    }

    private long connect(Long store, String account) {
        return mallConnectService.completeConnect(memberId, store, "saebyeok", start(store), account).integrationId();
    }

    private static Object safely(Callable<?> work) {
        try {
            return work.call();
        } catch (Exception e) {
            return e;
        }
    }

    private static String redisKey(Long store) {
        return "integration:mall-token:" + store + ":saebyeok";
    }

    private Long newMember() {
        return memberRepository.save(Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner) {
        String bizRegNo = String.format("%010d", Math.floorMod(UUID.randomUUID().getMostSignificantBits(), 10_000_000_000L));
        return storeRepository.save(Store.create(owner, bizRegNo, "경쟁카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }
}
