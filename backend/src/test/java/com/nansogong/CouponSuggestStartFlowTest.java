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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 쿠폰 제안 시작 · 보류 저장 (#151). Python 은 가짜 서버(FakeAiService)라 실제 모델 호출은 없다.
 * 시작 → (Python 대신) 내부 API 로 제안 저장 · 완료 보고 → 사장님 조회 API 로 상태를 본다.
 */
@SpringBootTest(properties = {"app.internal.token=" + CouponSuggestStartFlowTest.INTERNAL, "app.inventory.deduct-job-enabled=false"})
@Import(TestcontainersConfig.class)
class CouponSuggestStartFlowTest {

    static final String TOKEN = "coupon-ai-service-token";
    static final String INTERNAL = "coupon-start-internal-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FakeAiService AI = new FakeAiService();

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
    String start;

    @BeforeEach
    void setUp() {
        AI.reset();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("p" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d3".formatted(memberId), "쿠폰카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        start = "/api/stores/" + storeId + "/coupons/suggestion-jobs";
    }

    @Test
    void 시작하면_202_Python에_쿠폰_작업을_넘기고_진행_중이면_그_작업을_200으로() throws Exception {
        long jobId = jobId(user(post(start)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobType").value("COUPON_SUGGEST"))
                .andExpect(jsonPath("$.status").value("PENDING")));
        assertThat(AI.calls.get()).isEqualTo(1);
        JsonNode sent = JSON.readTree(AI.bodies.get(0));
        assertThat(sent.get("jobType").asString()).isEqualTo("COUPON_SUGGEST");
        assertThat(sent.get("workflowKey").asString()).isEqualTo("coupon:store:" + storeId + ":0");
        assertThat(sent.get("input").isObject() && sent.get("input").isEmpty()).isTrue();   // 작업 입력은 지금 빈 객체 (계약 README)

        long again = jobId(user(post(start)).andExpect(status().isOk()));
        assertThat(again).isEqualTo(jobId);
        assertThat(AI.calls.get()).isEqualTo(1);
    }

    @Test
    void 진행_중_작업_조회는_없으면_null_시작하면_그_작업_끝나면_다시_null() throws Exception {
        String running = start + "/running-job";
        user(get(running)).andExpect(status().isOk()).andExpect(jsonPath("$.runningJob").value(nullValue()));

        long jobId = jobId(user(post(start)).andExpect(status().isAccepted()));
        user(get(running)).andExpect(status().isOk())
                .andExpect(jsonPath("$.runningJob.jobId").value(jobId))
                .andExpect(jsonPath("$.runningJob.jobType").value("COUPON_SUGGEST"))
                .andExpect(jsonPath("$.runningJob.status").value("PENDING"));

        save(jobId, Map.of(), "PENDING");
        finish(jobId);
        user(get(running)).andExpect(status().isOk()).andExpect(jsonPath("$.runningJob").value(nullValue()));
    }

    @Test
    void 다른_매장의_진행_중_작업은_볼_수_없다() throws Exception {
        user(post(start)).andExpect(status().isAccepted());
        Long other = memberRepository.save(Member.create("o" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        mvc.perform(get(start + "/running-job").with(jwt().jwt(j -> j.subject(String.valueOf(other))))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void 새_추천은_새_업무_키라_기존_추천을_대체하지_않고_따로_쌓인다() throws Exception {
        long first = jobId(user(post(start)).andExpect(status().isAccepted()));
        long firstSuggestion = save(first, Map.of(), "PENDING");
        finish(first);

        // 결정 전에 새로 추천받아도 새 업무 → 기존 추천은 검토 대기 그대로
        long second = jobId(user(post(start)).andExpect(status().isAccepted()));
        assertThat(workflowKey(second)).isEqualTo("coupon:store:" + storeId + ":" + firstSuggestion);
        long secondSuggestion = save(second, Map.of(), null);
        finish(second);
        owner(firstSuggestion).andExpect(jsonPath("$.status").value("PENDING"));
        owner(secondSuggestion).andExpect(jsonPath("$.version").value(1));
        user(get("/api/stores/" + storeId + "/agent/suggestions?type=COUPON&status=PENDING")).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2));

        // 하나를 승인해도(구현-2-8 전이라 DB 로 표시) 다른 추천은 그대로, 다음 추천은 또 새 업무 → 승인 쿠폰과 키가 겹치지 않는다
        jdbc.update("UPDATE suggestion SET status = 'APPROVED' WHERE suggestion_id = ?", firstSuggestion);
        long third = jobId(user(post(start)).andExpect(status().isAccepted()));
        assertThat(workflowKey(third)).isEqualTo("coupon:store:" + storeId + ":" + secondSuggestion);
        owner(firstSuggestion).andExpect(jsonPath("$.status").value("APPROVED"));
        owner(secondSuggestion).andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void 새_추천이_도는_중에_다른_추천의_다시_추천_결과가_저장돼도_같은_작업을_돌려준다() throws Exception {
        long first = jobId(user(post(start)).andExpect(status().isAccepted()));
        long firstSuggestion = save(first, Map.of(), "PENDING");
        finish(first);

        long regen = jobId(user(post("/api/stores/" + storeId + "/coupons/suggestions/" + firstSuggestion + "/regenerations")
                .contentType(MediaType.APPLICATION_JSON).content("{\"request\":\"할인을 줄여 주세요\"}")).andExpect(status().isAccepted()));
        long fresh = jobId(user(post(start)).andExpect(status().isAccepted()));
        save(regen, Map.of(), "PENDING");                                       // 새 추천보다 다시 추천 결과가 먼저 저장된다
        finish(regen);
        int calls = AI.calls.get();

        assertThat(jobId(user(post(start)).andExpect(status().isOk()))).isEqualTo(fresh);   // 작업을 더 만들지 않는다
        assertThat(AI.calls.get()).isEqualTo(calls);
        user(get(start + "/running-job")).andExpect(jsonPath("$.runningJob.jobId").value(fresh));
    }

    @Test
    void 사전_점검_보류는_쌓이지_않고_다음_새_추천이_대체한다() throws Exception {
        Map<String, Object> precheck = Map.of("stage", "PRECHECK",
                "issues", java.util.List.of(Map.of("code", "NO_COUPON_SETTINGS", "message", "설정을 저장해 주세요")));
        long first = jobId(user(post(start)).andExpect(status().isAccepted()));
        long firstHold = save(first, precheck, "NEEDS_FIX", Map.of());
        finish(first);

        long second = jobId(user(post(start)).andExpect(status().isAccepted()));
        assertThat(workflowKey(second)).isEqualTo(workflowKey(first));          // 보류 추천의 업무를 이어 쓴다
        long secondHold = save(second, precheck, "NEEDS_FIX", Map.of());
        finish(second);
        owner(firstHold).andExpect(jsonPath("$.status").value("SUPERSEDED"));

        long third = jobId(user(post(start)).andExpect(status().isAccepted()));
        long ready = save(third, Map.of(), "PENDING");                          // 설정을 채운 뒤 받은 추천도 보류를 대체한다
        finish(third);
        owner(secondHold).andExpect(jsonPath("$.status").value("SUPERSEDED"));
        user(get("/api/stores/" + storeId + "/agent/suggestions?type=COUPON&status=PENDING&status=NEEDS_FIX")).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));

        long fourth = jobId(user(post(start)).andExpect(status().isAccepted()));   // 조건이 있는 추천 다음은 새 업무
        assertThat(workflowKey(fourth)).isEqualTo("coupon:store:" + storeId + ":" + ready);
    }

    @Test
    void 추천_번호로_진행_중_작업을_찾으면_그_추천의_업무만_본다() throws Exception {
        long first = jobId(user(post(start)).andExpect(status().isAccepted()));
        long firstSuggestion = save(first, Map.of(), "PENDING");
        finish(first);
        long fresh = jobId(user(post(start)).andExpect(status().isAccepted()));   // 다른 업무의 새 추천 작업

        user(get(start + "/running-job")).andExpect(status().isOk()).andExpect(jsonPath("$.runningJob.jobId").value(fresh));
        user(get(start + "/running-job").param("suggestionId", String.valueOf(firstSuggestion))).andExpect(status().isOk())
                .andExpect(jsonPath("$.runningJob").value(nullValue()));

        user(get(start + "/running-job").param("suggestionId", "999999999")).andExpect(status().isNotFound());
        long recipe = save(job(AgentJobType.RECIPE_DRAFT), Map.of(), null);
        user(get(start + "/running-job").param("suggestionId", String.valueOf(recipe))).andExpect(status().isNotFound());
    }

    @Test
    void 보류_저장_사전점검과_검증실패는_NEEDS_FIX() throws Exception {
        long precheck = save(job(AgentJobType.COUPON_SUGGEST), Map.of("stage", "PRECHECK",
                "issues", java.util.List.of(Map.of("code", "NO_COUPON_SETTINGS", "message", "설정을 저장해 주세요"))), "NEEDS_FIX", Map.of());
        owner(precheck).andExpect(jsonPath("$.status").value("NEEDS_FIX"))
                .andExpect(jsonPath("$.evidence.stage").value("PRECHECK"))
                .andExpect(jsonPath("$.evidence.issues[0].code").value("NO_COUPON_SETTINGS"))
                .andExpect(jsonPath("$.payload").isEmpty());

        long validation = save(job(AgentJobType.COUPON_SUGGEST), Map.of("stage", "VALIDATION"), "NEEDS_FIX", Map.of("name", "평일 오후 라떼"));
        owner(validation).andExpect(jsonPath("$.status").value("NEEDS_FIX"))
                .andExpect(jsonPath("$.payload.name").value("평일 오후 라떼"));

        // status 를 보내지 않으면(레시피 · 신메뉴와 같은 모양) 검토 대기
        long plain = save(job(AgentJobType.COUPON_SUGGEST), Map.of(), null);
        owner(plain).andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void 잘못된_저장_상태는_400이고_저장되지_않는다() throws Exception {
        long coupon = job(AgentJobType.COUPON_SUGGEST);
        saveCall(coupon, body(coupon, Map.of("stage", "VALIDATION"), "APPROVED", Map.of())).andExpect(status().isBadRequest());   // PENDING · NEEDS_FIX 만
        saveCall(coupon, body(coupon, Map.of(), "NEEDS_FIX", Map.of())).andExpect(status().isBadRequest());                         // stage 없음
        saveCall(coupon, body(coupon, Map.of("stage", "PRECHECK"), "NEEDS_FIX", Map.of("name", "x"))).andExpect(status().isBadRequest());   // 사전 점검인데 조건이 있음
        long recipe = job(AgentJobType.RECIPE_DRAFT);
        saveCall(recipe, body(recipe, Map.of("stage", "VALIDATION"), "NEEDS_FIX", Map.of())).andExpect(status().isBadRequest());  // 쿠폰만
        assertThat(jdbc.queryForObject("SELECT count(*) FROM suggestion WHERE store_id = ?", Integer.class, storeId)).isZero();
    }

    @Test
    void 다른_매장은_시작할_수_없다() throws Exception {
        Long other = memberRepository.save(Member.create("o" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        mvc.perform(post(start).with(jwt().jwt(j -> j.subject(String.valueOf(other))))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        assertThat(AI.calls.get()).isZero();
    }

    // ---- 도우미 ----

    private long job(AgentJobType type) {
        return agentJobRepository.save(AgentJob.create(storeId, memberId, type, type.name().toLowerCase() + ":" + UUID.randomUUID(), Map.of(),
                Instant.now().plus(Duration.ofMinutes(10)))).getId();
    }

    private long save(long jobId, Map<String, Object> evidence, String status) throws Exception {
        return save(jobId, evidence, status, Map.of("name", "평일 오후 라떼 500원 할인"));
    }

    private long save(long jobId, Map<String, Object> evidence, String status, Map<String, Object> payload) throws Exception {
        String result = saveCall(jobId, body(jobId, evidence, status, payload)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JSON.readTree(result).get("suggestionId").asLong();
    }

    private String body(long jobId, Map<String, Object> evidence, String status, Map<String, Object> payload) {
        AgentJob job = agentJobRepository.findById(jobId).orElseThrow();
        Map<String, Object> body = new HashMap<>(Map.of("workflowKey", job.getWorkflowKey(),
                "suggestionType", job.getJobType() == AgentJobType.RECIPE_DRAFT ? "MENU" : "COUPON",
                "title", "쿠폰 제안", "payload", payload, "evidence", evidence));
        if (status != null) body.put("status", status);
        return JSON.writeValueAsString(body);
    }

    private ResultActions saveCall(long jobId, String body) throws Exception {
        return mvc.perform(post("/internal/ai-jobs/" + jobId + "/suggestions").header("X-Internal-Token", INTERNAL)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** Python 대신 완료 보고 (제안을 저장한 뒤에만 SUCCEEDED 로 끝낼 수 있다) */
    private void finish(long jobId) throws Exception {
        mvc.perform(post("/internal/ai-jobs/" + jobId + "/reports").header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"seq\":1,\"status\":\"SUCCEEDED\",\"step\":\"save\"}"))
                .andExpect(status().isOk());
    }

    private String workflowKey(long jobId) {
        return agentJobRepository.findById(jobId).orElseThrow().getWorkflowKey();
    }

    private ResultActions owner(long suggestionId) throws Exception {
        return mvc.perform(get("/api/stores/" + storeId + "/agent/suggestions/" + suggestionId)
                .with(jwt().jwt(j -> j.subject(String.valueOf(memberId))))).andExpect(status().isOk());
    }

    private long jobId(ResultActions result) throws Exception {
        return JSON.readTree(result.andReturn().getResponse().getContentAsString()).get("jobId").asLong();
    }

    private ResultActions user(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }
}
