package com.nansogong;

import com.nansogong.dto.PosOrder;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.SalesOrderType;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.PosMenuMappingService;
import com.nansogong.service.PosSalesSyncService;
import com.nansogong.service.SalesService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 토스플레이스 웹훅 처리 2단계 (#353): 앱 설치 → 사업자번호가 같은 매장에 연결, 앱 삭제 → 해제,
 * 카탈로그 → POS 메뉴 다시 불러오기, 주문 완료 · 취소 → 그 주문 판매 저장. 연결하지 않은 가맹점은 건너뛴다.
 * 앱 설치 · 삭제는 이벤트 본문 대신 토스의 지금 상태(가짜 토스 서버 FakeTossPlace)를 따른다 (#425 리뷰: 웹훅 순서가 보장되지 않아서).
 * 메뉴 불러오기 · 판매 저장은 각자 테스트가 있어 여기서는 불렸는지만 본다 (@MockitoBean).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class IntegrationWebhookEventsFlowTest {

    static final String SECRET = "test-webhook-secret";
    static final String URL = "/api/webhooks/tossplace";
    /** 테스트 사이에 겹치지 않는 merchantId */
    static final AtomicLong MERCHANT = new AtomicLong(System.currentTimeMillis() % 1_000_000_000L * 1000 + 500);
    static final FakeTossPlace TOSS = new FakeTossPlace();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TOSS.register(registry);
    }

    @AfterAll
    static void stop() {
        TOSS.stop();
    }

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired IntegrationRepository integrations;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;
    @Autowired SalesService salesService;
    @MockitoBean PosMenuMappingService menuMapping;
    @MockitoBean PosSalesSyncService salesSync;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        TOSS.reset();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void 앱을_설치하면_사업자번호가_같은_매장에_연결하고_다시_와도_행은_하나() throws Exception {
        Long storeId = newStore();
        String merchantId = nextMerchant();

        TOSS.businessNumbers.put(merchantId, dashed(bizRegNo(storeId)));   // 토스가 대시를 붙여 줘도 같은 번호

        send(installed(merchantId)).andExpect(status().isOk());
        send(installed(merchantId)).andExpect(status().isOk());   // 다른 이벤트 ID 로 또 옴

        assertThat(jdbc.queryForList("SELECT status FROM integration WHERE store_id = ? AND external_store_id = ?",
                String.class, storeId, merchantId)).containsExactly("CONNECTED");
    }

    @Test
    void 사업자번호가_같은_매장이_없거나_다른_매장이_가진_가맹점이면_연결하지_않는다() throws Exception {
        String unknown = nextMerchant();   // 토스 사업자번호 0000000000: 그런 매장 없음
        send(installed(unknown)).andExpect(status().isOk());
        assertThat(integrations.findAll()).noneMatch(i -> unknown.equals(i.getExternalStoreId()));

        Long owner = newStore();
        Long other = newStore();
        String merchantId = nextMerchant();
        Long taken = integrations.save(Integration.connect(other, IntegrationProvider.TOSS_PLACE, merchantId, "test/ref")).getId();

        TOSS.businessNumbers.put(merchantId, bizRegNo(owner));
        send(installed(merchantId)).andExpect(status().isOk());
        assertThat(integrations.findById(taken).orElseThrow().getStoreId()).isEqualTo(other);   // 먼저 연결한 매장 그대로
        assertThat(jdbc.queryForObject("SELECT count(*) FROM integration WHERE store_id = ?", Integer.class, owner)).isZero();
    }

    @Test
    void 앱을_삭제하면_그_가맹점_연동을_해제한다() throws Exception {
        Long storeId = newStore();
        String merchantId = nextMerchant();
        TOSS.businessNumbers.put(merchantId, bizRegNo(storeId));
        send(installed(merchantId)).andExpect(status().isOk());

        TOSS.uninstalled.add(merchantId);   // 토스: 앱을 지운 가맹점은 403
        send(uninstalled(merchantId)).andExpect(status().isOk());

        assertThat(integrationStatus(merchantId)).isEqualTo("DISCONNECTED");
    }

    @Test
    void 순서가_뒤바뀐_설치_삭제는_토스의_지금_상태를_따른다() throws Exception {
        Long storeId = newStore();
        String merchantId = nextMerchant();
        TOSS.businessNumbers.put(merchantId, bizRegNo(storeId));
        send(installed(merchantId)).andExpect(status().isOk());

        send(uninstalled(merchantId)).andExpect(status().isOk());   // 다시 설치한 뒤에 늦게 온 삭제: 토스에는 설치돼 있다
        assertThat(integrationStatus(merchantId)).isEqualTo("CONNECTED");

        TOSS.uninstalled.add(merchantId);
        send(uninstalled(merchantId)).andExpect(status().isOk());
        send(installed(merchantId)).andExpect(status().isOk());     // 삭제 뒤에 늦게 온 설치: 토스에는 지워져 있다
        assertThat(integrationStatus(merchantId)).isEqualTo("DISCONNECTED");
    }

    @Test
    void 사장님이_해제한_연결은_해제보다_앞선_설치_이벤트로_되살리지_않고_그_뒤_설치면_다시_연결한다() throws Exception {
        Long storeId = newStore();
        String merchantId = nextMerchant();
        TOSS.businessNumbers.put(merchantId, bizRegNo(storeId));
        send(installed(merchantId)).andExpect(status().isOk());
        jdbc.update("UPDATE integration SET status = 'DISCONNECTED', disconnected_at = now() WHERE external_store_id = ?", merchantId);   // 사장님이 해제

        send(installed(merchantId, Instant.now().minusSeconds(3600))).andExpect(status().isOk());   // 늦게 온 옛 설치 (토스에는 설치돼 있음)
        assertThat(integrationStatus(merchantId)).isEqualTo("DISCONNECTED");

        send(installed(merchantId, Instant.now().plusSeconds(1))).andExpect(status().isOk());       // 해제 뒤 다시 설치
        assertThat(integrationStatus(merchantId)).isEqualTo("CONNECTED");
    }

    @Test
    void 같은_가맹점의_설치_삭제를_처리하는_중이면_503_이고_다시_보내면_처리한다() throws Exception {
        Long storeId = newStore();
        String merchantId = nextMerchant();
        TOSS.businessNumbers.put(merchantId, bizRegNo(storeId));
        String lock = "integration:tossplace:merchant-lock:" + merchantId;
        redis.opsForValue().set(lock, "other", java.time.Duration.ofMinutes(1));
        String id = UUID.randomUUID().toString();
        String body = body(id, "app.installation.created.v1", merchantId, "{\"merchant\":{\"id\":" + merchantId + "}}");

        send(id, body).andExpect(status().isServiceUnavailable());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM integration WHERE external_store_id = ?", Integer.class, merchantId)).isZero();

        redis.delete(lock);
        send(id, body).andExpect(status().isOk());   // 토스 재전송
        assertThat(integrationStatus(merchantId)).isEqualTo("CONNECTED");
        assertThat(redis.hasKey(lock)).isFalse();     // 처리 뒤 잠금을 푼다
    }

    @Test
    void 카탈로그가_바뀌면_연결한_연동의_POS_메뉴_다시_불러오기를_요청한다() throws Exception {
        Long storeId = newStore();
        String merchantId = nextMerchant();
        Long integrationId = connected(storeId, merchantId);
        clearInvocations(menuMapping);

        send(event("catalog.item.updated.v1", merchantId, "{\"item\":{\"id\":\"1\"}}")).andExpect(status().isOk());
        send(event("catalog.option.deleted.v1", merchantId, "{\"optionId\":\"7\"}")).andExpect(status().isOk());
        verify(menuMapping, times(2)).requestSync(storeId, integrationId);   // 요청만 남기고 1분마다 합쳐 불러온다

        clearInvocations(menuMapping);
        send(event("catalog.item.created.v1", nextMerchant(), "{\"item\":{\"id\":\"1\"}}")).andExpect(status().isOk());   // 연결 안 한 가맹점
        verify(menuMapping, never()).requestSync(anyLong(), anyLong());
    }

    @Test
    void 주문이_완료되거나_취소되면_그_주문을_판매로_저장하고_다른_단계는_건너뛴다() throws Exception {
        Long storeId = newStore();
        String merchantId = nextMerchant();
        Long integrationId = connected(storeId, merchantId);

        send(event("order.order.completed.v1", merchantId, "{\"orderId\":\"O-1\",\"completedAt\":\"2026-12-04T00:00:00Z\"}"))
                .andExpect(status().isOk());
        send(event("order.order.cancelled.v1", merchantId, "{\"orderId\":\"O-2\",\"cancelledAt\":\"2026-12-04T00:00:00Z\"}"))
                .andExpect(status().isOk());
        send(event("order.order.opened.v1", merchantId, "{\"orderId\":\"O-3\"}")).andExpect(status().isOk());

        verify(salesSync).syncOrder(storeId, integrationId, "O-1");
        verify(salesSync).syncOrder(storeId, integrationId, "O-2");
        verify(salesSync, never()).syncOrder(any(), any(), eq("O-3"));
    }

    @Test
    void 결제_승인과_취소_웹훅은_저장된_주문의_결제_행에_반영된다() throws Exception {
        Long storeId = newStore();
        String merchantId = nextMerchant();
        Long integrationId = connected(storeId, merchantId);
        String orderId = "O-" + UUID.randomUUID();
        Instant now = Instant.now();
        PosOrder order = new PosOrder(orderId, now.minusSeconds(3600), SalesOrderType.TAKEOUT,
                SalesOrderStatus.COMPLETED, new BigDecimal("4500"), BigDecimal.ZERO, null, now,
                Map.of("id", orderId), List.of(new PosOrder.Line("아메리카노", "아메리카노", 1, 0,
                        new BigDecimal("4500"), BigDecimal.ZERO, List.of())));
        assertThat(salesService.saveOrders(storeId, integrationId, List.of(order)).failedOrderIds()).isEmpty();
        String payment = "\"id\":\"P-%s\",\"orderId\":\"%s\",\"sourceType\":\"CARD\","
                + "\"amount\":4500,\"approvedAt\":\"2026-12-05T10:00:00\"";

        send(event("payment.payment.approved.v1", merchantId,
                "{\"payment\":{%s,\"state\":\"APPROVED\"}}".formatted(payment.formatted(orderId, orderId))))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT status FROM sales_payment WHERE external_payment_id = ?",
                String.class, "P-" + orderId)).isEqualTo("APPROVED");

        send(event("payment.payment.cancelled.v1", merchantId,
                "{\"payment\":{%s,\"state\":\"CANCELLED\",\"cancelledAt\":\"2026-12-05T11:00:00\"}}"
                        .formatted(payment.formatted(orderId, orderId))))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT status FROM sales_payment WHERE external_payment_id = ?",
                String.class, "P-" + orderId)).isEqualTo("CANCELED");
    }

    @Test
    void 처리에_실패하면_503_이고_다시_보낸_같은_이벤트를_다시_처리한다() throws Exception {
        Long storeId = newStore();
        String merchantId = nextMerchant();
        Long integrationId = connected(storeId, merchantId);
        String id = UUID.randomUUID().toString();
        String body = body(id, "order.order.completed.v1", merchantId, "{\"orderId\":\"O-9\"}");
        doThrow(new IllegalStateException("토스 주문 조회에 실패했습니다")).when(salesSync).syncOrder(storeId, integrationId, "O-9");

        send(id, body).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("INTEGRATION_WEBHOOK_PROCESSING_FAILED"));
        assertThat(redis.hasKey("integration:webhook:tossplace:" + id)).isFalse();

        reset(salesSync);
        send(id, body).andExpect(status().isOk());                     // 토스 재전송
        verify(salesSync).syncOrder(storeId, integrationId, "O-9");
        assertThat(redis.opsForValue().get("integration:webhook:tossplace:" + id)).isEqualTo("DONE");
    }

    // ---- 도우미 ----

    private Long connected(Long storeId, String merchantId) {
        return integrations.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, merchantId, "test/ref")).getId();
    }

    private Long newStore() {
        Long owner = members.save(Member.create("w" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        return stores.save(Store.create(owner, "%09d2".formatted(owner), "웹훅카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    private String bizRegNo(Long storeId) {
        return jdbc.queryForObject("SELECT biz_reg_no FROM store WHERE store_id = ?", String.class, storeId);
    }

    private static String dashed(String bizRegNo) {
        return bizRegNo.substring(0, 3) + "-" + bizRegNo.substring(3, 5) + "-" + bizRegNo.substring(5);
    }

    private static String nextMerchant() {
        return String.valueOf(MERCHANT.incrementAndGet());
    }

    /** 설치 이벤트. 본문의 사업자번호는 쓰지 않는다 (토스에 다시 묻는다): 일부러 아무 매장과도 맞지 않는 값 */
    private static String installed(String merchantId) {
        return installed(merchantId, Instant.parse("2026-12-04T00:00:00Z"));
    }

    /** createdAt 을 정한 설치 이벤트 (해제 시각과 비교한다) */
    private static String installed(String merchantId, Instant createdAt) {
        return body(UUID.randomUUID().toString(), "app.installation.created.v1", merchantId,
                "{\"merchant\":{\"id\":" + merchantId + ",\"name\":\"웹훅카페\",\"businessNumber\":\"9999999999\"}}")
                .replace("2026-12-04T00:00:00.000Z", createdAt.toString());
    }


    private static String uninstalled(String merchantId) {
        return event("app.installation.deleted.v1", merchantId, "{\"merchantId\":" + merchantId + "}");
    }

    private String integrationStatus(String merchantId) {
        return jdbc.queryForObject("SELECT status FROM integration WHERE external_store_id = ?", String.class, merchantId);
    }

    private static String event(String type, String merchantId, String data) {
        return body(UUID.randomUUID().toString(), type, merchantId, data);
    }

    private static String body(String id, String type, String merchantId, String data) {
        return """
                {"id":"%s","type":"%s","createdAt":"2026-12-04T00:00:00.000Z","merchantId":%s,"app":"nansogong","data":%s}
                """.formatted(id, type, merchantId, data).strip();
    }

    private ResultActions send(String body) throws Exception {
        return send(body.substring(7, body.indexOf('"', 7)), body);
    }

    private ResultActions send(String id, String body) throws Exception {
        String ts = String.valueOf(Instant.now().toEpochMilli());
        return mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body)
                .header("x-toss-webhook-id", id)
                .header("x-toss-delivery-id", UUID.randomUUID().toString())
                .header("x-toss-timestamp", ts)
                .header("x-toss-signature", sign(ts, body)));
    }

    /** 토스 문서의 서명: "v1=" + hex(HMAC-SHA256(secret, "{timestamp}.{본문}")) */
    private static String sign(String timestamp, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "v1=" + HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
    }
}
