package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.PurchaseCommandTokenService;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 실행기 쇼핑몰 세션 API (#465): 명령 전용 토큰(X-Command-Token)으로 그 명령 · 매장 · 쇼핑몰의 연결 토큰만 받는다.
 * 사용자 JWT · 내부 토큰으로는 못 들어오고, 연결 없음 · 만료는 409 (실행기는 NEEDS_AUTH 로 보고).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PurchaseExecutorMallSessionFlowTest {

    private static final FakeMallConnect MALL = new FakeMallConnect();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String TOKEN = "tok-secret";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        MALL.register(registry);
        registry.add("app.internal.token", () -> "test-internal-token");
    }

    @AfterAll
    static void stop() {
        MALL.stop();
    }

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired PurchaseCommandTokenService commandTokens;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;

    MockMvc mockMvc;
    Long memberId, storeId;
    UUID commandId;

    @BeforeEach
    void setUp() throws Exception {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId);
        commandId = UUID.randomUUID();
        ObjectNode body = (ObjectNode) JSON.readTree(Files.readString(Path.of("../contracts/mall-connect/token.response.json")));
        body.put("accessToken", TOKEN);
        body.put("expiresAt", Instant.now().plus(7, ChronoUnit.DAYS).toString());
        MALL.reply(200, JSON.writeValueAsString(body));
    }

    @Test
    void returnsTokenForValidCommandToken() throws Exception {
        connect(storeId, memberId);
        String token = issue(commandId, storeId);
        String body = mockMvc.perform(session(commandId, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commandId").value(commandId.toString()))
                .andExpect(jsonPath("$.mallKey").value("saebyeok"))
                .andExpect(jsonPath("$.accessToken").value(TOKEN))
                .andExpect(jsonPath("$.expiresAt").isString())
                .andReturn().getResponse().getContentAsString();
        assertThat(keys(JSON.readTree(body))).isEqualTo(keys(contract("executor.mall-session.response.json")));
    }

    @Test
    void mallSessionReturnsCommandFields() throws Exception {
        connect(storeId, memberId);
        Instant commandExpiresAt = Instant.now().plus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS);
        String token = commandTokens.issue(commandId, storeId, "saebyeok", "CREATE_CHECKOUT", 501L, commandExpiresAt);
        mockMvc.perform(session(commandId, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commandStoreId").value(storeId))
                .andExpect(jsonPath("$.commandType").value("CREATE_CHECKOUT"))
                .andExpect(jsonPath("$.commandExpiresAt").value(commandExpiresAt.toString()));
        assertThat(commandTokens.verify(commandId, token)).get()
                .satisfies(c -> {
                    assertThat(c.executionId()).isEqualTo(501L);
                    assertThat(c.commandExpiresAt()).isEqualTo(commandExpiresAt);
                });
    }

    @Test
    void finishedCommandReturns409() throws Exception {
        connect(storeId, memberId);
        String token = issue(commandId, storeId);
        commandTokens.markFinished(commandId);
        assertThat(commandTokens.isFinished(commandId)).isTrue();
        mockMvc.perform(session(commandId, token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COMMAND_FINISHED"));
    }

    @Test
    void tokenLivesTenMinutesAfterCommandExpiry() throws Exception {
        connect(storeId, memberId);
        String token = commandTokens.issue(commandId, storeId, "saebyeok", "CREATE_CHECKOUT", null, Instant.now().plusSeconds(1));
        Thread.sleep(1500);
        mockMvc.perform(session(commandId, token)).andExpect(status().isOk());
    }

    @Test
    void repeatedCallsWithinCommandAreAllowed() throws Exception {
        connect(storeId, memberId);
        String token = issue(commandId, storeId);
        mockMvc.perform(session(commandId, token)).andExpect(status().isOk());
        mockMvc.perform(session(commandId, token)).andExpect(status().isOk());
    }

    @Test
    void missingTokenIs401() throws Exception {
        mockMvc.perform(get(path(commandId)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_COMMAND_TOKEN"));
    }

    @Test
    void wrongTokenIs401() throws Exception {
        issue(commandId, storeId);
        mockMvc.perform(session(commandId, "wrong-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_COMMAND_TOKEN"));
    }

    @Test
    void tokenForOtherCommandIsRejected() throws Exception {
        connect(storeId, memberId);
        String tokenA = issue(commandId, storeId);
        mockMvc.perform(session(UUID.randomUUID(), tokenA)).andExpect(status().isUnauthorized());
    }

    @Test
    void malformedCommandIdIs401() throws Exception {
        String token = issue(commandId, storeId);
        mockMvc.perform(get("/executor/commands/not-a-uuid/mall-session").header("X-Command-Token", token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void userJwtCannotEnter() throws Exception {
        mockMvc.perform(get(path(commandId)).with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void internalTokenCannotEnter() throws Exception {
        mockMvc.perform(get(path(commandId)).header("X-Internal-Token", "test-internal-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void revokedTokenIs401() throws Exception {
        connect(storeId, memberId);
        String token = issue(commandId, storeId);
        commandTokens.revoke(token);
        mockMvc.perform(session(commandId, token)).andExpect(status().isUnauthorized());
    }

    @Test
    void expiredCommandTokenIs401() throws Exception {
        connect(storeId, memberId);
        // 토큰 유효 = 명령 만료 + 10분 (contracts/executor 주고받기): 명령 만료가 9분 59초 전이면 1초 뒤 토큰도 끝난다
        String token = commandTokens.issue(commandId, storeId, "saebyeok", "CREATE_CHECKOUT", null, Instant.now().minus(10, ChronoUnit.MINUTES).plusSeconds(1));
        Thread.sleep(1500);
        mockMvc.perform(session(commandId, token)).andExpect(status().isUnauthorized());
    }

    @Test
    void unknownCommandTypeCannotBeIssued() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> commandTokens.issue(commandId, storeId, "saebyeok", "PLACE_ORDER", null, Instant.now().plusSeconds(60)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void storedTokenWithUnknownCommandTypeIs401() throws Exception {
        connect(storeId, memberId);
        String token = "planted-" + UUID.randomUUID();
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        redis.opsForValue().set("purchase:command-token:" + hash, JSON.writeValueAsString(Map.of(
                "commandId", commandId.toString(), "storeId", storeId, "mallKey", "saebyeok", "commandType", "PLACE_ORDER")), java.time.Duration.ofMinutes(5));
        mockMvc.perform(session(commandId, token)).andExpect(status().isUnauthorized());
    }

    @Test
    void notConnectedReturns409() throws Exception {
        String token = issue(commandId, storeId);
        mockMvc.perform(session(commandId, token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(contract("executor.mall-session.auth-required.json").get("code").asString()));
    }

    @Test
    void expiredConnectionReturns409() throws Exception {
        connect(storeId, memberId);
        redis.delete("integration:mall-token:" + storeId + ":saebyeok");
        String token = issue(commandId, storeId);
        mockMvc.perform(session(commandId, token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(contract("executor.mall-session.session-expired.json").get("code").asString()));
        assertThat(jdbc.queryForObject("SELECT status FROM integration WHERE store_id = ?", String.class, storeId)).isEqualTo("EXPIRED");
    }

    @Test
    void otherStoreTokenGetsOnlyItsOwnStore() throws Exception {
        connect(storeId, memberId);
        Long otherMember = newMember();
        Long otherStore = newStore(otherMember);
        String token = issue(commandId, otherStore);
        mockMvc.perform(session(commandId, token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MALL_AUTH_REQUIRED"));
    }

    // ---- 도우미

    private String issue(UUID command, Long store) {
        return commandTokens.issue(command, store, "saebyeok", "CREATE_CHECKOUT", null, Instant.now().plus(10, ChronoUnit.MINUTES));
    }

    private static String path(UUID command) {
        return "/executor/commands/" + command + "/mall-session";
    }

    private static MockHttpServletRequestBuilder session(UUID command, String token) {
        return get(path(command)).header("X-Command-Token", token);
    }

    private void connect(Long store, Long asMember) throws Exception {
        String base = "/api/stores/" + store + "/integrations/malls/saebyeok";
        String started = mockMvc.perform(as(post(base + "/connect-requests"), asMember))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String url = JSON.readTree(started).get("authorizeUrl").asString();
        String state = URLDecoder.decode(UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst("state"), StandardCharsets.UTF_8);
        mockMvc.perform(as(post(base + "/connections"), asMember)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("state", state, "code", "c1"))))
                .andExpect(status().isOk());
    }

    private static JsonNode contract(String file) throws Exception {
        return JSON.readTree(Files.readString(Path.of("../contracts/mall-connect/" + file)));
    }

    private static Set<String> keys(JsonNode node) {
        Set<String> keys = new HashSet<>();
        node.propertyNames().forEach(keys::add);
        return keys;
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, Long asMemberId) {
        return request.with(jwt().jwt(j -> j.subject(String.valueOf(asMemberId))));
    }

    private Long newMember() {
        return memberRepository.save(Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner) {
        return storeRepository.save(Store.create(owner, "%09d1".formatted(owner), "실행기카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }
}
