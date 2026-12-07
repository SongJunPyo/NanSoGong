package com.nansogong;

import com.nansogong.common.AppProperties;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.AgentTrendKeywordClient;
import com.nansogong.service.AgentTrendKeywordJob;
import com.nansogong.service.AgentTrendKeywordService;
import com.nansogong.service.StoreService;
import net.javacrumbs.shedlock.core.LockProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 카페 트렌드 키워드 보관 · 조회 (#441). Python 은 가짜 서버(FakeAiService)라 실제 Claude 호출은 없다.
 * 보관 없음 · baseDate 14일 지남 → 호출 · 30일 보관 / 14일 안 지남 → 호출 안 함 / Python 실패 → 저장 안 함 (이전 결과 유지) /
 * 근거 글 날짜 형식이 달라도 보관 / 조회는 Python 을 부르지 않음 / 남의 매장 403.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class AgentTrendKeywordFlowTest {

    static final String TOKEN = "trend-keyword-ai-service-token";
    static final String KEY = "trend-keywords";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FakeAiService AI = new FakeAiService();
    /** 2026-12-04 15:30 UTC = 2026-12-05 00:30 KST: 기준일은 한국 날짜다 */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-04T15:30:00Z"), ZoneOffset.UTC);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.ai-service.base-url", AI::baseUrl);
        registry.add("app.ai-service.token", () -> TOKEN);
    }

    @AfterAll
    static void stop() {
        AI.stop();
    }

    @Autowired WebApplicationContext context;
    @Autowired AgentTrendKeywordService service;
    @Autowired StoreService storeService;
    @Autowired StringRedisTemplate redis;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired LockProvider lockProvider;
    @Autowired AppProperties props;

    MockMvc mvc;
    Long memberId, storeId;

    @BeforeEach
    void setUp() {
        AI.reset();
        redis.delete(KEY);
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId);
    }

    @Test
    void 응답을_기다리는_시간은_10분이다() {
        assertThat(props.aiService().trendReadTimeout()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void 계약_응답을_보관하고_화면_모양으로_준다() throws Exception {
        AI.replies.add(new FakeAiService.Reply(200, contractResponse()));

        assertThat(service.refreshIfStale(CLOCK)).isEqualTo(new AgentTrendKeywordService.Refresh(true, true));

        assertThat(AI.paths).containsExactly("/trend-keywords");
        assertThat(AI.tokens).containsExactly(TOKEN);
        assertThat(JSON.readTree(AI.bodies.get(0)).get("baseDate").asString()).isEqualTo("2026-12-05");
        // 값 = 응답 JSON 그대로, 30일 보관
        assertThat(JSON.readTree(redis.opsForValue().get(KEY))).isEqualTo(JSON.readTree(contractResponse()));
        assertThat(redis.getExpire(KEY)).isBetween(Duration.ofDays(30).minusMinutes(1).toSeconds(), Duration.ofDays(30).toSeconds());

        JsonNode contract = JSON.readTree(contractResponse());
        view().andExpect(status().isOk())
                .andExpect(jsonPath("$.baseDate").value("2026-12-04"))
                .andExpect(jsonPath("$.model").doesNotExist())
                .andExpect(jsonPath("$.keywords", hasSize(contract.get("keywords").size())))
                .andExpect(jsonPath("$.keywords[0].keyword").value(contract.get("keywords").get(0).get("keyword").asString()))
                .andExpect(jsonPath("$.keywords[0].reason").value(contract.get("keywords").get(0).get("reason").asString()))
                .andExpect(jsonPath("$.keywords[0].sources[0].title").value(contract.get("keywords").get(0).get("sources").get(0).get("title").asString()))
                .andExpect(jsonPath("$.keywords[0].sources[0].url").value(contract.get("keywords").get(0).get("sources").get(0).get("url").asString()))
                .andExpect(jsonPath("$.keywords[0].sources[0].date").value("2026-12-01"))
                .andExpect(jsonPath("$.keywords[2].sources[0].date").value("2026-12-02"));
        assertThat(AI.calls.get()).isEqualTo(1);   // 조회는 Python 을 부르지 않는다
    }

    @Test
    void 보관된_결과가_있으면_부르지_않는다() throws Exception {
        redis.opsForValue().set(KEY, contractResponse(), Duration.ofDays(3));

        assertThat(service.refreshIfStale(CLOCK)).isEqualTo(new AgentTrendKeywordService.Refresh(false, false));
        assertThat(AI.calls.get()).isZero();
        assertThat(redis.getExpire(KEY)).isLessThanOrEqualTo(Duration.ofDays(3).toSeconds());   // 보관 기간을 늘리지 않는다
    }

    @Test
    void 보관된_결과가_13일째면_부르지_않는다() throws Exception {
        redis.opsForValue().set(KEY, withBaseDate("2026-11-22"), Duration.ofDays(20));   // 오늘(12-05)보다 13일 전

        assertThat(service.refreshIfStale(CLOCK)).isEqualTo(new AgentTrendKeywordService.Refresh(false, false));
        assertThat(AI.calls.get()).isZero();
    }

    @Test
    void 보관된_결과가_14일_지나면_새로_받아_덮어쓴다() throws Exception {
        redis.opsForValue().set(KEY, withBaseDate("2026-11-21"), Duration.ofDays(20));   // 오늘(12-05)보다 14일 전, 키는 아직 있음
        AI.replies.add(new FakeAiService.Reply(200, contractResponse()));

        assertThat(service.refreshIfStale(CLOCK)).isEqualTo(new AgentTrendKeywordService.Refresh(true, true));
        assertThat(AI.calls.get()).isEqualTo(1);
        assertThat(JSON.readTree(redis.opsForValue().get(KEY))).isEqualTo(JSON.readTree(contractResponse()));
    }

    @Test
    void 새로_받기에_실패하면_이전_결과가_남는다() throws Exception {
        String old = withBaseDate("2026-11-21");
        redis.opsForValue().set(KEY, old, Duration.ofDays(20));
        AI.reply(502, "TREND_KEYWORDS_FAILED");

        assertThat(service.refreshIfStale(CLOCK)).isEqualTo(new AgentTrendKeywordService.Refresh(true, false));
        assertThat(redis.opsForValue().get(KEY)).isEqualTo(old);
        view().andExpect(status().isOk()).andExpect(jsonPath("$.baseDate").value("2026-11-21"));
    }

    @Test
    void 근거_글_날짜_형식이_달라도_보관하고_그대로_준다() throws Exception {
        ObjectNode reply = (ObjectNode) JSON.readTree(contractResponse());
        ObjectNode source = (ObjectNode) reply.get("keywords").get(0).get("sources").get(0);
        source.put("date", "2026년 12월 1일");
        ObjectNode second = (ObjectNode) reply.get("keywords").get(0).get("sources").get(1);
        second.put("date", "2026-11-30T09:00");
        AI.replies.add(new FakeAiService.Reply(200, JSON.writeValueAsString(reply)));

        assertThat(service.refreshIfStale(CLOCK)).isEqualTo(new AgentTrendKeywordService.Refresh(true, true));
        view().andExpect(status().isOk())
                .andExpect(jsonPath("$.keywords[0].sources[0].date").value("2026년 12월 1일"))
                .andExpect(jsonPath("$.keywords[0].sources[1].date").value("2026-11-30T09:00"));
    }

    @Test
    void Python_이_실패하면_저장하지_않고_다시_부르지_않는다() {
        AI.reply(502, "TREND_KEYWORDS_FAILED");
        assertThat(service.refreshIfStale(CLOCK)).isEqualTo(new AgentTrendKeywordService.Refresh(true, false));
        AI.reply(503, "TREND_NOT_READY");
        assertThat(service.refreshIfStale(CLOCK)).isEqualTo(new AgentTrendKeywordService.Refresh(true, false));
        AI.replies.add(new FakeAiService.Reply(200, "{\"baseDate\":\"2026-12-05\",\"model\":\"m\",\"keywords\":[]}"));   // 키워드 0개
        assertThat(service.refreshIfStale(CLOCK)).isEqualTo(new AgentTrendKeywordService.Refresh(true, false));

        assertThat(AI.calls.get()).isEqualTo(3);   // 회차마다 한 번씩만
        assertThat(redis.hasKey(KEY)).isFalse();
    }

    @Test
    void 연결에_실패하면_저장하지_않는다() {
        AppProperties closedProps = mock(AppProperties.class);
        when(closedProps.aiService()).thenReturn(new AppProperties.AiService("http://127.0.0.1:1", TOKEN, Duration.ofSeconds(30), Duration.ofSeconds(1)));
        RestClient closed = RestClient.builder().baseUrl("http://127.0.0.1:1").build();
        AgentTrendKeywordService closedService = new AgentTrendKeywordService(
                new AgentTrendKeywordClient(closed, closedProps, JSON), redis, storeService, JSON);

        assertThat(closedService.refreshIfStale(CLOCK)).isEqualTo(new AgentTrendKeywordService.Refresh(true, false));
        assertThat(redis.hasKey(KEY)).isFalse();
    }

    @Test
    void 정기_작업은_잠금을_잡고_한_번만_부른다() throws Exception {
        AI.replies.add(new FakeAiService.Reply(200, contractResponse()));
        String lockName = "agentTrendKeyword-test-" + UUID.randomUUID();

        assertThat(new AgentTrendKeywordJob(service, lockProvider, lockName).runLocked())
                .contains(new AgentTrendKeywordService.Refresh(true, true));
        // 같은 회차(잠금 유지 중)는 다른 서버가 다시 돌지 않는다
        assertThat(new AgentTrendKeywordJob(service, lockProvider, lockName).runLocked()).isEqualTo(Optional.empty());
        assertThat(AI.calls.get()).isEqualTo(1);
        assertThat(redis.hasKey(KEY)).isTrue();
    }

    @Test
    void 보관된_결과가_없으면_빈_결과() throws Exception {
        view().andExpect(status().isOk())
                .andExpect(jsonPath("$.baseDate").value(nullValue()))
                .andExpect(jsonPath("$.keywords", hasSize(0)));
        assertThat(AI.calls.get()).isZero();
    }

    @Test
    void 남의_매장은_403() throws Exception {
        redis.opsForValue().set(KEY, contractResponse(), Duration.ofDays(1));
        Long other = newStore(newMember());

        mvc.perform(get("/api/stores/" + other + "/agent/trend-keywords").with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    private ResultActions view() throws Exception {
        return mvc.perform(get("/api/stores/" + storeId + "/agent/trend-keywords").with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }

    /** 계약 응답에서 baseDate 만 바꾼 것 */
    private static String withBaseDate(String baseDate) throws Exception {
        ObjectNode reply = (ObjectNode) JSON.readTree(contractResponse());
        reply.put("baseDate", baseDate);
        return JSON.writeValueAsString(reply);
    }

    private static String contractResponse() throws Exception {
        return Files.readString(Path.of("..", "contracts", "trend-keywords", "response.json"));
    }

    private Long newMember() {
        return memberRepository.save(Member.create("a" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
    }

    private Long newStore(Long member) {
        return storeRepository.save(Store.create(member, "%09d4".formatted(member), "트렌드카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }
}
