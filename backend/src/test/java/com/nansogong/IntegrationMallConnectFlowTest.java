package com.nansogong;

import com.nansogong.exception.MallAuthRequiredException;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.IntegrationMallConnectService;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 쇼핑몰 연결 흐름 (#465): 연결 시작(state) → 콜백(code → 쇼핑몰 토큰 교환) → Redis 암호문 보관 → 목록 · 다시 연결 · 끊기 · 만료.
 * 쇼핑몰은 가짜 HTTP 서버(FakeMallConnect). 성공 응답 모양은 contracts/mall-connect/token.response.json 을 읽는다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class IntegrationMallConnectFlowTest {

    private static final FakeMallConnect MALL = new FakeMallConnect();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String TOKEN = "tok-secret";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        MALL.register(registry);
    }

    @AfterAll
    static void stop() {
        MALL.stop();
    }

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired IntegrationMallConnectService mallConnectService;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;

    MockMvc mockMvc;
    Long memberId, storeId;

    @BeforeEach
    void setUp() throws Exception {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId);
        replyToken("cafe01", Instant.now().plus(7, ChronoUnit.DAYS));
    }

    @Test
    void listShowsNotConnected() throws Exception {
        mockMvc.perform(as(get(base(storeId)), memberId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].mallKey").value("saebyeok"))
                .andExpect(jsonPath("$[0].mallName").value("새벽곳간"))
                .andExpect(jsonPath("$[0].baseUrl").value(FakeMallConnect.BROWSER_BASE_URL))
                .andExpect(jsonPath("$[0].status").value("NOT_CONNECTED"))
                .andExpect(jsonPath("$[0].integrationId").doesNotExist());
    }

    @Test
    void connectStoresEncryptedTokenOnly() throws Exception {
        String authorizeUrl = start(storeId, memberId);
        assertThat(authorizeUrl).startsWith(FakeMallConnect.BROWSER_BASE_URL + "/connect/authorize?client_id=nansogong");
        Map<String, List<String>> query = UriComponentsBuilder.fromUriString(authorizeUrl).build().getQueryParams();
        assertThat(decode(query.get("redirect_uri").get(0))).isEqualTo("http://localhost:5173/settings/integrations/malls/saebyeok/callback");
        assertThat(decode(query.get("return_url").get(0))).isEqualTo("http://localhost:5173/orders/checkout/return");   // 결제 뒤 돌아오기 화면 (#408)

        complete(storeId, memberId, stateOf(authorizeUrl), "c1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONNECTED"))
                .andExpect(jsonPath("$.accountRef").value("cafe01"))
                .andExpect(jsonPath("$.integrationId").isNumber());

        String stored = redis.opsForValue().get(redisKey(storeId));
        assertThat(stored).startsWith("v1:").doesNotContain(TOKEN);
        assertThat(redis.getExpire(redisKey(storeId))).isPositive();
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM integration WHERE store_id = ?", storeId);
        assertThat(row.get("provider")).isEqualTo("SUPPLIER");
        assertThat(row.get("external_store_id")).isEqualTo("saebyeok:store:" + storeId);
        assertThat(row.get("external_user_ref")).isEqualTo("cafe01");
        assertThat(row.get("auth_ref")).isEqualTo("redis:integration:mall-token:" + storeId + ":saebyeok");
        assertThat(row.get("token_expires_at")).isNotNull();
        assertThat(row.values()).noneMatch(v -> v != null && v.toString().contains(TOKEN));

        JsonNode sent = JSON.readTree(MALL.lastBody.get());
        assertThat(sent.get("grantType").asString()).isEqualTo("authorization_code");
        assertThat(sent.get("code").asString()).isEqualTo("c1");
        assertThat(sent.get("clientId").asString()).isEqualTo("nansogong");
        assertThat(sent.get("clientSecret").asString()).isEqualTo("local-mall-connect-secret");
        assertThat(sent.get("redirectUri").asString()).isEqualTo("http://localhost:5173/settings/integrations/malls/saebyeok/callback");
    }

    @Test
    void sameStateTwiceIsRejected() throws Exception {
        String state = stateOf(start(storeId, memberId));
        complete(storeId, memberId, state, "c1").andExpect(status().isOk());
        complete(storeId, memberId, state, "c1")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INTEGRATION_MALL_INVALID_STATE"));
        assertThat(integrationCount(storeId)).isEqualTo(1);
    }

    @Test
    void otherMemberStateIsRejected() throws Exception {
        String state = stateOf(start(storeId, memberId));
        Long other = newMember();
        complete(newStore(other), other, state, "c1")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INTEGRATION_MALL_INVALID_STATE"));
    }

    @Test
    void unknownStateIsRejected() throws Exception {
        complete(storeId, memberId, "not-a-state", "c1")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INTEGRATION_MALL_INVALID_STATE"));
    }

    @Test
    void otherStoreIs403() throws Exception {
        Long intruder = newMember();
        mockMvc.perform(as(post(base(storeId) + "/saebyeok/connect-requests"), intruder)).andExpect(status().isForbidden());
        mockMvc.perform(as(get(base(storeId)), intruder)).andExpect(status().isForbidden());
    }

    @Test
    void unknownMallIs404() throws Exception {
        mockMvc.perform(as(post(base(storeId) + "/coupang/connect-requests"), memberId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INTEGRATION_MALL_NOT_FOUND"));
    }

    @Test
    void codeRejectedByMall() throws Exception {
        MALL.reply(400, "{\"error\":\"invalid_grant\"}");
        complete(storeId, memberId, stateOf(start(storeId, memberId)), "c1")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INTEGRATION_MALL_CODE_REJECTED"));
        assertThat(integrationCount(storeId)).isZero();
    }

    @Test
    void mallClientRejectedIsUnavailable() throws Exception {
        MALL.reply(401, "{\"error\":\"invalid_client\"}");
        complete(storeId, memberId, stateOf(start(storeId, memberId)), "c1")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("INTEGRATION_MALL_UNAVAILABLE"));
    }

    @Test
    void callbackRejectsExpiredGrant() throws Exception {
        replyToken("cafe01", Instant.now().minusSeconds(60));
        complete(storeId, memberId, stateOf(start(storeId, memberId)), "c1")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("INTEGRATION_MALL_UNAVAILABLE"));
        assertThat(integrationCount(storeId)).isZero();
        assertThat(redis.hasKey(redisKey(storeId))).isFalse();
    }

    @Test
    void callbackRejectsMalformedGrant() throws Exception {
        MALL.reply(200, "{\"tokenType\":\"Bearer\"}");
        complete(storeId, memberId, stateOf(start(storeId, memberId)), "c1")
                .andExpect(status().isServiceUnavailable());
        assertThat(integrationCount(storeId)).isZero();
    }

    @Test
    void reconnectKeepsIntegrationId() throws Exception {
        long first = connect(storeId, memberId);
        replyToken("cafe02", Instant.now().plus(7, ChronoUnit.DAYS));
        long second = connect(storeId, memberId);
        assertThat(second).isEqualTo(first);
        assertThat(integrationCount(storeId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT external_user_ref FROM integration WHERE integration_id = ?", String.class, first))
                .isEqualTo("cafe02");
    }

    @Test
    void missingRedisValueShowsExpired() throws Exception {
        connect(storeId, memberId);
        redis.delete(redisKey(storeId));
        mockMvc.perform(as(get(base(storeId)), memberId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("EXPIRED"));
        assertThat(jdbc.queryForObject("SELECT status FROM integration WHERE store_id = ?", String.class, storeId)).isEqualTo("EXPIRED");
    }

    @Test
    void disconnectDeletesToken() throws Exception {
        long id = connect(storeId, memberId);
        mockMvc.perform(as(post("/api/stores/" + storeId + "/integrations/" + id + "/disconnect"), memberId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISCONNECTED"));
        assertThat(redis.hasKey(redisKey(storeId))).isFalse();
        mockMvc.perform(as(get(base(storeId)), memberId))
                .andExpect(jsonPath("$[0].status").value("NOT_CONNECTED"))
                .andExpect(jsonPath("$[0].integrationId").value(id));
    }

    @Test
    void sessionTokenFor() throws Exception {
        long id = connect(storeId, memberId);
        assertThat(mallConnectService.sessionTokenFor(storeId, "saebyeok").accessToken()).isEqualTo(TOKEN);

        mockMvc.perform(as(post("/api/stores/" + storeId + "/integrations/" + id + "/disconnect"), memberId)).andExpect(status().isOk());
        assertThatThrownBy(() -> mallConnectService.sessionTokenFor(storeId, "saebyeok"))
                .isInstanceOfSatisfying(MallAuthRequiredException.class, e -> assertThat(e.expired()).isFalse());
    }

    @Test
    void markExpiredDeletesTokenAndExpires() throws Exception {
        connect(storeId, memberId);
        mallConnectService.markExpired(storeId, "saebyeok", Instant.now());
        assertThat(redis.hasKey(redisKey(storeId))).isFalse();
        assertThatThrownBy(() -> mallConnectService.sessionTokenFor(storeId, "saebyeok"))
                .isInstanceOfSatisfying(MallAuthRequiredException.class, e -> assertThat(e.expired()).isTrue());
    }

    // ---- 도우미

    private void replyToken(String accountRef, Instant expiresAt) throws Exception {
        ObjectNode body = (ObjectNode) JSON.readTree(Files.readString(Path.of("../contracts/mall-connect/token.response.json")));
        body.put("accessToken", TOKEN);
        body.put("accountRef", accountRef);
        body.put("expiresAt", expiresAt.toString());
        MALL.reply(200, JSON.writeValueAsString(body));
    }

    private String start(Long store, Long asMember) throws Exception {
        String body = mockMvc.perform(as(post(base(store) + "/saebyeok/connect-requests"), asMember))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.expiresAt").isString())
                .andReturn().getResponse().getContentAsString();
        return JSON.readTree(body).get("authorizeUrl").asString();
    }

    private ResultActions complete(Long store, Long asMember, String state, String code) throws Exception {
        return mockMvc.perform(as(post(base(store) + "/saebyeok/connections"), asMember)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("state", state, "code", code))));
    }

    private long connect(Long store, Long asMember) throws Exception {
        String body = complete(store, asMember, stateOf(start(store, asMember)), "c1")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JSON.readTree(body).get("integrationId").asLong();
    }

    private static String stateOf(String authorizeUrl) {
        return decode(UriComponentsBuilder.fromUriString(authorizeUrl).build().getQueryParams().getFirst("state"));
    }

    private static String decode(String value) {
        return java.net.URLDecoder.decode(value, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String base(Long store) {
        return "/api/stores/" + store + "/integrations/malls";
    }

    private static String redisKey(Long store) {
        return "integration:mall-token:" + store + ":saebyeok";
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, Long asMemberId) {
        return request.with(jwt().jwt(j -> j.subject(String.valueOf(asMemberId))));
    }

    private Long newMember() {
        return memberRepository.save(Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner) {
        return storeRepository.save(Store.create(owner, "%09d1".formatted(owner), "쇼핑몰카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    private int integrationCount(Long store) {
        return jdbc.queryForObject("SELECT count(*) FROM integration WHERE store_id = ?", Integer.class, store);
    }
}
