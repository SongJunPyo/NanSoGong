package com.nansogong;

import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 쿠폰 추천안 재생성 요청 (구현-2-7 ②, #195). Python 은 가짜 서버(FakeAiService)라 실제 모델 호출은 없다.
 * 재생성 요청 → (Python 대신) 맥락 조회 · 제안 저장 · 완료 보고 → 사장님 조회 API 로 새 버전을 본다.
 */
@SpringBootTest(properties = {"app.internal.token=" + CouponRegenerateFlowTest.INTERNAL, "app.inventory.deduct-job-enabled=false"})
@Import(TestcontainersConfig.class)
class CouponRegenerateFlowTest {

    static final String TOKEN = "coupon-regen-ai-token";
    static final String INTERNAL = "coupon-regen-internal-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FakeAiService AI = new FakeAiService();
    private static final String REQUEST = "주말 오후로 바꾸고 할인은 조금 줄여 주세요";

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
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired AgentJobRepository agentJobRepository;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId;

    @BeforeEach
    void setUp() {
        AI.reset();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("r" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d4".formatted(memberId), "재생성카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    @Test
    void 재생성하면_같은_업무_키로_작업을_넘기고_저장하면_REGENERATE_REQUESTED_새_버전() throws Exception {
        long base = firstSuggestion();
        String key = "coupon:store:" + storeId + ":0";

        long jobId = jobId(regenerate(base, REQUEST).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobType").value("COUPON_SUGGEST")));
        assertThat(agentJobRepository.findById(jobId).orElseThrow().getWorkflowKey()).isEqualTo(key);
        JsonNode sent = JSON.readTree(AI.bodies.get(AI.bodies.size() - 1));
        assertThat(sent.get("workflowKey").asString()).isEqualTo(key);
        assertThat(sent.get("input").get("baseSuggestionId").asLong()).isEqualTo(base);
        assertThat(sent.get("input").get("request").asString()).isEqualTo(REQUEST);
        int calls = AI.calls.get();

        // 진행 중이면 409: 그 작업을 돌려주면 새 요청 문구가 어디에도 남지 않는다 (Python 을 다시 부르지 않는다)
        regenerate(base, "다른 요청").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_SUGGESTION_JOB_RUNNING"));
        assertThat(AI.calls.get()).isEqualTo(calls);
        assertThat(agentJobRepository.findById(jobId).orElseThrow().getRequestParams()).containsEntry("request", REQUEST);

        // 맥락에 기준 제안이 들어간다
        internal(get("/internal/ai-jobs/" + jobId + "/coupon-context"))
                .andExpect(jsonPath("$.baseSuggestion.suggestionId").value(base))
                .andExpect(jsonPath("$.baseSuggestion.version").value(1))
                .andExpect(jsonPath("$.baseSuggestion.status").value("PENDING"))
                .andExpect(jsonPath("$.baseSuggestion.payload.name").value("평일 오후 라떼 500원 할인"))
                .andExpect(jsonPath("$.baseSuggestion.evidence").isMap());

        long regenerated = save(jobId);
        finish(jobId);
        owner(regenerated).andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.changeSource").value("REGENERATE_REQUESTED"))
                .andExpect(jsonPath("$.parentSuggestionId").value(base))
                .andExpect(jsonPath("$.changeReason").value(REQUEST))
                .andExpect(jsonPath("$.status").value("PENDING"));
        owner(base).andExpect(jsonPath("$.status").value("SUPERSEDED"));
    }

    @Test
    void 재생성이_아닌_작업의_맥락은_baseSuggestion_null이고_저장은_AI_GENERATED() throws Exception {
        long jobId = jobId(user(post("/api/stores/" + storeId + "/coupons/suggestion-jobs")).andExpect(status().isAccepted()));
        internal(get("/internal/ai-jobs/" + jobId + "/coupon-context")).andExpect(jsonPath("$.baseSuggestion").isEmpty());
        owner(save(jobId)).andExpect(jsonPath("$.changeSource").value("AI_GENERATED")).andExpect(jsonPath("$.changeReason").isEmpty());
    }

    @Test
    void 새_추천_작업이_도는_중에도_다른_업무의_추천은_재생성되고_진행_중_작업은_업무별로_보인다() throws Exception {
        long base = firstSuggestion();
        long fresh = startJob();                                               // 새 추천은 새 업무 키라 base 의 업무와 다르다
        long regen = jobId(regenerate(base, REQUEST).andExpect(status().isAccepted()));

        String running = "/api/stores/" + storeId + "/coupons/suggestion-jobs/running-job";
        user(get(running)).andExpect(jsonPath("$.runningJob.jobId").value(fresh));
        user(get(running).param("suggestionId", String.valueOf(base))).andExpect(jsonPath("$.runningJob.jobId").value(regen));
        assertThat(agentJobRepository.findById(fresh).orElseThrow().getRequestParams()).doesNotContainKey("request");
    }

    @Test
    void 쿠폰이_아닌_작업은_같은_이름의_입력이_있어도_재생성으로_저장하지_않는다() throws Exception {
        long recipeJob = agentJobRepository.save(AgentJob.create(storeId, memberId, AgentJobType.RECIPE_DRAFT, "recipe:" + UUID.randomUUID(),
                Map.of("baseSuggestionId", 1L, "request", "섞이면 안 되는 문구"), Instant.now().plus(Duration.ofMinutes(10)))).getId();
        AgentJob job = agentJobRepository.findById(recipeJob).orElseThrow();
        String body = JSON.writeValueAsString(Map.of("workflowKey", job.getWorkflowKey(), "suggestionType", "MENU",
                "title", "레시피 초안", "payload", Map.of(), "evidence", Map.of()));
        String result = internal(post("/internal/ai-jobs/" + recipeJob + "/suggestions").contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getContentAsString();
        owner(JSON.readTree(result).get("suggestionId").asLong())
                .andExpect(jsonPath("$.changeSource").value("AI_GENERATED")).andExpect(jsonPath("$.changeReason").isEmpty());
    }

    @Test
    void 보완_필요와_보류도_재생성할_수_있다() throws Exception {
        long base = firstSuggestion();
        jdbc.update("UPDATE suggestion SET status = 'NEEDS_FIX' WHERE suggestion_id = ?", base);
        long jobId = jobId(regenerate(base, REQUEST).andExpect(status().isAccepted()));
        owner(save(jobId)).andExpect(jsonPath("$.parentSuggestionId").value(base));
        finish(jobId);

        long latest = latestSuggestion();
        jdbc.update("UPDATE suggestion SET status = 'ON_HOLD' WHERE suggestion_id = ?", latest);
        regenerate(latest, REQUEST).andExpect(status().isAccepted());
    }

    @Test
    void 옛_버전_결정된_버전은_409_다른_업무의_결정_전_추천은_재생성된다() throws Exception {
        long first = firstSuggestion();
        long regen = jobId(regenerate(first, REQUEST).andExpect(status().isAccepted()));
        long second = save(regen);
        finish(regen);
        regenerate(first, REQUEST).andExpect(status().isConflict());           // 대체된 옛 버전

        jdbc.update("UPDATE suggestion SET status = 'REJECTED' WHERE suggestion_id = ?", second);
        regenerate(second, REQUEST).andExpect(status().isConflict());          // 반려 (결정된 버전)
        jdbc.update("UPDATE suggestion SET status = 'APPROVED' WHERE suggestion_id = ?", second);
        regenerate(second, REQUEST).andExpect(status().isConflict());          // 승인

        // 다른 업무가 승인됐어도 따로 받은 결정 전 추천은 다시 추천받을 수 있다 (추천이 업무마다 따로 쌓인다)
        long otherJob = otherWorkflowJob();
        long other = save(otherJob);
        finish(otherJob);
        regenerate(other, REQUEST).andExpect(status().isAccepted());
    }

    @Test
    void 요청_문구가_없거나_300자를_넘으면_400() throws Exception {
        long base = firstSuggestion();
        regenerate(base, " ").andExpect(status().isBadRequest());
        regenerate(base, "가".repeat(301)).andExpect(status().isBadRequest());
        regenerate(base, "가".repeat(300)).andExpect(status().isAccepted());
    }

    @Test
    void 다른_매장은_403_다른_매장_제안은_404() throws Exception {
        long base = firstSuggestion();
        Long stranger = memberRepository.save(Member.create("s" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        mvc.perform(post(regenerationsOf(base)).with(jwt().jwt(j -> j.subject(String.valueOf(stranger))))
                        .contentType(MediaType.APPLICATION_JSON).content(body(REQUEST)))
                .andExpect(status().isForbidden());

        Long otherStore = storeRepository.save(Store.create(stranger, "%09d5".formatted(stranger), "남의카페", "남", LocalDate.of(2026, 1, 1))).getId();
        mvc.perform(post("/api/stores/" + otherStore + "/coupons/suggestions/" + base + "/regenerations")
                        .with(jwt().jwt(j -> j.subject(String.valueOf(stranger))))
                        .contentType(MediaType.APPLICATION_JSON).content(body(REQUEST)))
                .andExpect(status().isNotFound());
    }

    // ---- 도우미 ----

    /** 첫 쿠폰 제안 (버전 1, 검토 대기) */
    private long firstSuggestion() throws Exception {
        long jobId = startJob();
        long suggestion = save(jobId);
        finish(jobId);
        return suggestion;
    }

    private long startJob() throws Exception {
        long jobId = jobId(user(post("/api/stores/" + storeId + "/coupons/suggestion-jobs")));
        return jobId;
    }

    private long latestSuggestion() {
        return jdbc.queryForObject("SELECT max(suggestion_id) FROM suggestion WHERE store_id = ?", Long.class, storeId);
    }

    private long otherWorkflowJob() {
        return agentJobRepository.save(AgentJob.create(storeId, memberId, AgentJobType.COUPON_SUGGEST, "coupon:store:" + storeId + ":old-" + UUID.randomUUID(),
                Map.of(), Instant.now().plus(Duration.ofMinutes(10)))).getId();
    }

    private ResultActions regenerate(long suggestionId, String request) throws Exception {
        return user(post(regenerationsOf(suggestionId)).contentType(MediaType.APPLICATION_JSON).content(body(request)));
    }

    private String regenerationsOf(long suggestionId) {
        return "/api/stores/" + storeId + "/coupons/suggestions/" + suggestionId + "/regenerations";
    }

    private static String body(String request) {
        return JSON.writeValueAsString(Map.of("request", request));
    }

    private long save(long jobId) throws Exception {
        AgentJob job = agentJobRepository.findById(jobId).orElseThrow();
        String body = JSON.writeValueAsString(Map.of("workflowKey", job.getWorkflowKey(), "suggestionType", "COUPON",
                "title", "쿠폰 제안", "payload", Map.of("name", "평일 오후 라떼 500원 할인"), "evidence", Map.of()));
        String result = internal(post("/internal/ai-jobs/" + jobId + "/suggestions").contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getContentAsString();
        return JSON.readTree(result).get("suggestionId").asLong();
    }

    /** Python 대신 완료 보고 (제안을 저장한 뒤에만 SUCCEEDED 로 끝낼 수 있다) */
    private void finish(long jobId) throws Exception {
        internal(post("/internal/ai-jobs/" + jobId + "/reports").contentType(MediaType.APPLICATION_JSON)
                .content("{\"seq\":1,\"status\":\"SUCCEEDED\",\"step\":\"save\"}"));
    }

    private ResultActions internal(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Internal-Token", INTERNAL)).andExpect(status().isOk());
    }

    private ResultActions owner(long suggestionId) throws Exception {
        return user(get("/api/stores/" + storeId + "/agent/suggestions/" + suggestionId)).andExpect(status().isOk());
    }

    private long jobId(ResultActions result) throws Exception {
        return JSON.readTree(result.andReturn().getResponse().getContentAsString()).get("jobId").asLong();
    }

    private ResultActions user(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }
}
