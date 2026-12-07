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

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 매출 AI 원인 분석 · 운영 제안 (#247). Python 은 가짜 서버(FakeAiService)라 실제 모델 호출은 없다.
 * 시작 → (Python 대신) 내부 API 로 결과 저장 · 완료 보고 → 사장님 조회 API 로 결과를 본다.
 */
@SpringBootTest(properties = {"app.internal.token=" + AgentSalesAnalysisFlowTest.INTERNAL, "app.inventory.deduct-job-enabled=false"})
@Import(TestcontainersConfig.class)
class AgentSalesAnalysisFlowTest {

    static final String TOKEN = "sales-analysis-ai-service-token";
    static final String INTERNAL = "sales-analysis-internal-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FakeAiService AI = new FakeAiService();
    private static final String KEY = "sales-analysis:20261101-20261130:20261001-20261031";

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
    @Autowired com.nansogong.service.AgentJobStartService startService;
    @Autowired com.nansogong.service.AgentWeeklySalesAnalysisService weeklyService;

    MockMvc mvc;
    Long memberId, storeId;
    String base;

    @BeforeEach
    void setUp() {
        AI.reset();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId);
        base = "/api/stores/" + storeId + "/agent/sales-analysis";
    }

    // ---- 시작 ----

    @Test
    void 시작하면_202_Python에_운영_분석_작업을_넘기고_같은_기간이_진행_중이면_그_작업을_200으로() throws Exception {
        long jobId = jobId(start(NOVEMBER_WITH_OCTOBER).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobType").value("OPERATIONS_ANALYSIS"))
                .andExpect(jsonPath("$.status").value("PENDING")));
        assertThat(AI.calls.get()).isEqualTo(1);
        JsonNode sent = JSON.readTree(AI.bodies.get(0));
        assertThat(sent.get("jobType").asString()).isEqualTo("OPERATIONS_ANALYSIS");
        assertThat(sent.get("workflowKey").asString()).isEqualTo(KEY);
        assertThat(sent.get("input").get("scope").asString()).isEqualTo("SALES");
        assertThat(sent.get("input").get("compareTo").asString()).isEqualTo("2026-10-31");
        AgentJob job = agentJobRepository.findById(jobId).orElseThrow();
        assertThat(job.getRequestParams()).containsEntry("scope", "SALES").containsEntry("from", "2026-11-01");

        assertThat(jobId(start(NOVEMBER_WITH_OCTOBER).andExpect(status().isOk()))).isEqualTo(jobId);
        assertThat(AI.calls.get()).isEqualTo(1);

        // 비교 기간이 다르면 다른 업무
        long noCompare = jobId(start("{\"from\":\"2026-11-01\",\"to\":\"2026-11-30\"}").andExpect(status().isAccepted()));
        assertThat(agentJobRepository.findById(noCompare).orElseThrow().getWorkflowKey()).isEqualTo("sales-analysis:20261101-20261130:none");
    }

    @Test
    void 기간_규칙을_어기면_400_INVALID_REQUEST_남의_매장은_403_FORBIDDEN() throws Exception {
        start("{\"from\":\"2026-11-30\",\"to\":\"2026-11-01\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        start("{\"from\":\"2025-01-01\",\"to\":\"2026-01-02\"}").andExpect(status().isBadRequest());       // 367일
        start("{\"from\":\"2026-11-01\",\"to\":\"2026-11-30\",\"compareFrom\":\"2026-10-01\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        start("{\"to\":\"2026-11-30\"}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        start("{\"from\":\"2026-13-01\",\"to\":\"2026-11-30\"}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        user(get(base).param("from", "2026-11-01")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        // 오늘(한국 날짜)이 든 기간은 시작 · 조회 모두 400: 오늘은 판매가 아직 다 들어오지 않았다
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        start("{\"from\":\"" + today.minusDays(6) + "\",\"to\":\"" + today + "\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        start("{\"from\":\"" + today.minusDays(6) + "\",\"to\":\"" + today.minusDays(1) + "\",\"compareFrom\":\"" + today
                + "\",\"compareTo\":\"" + today.plusDays(6) + "\"}").andExpect(status().isBadRequest());
        user(get(base).param("from", today.minusDays(6).toString()).param("to", today.toString()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        Long other = newMember();
        mvc.perform(post(base).with(jwt().jwt(j -> j.subject(String.valueOf(other))))
                        .contentType(MediaType.APPLICATION_JSON).content(NOVEMBER_WITH_OCTOBER))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get(base).param("from", "2026-11-01").param("to", "2026-11-30").with(jwt().jwt(j -> j.subject(String.valueOf(other)))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        assertThat(AI.calls.get()).isZero();
    }

    // ---- 결과 저장 · 완료 ----

    @Test
    void 결과를_저장해야_완료되고_다시_보내면_처음_결과를_돌려준다() throws Exception {
        long jobId = jobId(start(NOVEMBER_WITH_OCTOBER).andExpect(status().isAccepted()));
        report(jobId, 1, "SUCCEEDED").andExpect(status().isConflict());   // 결과 없이 완료 불가

        saveResult(jobId, result("주말 매출이 줄었습니다", "COUPON", null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.causes[0].observed").value("주말 매출이 줄었습니다"));
        saveResult(jobId, result("다른 문장", "COUPON", null)).andExpect(status().isOk())    // 응답 유실 후 재시도 → 처음 값
                .andExpect(jsonPath("$.causes[0].observed").value("주말 매출이 줄었습니다"));
        report(jobId, 1, "SUCCEEDED").andExpect(status().isOk());
        saveResult(jobId, result("끝난 뒤", "COUPON", null)).andExpect(status().isOk())        // 끝난 뒤 재시도도 처음 값
                .andExpect(jsonPath("$.causes[0].observed").value("주말 매출이 줄었습니다"));
    }

    @Test
    void 기간이_다르거나_제안_연결이_틀리면_400이고_저장되지_않는다() throws Exception {
        long jobId = jobId(start(NOVEMBER_WITH_OCTOBER).andExpect(status().isAccepted()));
        long coupon = couponSuggestion(storeId);
        long otherStoreCoupon = couponSuggestion(newStore(newMember()));

        saveResult(jobId, result("x", "COUPON", null).replace("\"2026-10-31\"", "\"2026-10-30\"")).andExpect(status().isBadRequest());
        saveResult(jobId, result("x", "REVIEW", coupon)).andExpect(status().isBadRequest());           // REVIEW 는 제안을 가리키지 않는다
        saveResult(jobId, result("x", "MENU", coupon)).andExpect(status().isBadRequest());             // 유형이 다름
        saveResult(jobId, result("x", "COUPON", otherStoreCoupon)).andExpect(status().isBadRequest()); // 다른 매장
        saveResult(jobId, result("x", "COUPON", 999_999L)).andExpect(status().isBadRequest());         // 없는 제안
        saveResult(jobId, result("", "COUPON", null)).andExpect(status().isBadRequest());              // 빈 문장
        saveResult(jobId, result("x".repeat(201), "COUPON", null)).andExpect(status().isBadRequest()); // 글자 수 한도
        saveResult(jobId, result("x", "COUPON", null).replace("\"SALES_NOT_RECEIVED\"", "\"NO_SUCH_CODE\""))
                .andExpect(status().isBadRequest());                                                  // 모르는 부족 자료 코드
        saveResult(jobId, result("x", "COUPON", null).replace(", \"category\": \"SALES_TREND\"", ""))
                .andExpect(status().isBadRequest());                                                  // 원인 설명 분류 없음 (#304)
        saveResult(jobId, result("x", "COUPON", null).replace(", \"category\": \"PROMOTION\"", ""))
                .andExpect(status().isBadRequest());                                                  // 운영 제안 분류 없음
        saveResult(jobId, result("x", "COUPON", null).replace("\"PROMOTION\"", "\"WEATHER\""))
                .andExpect(status().isBadRequest());                                                  // 모르는 분류
        assertThat(agentJobRepository.findById(jobId).orElseThrow().hasResult()).isFalse();

        // 사장님이 이미 결정한 제안이어도 연결은 된다 (상태는 조회 때 지금 값을 준다)
        jdbc.update("UPDATE suggestion SET status = 'APPROVED' WHERE suggestion_id = ?", coupon);
        saveResult(jobId, result("x", "COUPON", coupon)).andExpect(status().isOk());
    }

    @Test
    void 운영_분석이_아니거나_매출_분석이_아니면_409() throws Exception {
        long coupon = job(AgentJobType.COUPON_SUGGEST, Map.of());
        saveResult(coupon, result("x", "COUPON", null)).andExpect(status().isConflict());
        long home = job(AgentJobType.OPERATIONS_ANALYSIS, Map.of("scope", "HOME"));
        saveResult(home, result("x", "COUPON", null)).andExpect(status().isConflict());
        saveResult(999_999L, result("x", "COUPON", null)).andExpect(status().isNotFound());
    }

    // ---- 맥락 (Python 이 읽는다) ----

    @Test
    void 맥락은_매출_맥락에_이_매장의_검토_대기_제안을_붙이고_진행_중인_매출_분석_작업만_준다() throws Exception {
        long pending = couponSuggestion(storeId);
        long approved = couponSuggestion(storeId);
        jdbc.update("UPDATE suggestion SET status = 'APPROVED' WHERE suggestion_id = ?", approved);
        couponSuggestion(newStore(newMember()));                       // 다른 매장 제안은 빠진다
        long jobId = jobId(start(NOVEMBER_WITH_OCTOBER).andExpect(status().isAccepted()));

        context(jobId).andExpect(status().isOk())
                .andExpect(jsonPath("$.sales.period.from").value("2026-11-01"))
                .andExpect(jsonPath("$.sales.comparePeriod.to").value("2026-10-31"))
                .andExpect(jsonPath("$.sales.dataAsOf").isNotEmpty())   // 자료가 없으면 읽은 시각
                .andExpect(jsonPath("$.pendingSuggestions.length()").value(1))
                .andExpect(jsonPath("$.pendingSuggestions[0].suggestionId").value(pending))
                .andExpect(jsonPath("$.pendingSuggestions[0].suggestionType").value("COUPON"));

        // 운영 분석이 아니거나 매출 분석이 아니면 409, 없는 작업은 404
        context(job(AgentJobType.COUPON_SUGGEST, Map.of())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AGENT_JOB_CONFLICT"));
        context(job(AgentJobType.OPERATIONS_ANALYSIS, Map.of("scope", "HOME"))).andExpect(status().isConflict());
        context(999_999L).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("AGENT_JOB_NOT_FOUND"));

        // 끝난 작업은 409
        saveResult(jobId, result("x", "COUPON", pending)).andExpect(status().isOk());
        report(jobId, 1, "SUCCEEDED").andExpect(status().isOk());
        context(jobId).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AGENT_JOB_CONFLICT"));
    }

    // ---- 조회 ----

    @Test
    void 조회는_최근_완료_결과와_진행_중_작업을_주고_다시_분석이_실패해도_이전_결과를_유지한다() throws Exception {
        query().andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value(nullValue()))
                .andExpect(jsonPath("$.runningJob").value(nullValue()));

        long coupon = couponSuggestion(storeId);
        long first = jobId(start(NOVEMBER_WITH_OCTOBER).andExpect(status().isAccepted()));
        saveResult(first, result("주말 매출이 줄었습니다", "COUPON", coupon)).andExpect(status().isOk());
        report(first, 1, "SUCCEEDED").andExpect(status().isOk());
        jdbc.update("UPDATE suggestion SET status = 'APPROVED' WHERE suggestion_id = ?", coupon);

        query().andExpect(status().isOk())
                .andExpect(jsonPath("$.resultJobId").value(first))
                .andExpect(jsonPath("$.result.period.from").value("2026-11-01"))
                .andExpect(jsonPath("$.result.comparePeriod.to").value("2026-10-31"))
                .andExpect(jsonPath("$.result.causes[0].kind").value("OBSERVED"))
                .andExpect(jsonPath("$.result.causes[0].category").value("SALES_TREND"))
                .andExpect(jsonPath("$.result.actions[0].suggestionId").value(coupon))
                .andExpect(jsonPath("$.result.actions[0].suggestionStatus").value("APPROVED"))   // 분석 뒤 바뀐 지금 상태
                .andExpect(jsonPath("$.result.missing[0]").value("SALES_NOT_RECEIVED"))
                .andExpect(jsonPath("$.runningJob").value(nullValue()));

        // 다시 분석: 진행 중에는 이전 결과 + 진행 중 작업
        long second = jobId(start(NOVEMBER_WITH_OCTOBER).andExpect(status().isAccepted()));
        query().andExpect(jsonPath("$.resultJobId").value(first)).andExpect(jsonPath("$.runningJob.jobId").value(second));

        // 실패해도 이전 결과
        report(second, 1, "FAILED", "GENERATION_FAILED").andExpect(status().isOk());
        query().andExpect(jsonPath("$.resultJobId").value(first)).andExpect(jsonPath("$.runningJob").value(nullValue()));

        // 다른 비교 기간은 다른 업무라 결과가 없다
        user(get(base).param("from", "2026-11-01").param("to", "2026-11-30")).andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value(nullValue()));
    }

    @Test
    void 분류_칸을_넣기_전에_저장된_결과도_조회된다() throws Exception {
        // #304 전에 저장된 결과에는 category 가 없다. 새로 저장할 때만 필수이고, 저장된 값을 읽을 때는 검증하지 않는다
        long jobId = jobId(start(NOVEMBER_WITH_OCTOBER).andExpect(status().isAccepted()));
        saveResult(jobId, result("주말 매출이 줄었습니다", "COUPON", null)).andExpect(status().isOk());
        report(jobId, 1, "SUCCEEDED").andExpect(status().isOk());
        jdbc.update("UPDATE ai_job SET result = result #- '{causes,0,category}' #- '{actions,0,category}' WHERE ai_job_id = ?", jobId);

        query().andExpect(status().isOk())
                .andExpect(jsonPath("$.resultJobId").value(jobId))
                .andExpect(jsonPath("$.result.causes[0].observed").value("주말 매출이 줄었습니다"))
                .andExpect(jsonPath("$.result.causes[0].category").value(nullValue()));
    }

    // 주간 작업도 실제 작업 저장·가짜 Python 접수·내부 결과 저장·회원 조회 경로를 따른다.
    @Test
    void 주간_동시_요청은_한_작업이고_성공_뒤_재생성하지_않으며_모드와_알림을_적용한다() throws Exception {
        Map<String, Object> params = weeklyParams(0);
        String key = weeklyKey(params);
        Instant now = Instant.now();
        var first = java.util.concurrent.CompletableFuture.supplyAsync(() -> startService.startWeekly(storeId, memberId, key, params, now));
        var second = java.util.concurrent.CompletableFuture.supplyAsync(() -> startService.startWeekly(storeId, memberId, key, params, now));
        var started = first.join().or(() -> second.join()).orElseThrow();
        second.join();
        assertThat(AI.calls.get()).isEqualTo(1);
        long id = started.job().jobId();
        saveResult(id, weeklyResult(params)).andExpect(status().isOk());
        report(id, 1, "SUCCEEDED").andExpect(status().isOk());
        assertThat(startService.startWeekly(storeId, memberId, key, params, now.plusSeconds(3600))).isEmpty();
        assertThat(AI.calls.get()).isEqualTo(1);
        user(get(base + "/weekly")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.notification.id").value("weekly-sales:" + id))
                .andExpect(jsonPath("$.fallbackToPreviousResult").value(false))
                .andExpect(jsonPath("$.analysis.result.actions[0].category").value("PROMOTION"));
        putSettings("{\"disabledCategories\":[],\"mode\":\"SALES_FOCUSED\"}").andExpect(status().isOk());
        user(get(base + "/weekly")).andExpect(jsonPath("$.analysis.result.actions[0].category").value("SALES_TREND"));
        // 모드를 생략한 기존 클라이언트도 저장된 모드를 유지한다.
        putSettings("{\"disabledCategories\":[\"PROMOTION\"]}").andExpect(jsonPath("$.mode").value("SALES_FOCUSED"));
        user(get(base + "/weekly")).andExpect(jsonPath("$.analysis.result.actions.length()").value(1));
        putSettings("{\"disabledCategories\":[\"SALES_TREND\",\"COST_LABOR\",\"PROMOTION\",\"PURCHASE_INVENTORY\",\"CASH_FLOW\"]}")
                .andExpect(status().isOk());
        user(get(base + "/weekly")).andExpect(jsonPath("$.notification").value(nullValue()));
        Long other = newMember();
        mvc.perform(get(base + "/weekly").with(jwt().jwt(j -> j.subject(other.toString())))).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT jsonb_array_length(result->'actions') FROM ai_job WHERE ai_job_id = ?", Integer.class, id)).isEqualTo(2);
    }

    @Test
    void 주간_실패는_30분을_기다려_두_번만_재시도하고_이전_성공_기간을_분리한다() throws Exception {
        Map<String, Object> previous = weeklyParams(1);
        long oldId = startService.startWeekly(storeId, memberId, weeklyKey(previous), previous, Instant.now()).orElseThrow().job().jobId();
        saveResult(oldId, weeklyResult(previous)).andExpect(status().isOk());
        report(oldId, 1, "SUCCEEDED").andExpect(status().isOk());
        Map<String, Object> current = weeklyParams(0);
        String key = weeklyKey(current);
        Instant now = Instant.now();
        for (int attempt = 0; attempt < 3; attempt++) {
            long id = startService.startWeekly(storeId, memberId, key, current, now).orElseThrow().job().jobId();
            report(id, 1, "FAILED", "GENERATION_FAILED").andExpect(status().isOk());
            assertThat(startService.startWeekly(storeId, memberId, key, current, now)).isEmpty();
            jdbc.update("UPDATE ai_job SET finished_at = ? WHERE ai_job_id = ?", Timestamp.from(now.minusSeconds(1801)), id);
        }
        assertThat(startService.startWeekly(storeId, memberId, key, current, now)).isEmpty();
        assertThat(agentJobRepository.countByStoreIdAndJobTypeAndWorkflowKey(storeId, AgentJobType.OPERATIONS_ANALYSIS, key)).isEqualTo(3);
        var response = weeklyService.view(memberId, storeId, now);
        assertThat(response.fallbackToPreviousResult()).isTrue();
        assertThat(response.analysis().resultJobId()).isEqualTo(oldId);
        assertThat(response.analysis().result().period().from().toString()).isEqualTo(previous.get("from"));
        assertThat(response.targetPeriod().from().toString()).isEqualTo(current.get("from"));
        assertThat(response.nextRetryAt()).isNull();
    }

    private Map<String, Object> weeklyParams(int weeksAgo) {
        LocalDate monday = LocalDate.now(ZoneId.of("Asia/Seoul"))
                .with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)).minusWeeks(1L + weeksAgo);
        return Map.of("scope", "SALES", "from", monday.toString(), "to", monday.plusDays(6).toString(),
                "compareFrom", monday.minusWeeks(1).toString(), "compareTo", monday.minusDays(1).toString());
    }

    private String weeklyKey(Map<String, Object> p) {
        return "sales-analysis:" + p.get("from").toString().replace("-", "") + "-" + p.get("to").toString().replace("-", "")
                + ":" + p.get("compareFrom").toString().replace("-", "") + "-" + p.get("compareTo").toString().replace("-", "");
    }

    private String weeklyResult(Map<String, Object> p) {
        return """
                {"dataAsOf":"2026-12-01T09:00:00+09:00","period":{"from":"%s","to":"%s"},
                 "comparePeriod":{"from":"%s","to":"%s"},
                 "causes":[{"observed":"판매 추이를 확인했어요","basis":"저장된 판매","kind":"OBSERVED","category":"SALES_TREND"}],
                 "actions":[{"type":"COUPON","title":"쿠폰 검토","reason":"판매 추이 확인","suggestionId":null,"category":"PROMOTION"},
                            {"type":"MENU","title":"메뉴 검토","reason":"판매 추이 확인","suggestionId":null,"category":"SALES_TREND"}],"missing":[]}
                """.formatted(p.get("from"), p.get("to"), p.get("compareFrom"), p.get("compareTo"));
    }

    // ---- 회원별 분석 설정 (#304) ----

    @Test
    void 분석_설정은_정하지_않으면_모두_켜고_보낸_값으로_통째로_바꾼다() throws Exception {
        user(get(base + "/settings")).andExpect(status().isOk())
                .andExpect(jsonPath("$.disabledCategories.length()").value(0))
                .andExpect(jsonPath("$.mode").value("BALANCED"));

        // 같은 값은 하나로, 분류 정의 순서로 저장
        putSettings("{\"disabledCategories\":[\"PROMOTION\",\"COST_LABOR\",\"PROMOTION\"]}").andExpect(status().isOk())
                .andExpect(jsonPath("$.disabledCategories.length()").value(2))
                .andExpect(jsonPath("$.disabledCategories[0]").value("COST_LABOR"))
                .andExpect(jsonPath("$.disabledCategories[1]").value("PROMOTION"));
        user(get(base + "/settings")).andExpect(jsonPath("$.disabledCategories[1]").value("PROMOTION"));

        // 다시 보내면 그 값으로 바꾼다 (한 행만 남는다)
        putSettings("{\"disabledCategories\":[\"CASH_FLOW\"]}").andExpect(status().isOk());
        putSettings("{\"disabledCategories\":[\"CASH_FLOW\"]}").andExpect(status().isOk());
        user(get(base + "/settings")).andExpect(jsonPath("$.disabledCategories.length()").value(1))
                .andExpect(jsonPath("$.disabledCategories[0]").value("CASH_FLOW"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM agent_analysis_setting WHERE member_id = ? AND store_id = ?",
                Integer.class, memberId, storeId)).isEqualTo(1);

        putSettings("{\"disabledCategories\":[]}").andExpect(status().isOk())
                .andExpect(jsonPath("$.disabledCategories.length()").value(0));
    }

    @Test
    void 분석_설정에_모르는_분류나_빈_값을_보내면_400_남의_매장은_403() throws Exception {
        putSettings("{\"disabledCategories\":[\"WEATHER\"]}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("꺼 둘 분류(disabledCategories)를 분류 코드 배열로 넣어 주세요"));
        putSettings("{\"disabledCategories\":[0]}").andExpect(status().isBadRequest())          // 숫자는 순서로 읽지 않는다
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        putSettings("{\"disabledCategories\":[null]}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        putSettings("{\"disabledCategories\":[],\"mode\":\"UNKNOWN\"}").andExpect(status().isBadRequest());
        putSettings("{}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        Long other = newMember();
        mvc.perform(get(base + "/settings").with(jwt().jwt(j -> j.subject(String.valueOf(other)))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(put(base + "/settings").with(jwt().jwt(j -> j.subject(String.valueOf(other))))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"disabledCategories\":[\"PROMOTION\"]}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM agent_analysis_setting WHERE store_id = ?", Integer.class, storeId)).isZero();
    }

    @Test
    void 꺼_둔_분류의_원인과_제안은_조회에서_빠지고_분류가_없는_항목은_남는다() throws Exception {
        long jobId = jobId(start(NOVEMBER_WITH_OCTOBER).andExpect(status().isAccepted()));
        saveResult(jobId, stageResult("""
                [ { "observed": "주말 매출이 줄었습니다", "basis": "10월 대비", "kind": "OBSERVED", "category": "SALES_TREND" },
                  { "observed": "인건비 비중이 늘었습니다", "basis": "10월 대비", "kind": "POSSIBLE", "category": "COST_LABOR" },
                  { "observed": "쿠폰 사용이 줄었습니다", "basis": "10월 대비", "kind": "POSSIBLE", "category": "PROMOTION" } ]""", """
                [ { "type": "COUPON", "title": "주말 쿠폰 검토", "reason": "주말 매출 감소", "suggestionId": null, "category": "PROMOTION" },
                  { "type": "MENU", "title": "메뉴 가격 점검", "reason": "판매 감소", "suggestionId": null, "category": "SALES_TREND" } ]"""))
                .andExpect(status().isOk());
        report(jobId, 1, "SUCCEEDED").andExpect(status().isOk());

        // 설정이 없으면 모두 보이고, 운영 제안에도 분류가 붙는다
        query().andExpect(jsonPath("$.disabledCategories.length()").value(0))
                .andExpect(jsonPath("$.result.causes.length()").value(3))
                .andExpect(jsonPath("$.result.actions.length()").value(2))
                .andExpect(jsonPath("$.result.actions[0].category").value("PROMOTION"))
                .andExpect(jsonPath("$.result.actions[1].category").value("SALES_TREND"));

        putSettings("{\"disabledCategories\":[\"PROMOTION\",\"COST_LABOR\"]}").andExpect(status().isOk());
        query().andExpect(status().isOk())
                .andExpect(jsonPath("$.disabledCategories[0]").value("COST_LABOR"))
                .andExpect(jsonPath("$.result.causes.length()").value(1))
                .andExpect(jsonPath("$.result.causes[0].category").value("SALES_TREND"))
                .andExpect(jsonPath("$.result.actions.length()").value(1))
                .andExpect(jsonPath("$.result.actions[0].title").value("메뉴 가격 점검"));

        // #304 전에 저장된 결과처럼 분류가 없으면 끌 수 없어 남는다
        jdbc.update("UPDATE ai_job SET result = result #- '{causes,1,category}' #- '{actions,0,category}' WHERE ai_job_id = ?", jobId);
        query().andExpect(jsonPath("$.result.causes.length()").value(2))
                .andExpect(jsonPath("$.result.causes[1].observed").value("인건비 비중이 늘었습니다"))
                .andExpect(jsonPath("$.result.causes[1].category").value(nullValue()))
                .andExpect(jsonPath("$.result.actions.length()").value(2))
                .andExpect(jsonPath("$.result.actions[0].category").value(nullValue()));

        // 저장된 결과 자체는 바뀌지 않는다 (거르는 것은 보여 줄 때만)
        assertThat(jdbc.queryForObject("SELECT jsonb_array_length(result -> 'causes') FROM ai_job WHERE ai_job_id = ?", Integer.class, jobId))
                .isEqualTo(3);
    }

    @Test
    void 결과를_만든_뒤_매출_비용_자료가_바뀌면_stale() throws Exception {
        long jobId = jobId(start(NOVEMBER_WITH_OCTOBER).andExpect(status().isAccepted()));
        saveResult(jobId, result("주말 매출이 줄었습니다", "COUPON", null)).andExpect(status().isOk());   // dataAsOf 2026-12-01T09:00+09:00
        report(jobId, 1, "SUCCEEDED").andExpect(status().isOk());

        // 자료가 하나도 없으면 지금 기준 시각이 null → 오래되지 않음
        query().andExpect(jsonPath("$.resultJobId").value(jobId)).andExpect(jsonPath("$.stale").value(false));

        // 결과보다 먼저 바뀐 자료는 오래됨이 아니다
        jdbc.update("""
                INSERT INTO expense (store_id, category, amount, period_start, period_end, source, allocation, status, updated_at)
                VALUES (?, 'RENT', 300000, DATE '2026-11-01', DATE '2026-11-30', 'MANUAL', 'EVEN', 'APPLIED', ?)
                """, storeId, Timestamp.from(Instant.parse("2026-12-01T08:00:00+09:00")));
        query().andExpect(jsonPath("$.stale").value(false));

        // 결과 뒤에 바뀌면 오래됨
        jdbc.update("UPDATE expense SET updated_at = ? WHERE store_id = ?", Timestamp.from(Instant.parse("2026-12-01T10:00:00+09:00")), storeId);
        query().andExpect(jsonPath("$.stale").value(true)).andExpect(jsonPath("$.resultJobId").value(jobId));

        // 결과가 없으면 false
        user(get(base).param("from", "2026-11-01").param("to", "2026-11-30")).andExpect(jsonPath("$.stale").value(false));
    }

    // ---- 도우미 ----

    @Test
    void 원인진단_완료후_선택한주제만_별도작업으로_생성하고_조회한다() throws Exception {
        String diagnosisInput = NOVEMBER_WITH_OCTOBER.replace("}", ",\"stage\":\"DIAGNOSIS\"}");
        long diagnosis = jobId(start(diagnosisInput).andExpect(status().isAccepted()));
        assertThat(AI.paths).containsExactly("/jobs/sales-staged");
        assertThat(jobId(start(diagnosisInput).andExpect(status().isOk()))).isEqualTo(diagnosis);
        saveResult(diagnosis, result("확인된 변화", "MENU", null)).andExpect(status().isBadRequest());
        String diagnosisResult = stageResult("[{\"observed\":\"확인된 변화\",\"basis\":\"매출 자료\",\"kind\":\"OBSERVED\",\"category\":\"SALES_TREND\"}]", "[]");
        saveResult(diagnosis, diagnosisResult).andExpect(status().isOk());
        String actionsInput = actionsInput(diagnosis, "MENU");
        start(actionsInput).andExpect(status().isBadRequest()); // 결과 저장만으로 완료 진단이 되지 않는다.
        report(diagnosis, 1, "SUCCEEDED").andExpect(status().isOk());
        long actions = jobId(start(actionsInput).andExpect(status().isAccepted()));
        assertThat(jobId(start(actionsInput).andExpect(status().isOk()))).isEqualTo(actions);
        context(actions).andExpect(status().isOk()).andExpect(jsonPath("$.workflow.stage").value("ACTIONS"))
                .andExpect(jsonPath("$.workflow.diagnosisJobId").value(diagnosis))
                .andExpect(jsonPath("$.workflow.diagnosisCauses[0].observed").value("확인된 변화"))
                .andExpect(jsonPath("$.workflow.actionTypes[0]").value("MENU"));
        saveResult(actions, stageResult("[]", "[{\"type\":\"COUPON\",\"category\":\"PROMOTION\",\"title\":\"선택하지 않은 제안\",\"reason\":\"확인\"}]"))
                .andExpect(status().isBadRequest());
        saveResult(actions, stageResult("[]", "[{\"type\":\"MENU\",\"category\":\"SALES_TREND\",\"title\":\"메뉴를 검토해요\",\"reason\":\"진단 참고\"}]"))
                .andExpect(status().isOk());
        report(actions, 1, "SUCCEEDED").andExpect(status().isOk());
        user(get(base).param("from", "2026-11-01").param("to", "2026-11-30")
                .param("compareFrom", "2026-10-01").param("compareTo", "2026-10-31")
                .param("stage", "ACTIONS").param("actionTypes", "MENU").param("diagnosisJobId", Long.toString(diagnosis)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.resultJobId").value(actions))
                .andExpect(jsonPath("$.result.actions[0].type").value("MENU"));
        query().andExpect(jsonPath("$.resultJobId").value(nullValue())); // 기존 COMBINED 결과와 섞이지 않는다.
    }

    @Test
    void 이전_AI_API에는_단계별_작업을_접수하지_않는다() throws Exception {
        AI.reply(404, "NOT_FOUND");
        start(NOVEMBER_WITH_OCTOBER.replace("}", ",\"stage\":\"DIAGNOSIS\"}"))
                .andExpect(status().isInternalServerError());
        assertThat(AI.paths).containsExactly("/jobs/sales-staged");
        assertThat(AI.calls.get()).isEqualTo(1);
    }

    @Test
    void 이전_워커는_단계별_맥락을_읽지_못하고_통합_작업은_유지한다() throws Exception {
        long diagnosis = jobId(start(NOVEMBER_WITH_OCTOBER.replace("}", ",\"stage\":\"DIAGNOSIS\"}")).andExpect(status().isAccepted()));
        internal(get("/internal/ai-jobs/" + diagnosis + "/sales-analysis-context"))
                .andExpect(status().isConflict());
        internal(get("/internal/ai-jobs/" + diagnosis + "/sales-analysis-context")
                .header("X-Sales-Workflow-Version", "2")).andExpect(status().isConflict());
        context(diagnosis).andExpect(status().isOk()).andExpect(jsonPath("$.workflow.stage").value("DIAGNOSIS"));
        long combined = jobId(start(NOVEMBER_WITH_OCTOBER).andExpect(status().isAccepted()));
        internal(get("/internal/ai-jobs/" + combined + "/sales-analysis-context")).andExpect(status().isOk());
    }

    @Test
    void 원인진단의_매장기간_검증과_주제필수_규칙을_지킨다() throws Exception {
        long diagnosis = jobId(start(NOVEMBER_WITH_OCTOBER.replace("}", ",\"stage\":\"DIAGNOSIS\"}")).andExpect(status().isAccepted()));
        saveResult(diagnosis, stageResult("[]", "[]")).andExpect(status().isOk());
        report(diagnosis, 1, "SUCCEEDED").andExpect(status().isOk());
        start(actionsInput(diagnosis, "MENU").replace("2026-11-01", "2026-11-02")).andExpect(status().isBadRequest());
        start(actionsInput(diagnosis, "MENU").replace("[\"MENU\"]", "[]")).andExpect(status().isBadRequest());
        start(actionsInput(diagnosis, "REVIEW")).andExpect(status().isBadRequest());
        long other = storeRepository.save(Store.create(memberId, "%09d5".formatted(memberId), "다른 매장", "사장", LocalDate.of(2026, 1, 1))).getId();
        user(post("/api/stores/" + other + "/agent/sales-analysis").contentType(MediaType.APPLICATION_JSON)
                .content(actionsInput(diagnosis, "MENU"))).andExpect(status().isBadRequest());
    }

    @Test
    void 단계별_전용_경로는_단계가_필수이고_시작과_조회에_같은_권한을_적용한다() throws Exception {
        user(post(base + "/staged").contentType(MediaType.APPLICATION_JSON).content(NOVEMBER_WITH_OCTOBER))
                .andExpect(status().isBadRequest());
        String input = NOVEMBER_WITH_OCTOBER.replace("}", ",\"stage\":\"DIAGNOSIS\"}");
        long diagnosis = jobId(user(post(base + "/staged").contentType(MediaType.APPLICATION_JSON).content(input))
                .andExpect(status().isAccepted()));
        user(get(base + "/staged").param("from", "2026-11-01").param("to", "2026-11-30")
                .param("compareFrom", "2026-10-01").param("compareTo", "2026-10-31").param("stage", "DIAGNOSIS"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.runningJob.jobId").value(diagnosis));
        user(get(base + "/staged").param("from", "2026-11-01").param("to", "2026-11-30"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(base + "/staged").with(jwt().jwt(j -> j.subject(Long.toString(newMember()))))
                .contentType(MediaType.APPLICATION_JSON).content(input)).andExpect(status().isForbidden());
    }

    private static String actionsInput(long diagnosis, String topic) {
        return NOVEMBER_WITH_OCTOBER.replace("}", ",\"stage\":\"ACTIONS\",\"actionTypes\":[\"" + topic + "\"],\"diagnosisJobId\":" + diagnosis + "}");
    }

    private static String stageResult(String causes, String actions) {
        return """
                {"dataAsOf":"2026-12-01T09:00:00+09:00","period":{"from":"2026-11-01","to":"2026-11-30"},
                 "comparePeriod":{"from":"2026-10-01","to":"2026-10-31"},"causes":%s,"actions":%s,"missing":[]}
                """.formatted(causes, actions);
    }

    private static final String NOVEMBER_WITH_OCTOBER =
            "{\"from\":\"2026-11-01\",\"to\":\"2026-11-30\",\"compareFrom\":\"2026-10-01\",\"compareTo\":\"2026-10-31\"}";

    /** contracts/sales-analysis/result.request.json 과 같은 모양 */
    private static String result(String observed, String actionType, Long suggestionId) {
        return """
                { "dataAsOf": "2026-12-01T09:00:00+09:00",
                  "period": { "from": "2026-11-01", "to": "2026-11-30" },
                  "comparePeriod": { "from": "2026-10-01", "to": "2026-10-31" },
                  "causes": [ { "observed": "%s", "basis": "10월 같은 요일 평균 대비", "kind": "OBSERVED", "category": "SALES_TREND" } ],
                  "actions": [ { "type": "%s", "title": "주말 쿠폰 검토", "reason": "주말 매출 감소", "suggestionId": %s, "category": "PROMOTION" } ],
                  "missing": ["SALES_NOT_RECEIVED"] }
                """.formatted(observed, actionType, suggestionId);
    }

    private ResultActions start(String body) throws Exception {
        return user(post(base).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions query() throws Exception {
        return user(get(base).param("from", "2026-11-01").param("to", "2026-11-30")
                .param("compareFrom", "2026-10-01").param("compareTo", "2026-10-31"));
    }

    private ResultActions putSettings(String body) throws Exception {
        return user(put(base + "/settings").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions saveResult(long jobId, String body) throws Exception {
        return internal(post("/internal/ai-jobs/" + jobId + "/analysis-result").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions context(long jobId) throws Exception {
        return internal(get("/internal/ai-jobs/" + jobId + "/sales-analysis-context").header("X-Sales-Workflow-Version", "1"));
    }

    private ResultActions report(long jobId, int seq, String status) throws Exception {
        return internal(post("/internal/ai-jobs/" + jobId + "/reports").contentType(MediaType.APPLICATION_JSON)
                .content("{\"seq\":" + seq + ",\"status\":\"" + status + "\",\"step\":\"SAVE\"}"));
    }

    private ResultActions report(long jobId, int seq, String status, String errorCode) throws Exception {
        return internal(post("/internal/ai-jobs/" + jobId + "/reports").contentType(MediaType.APPLICATION_JSON)
                .content("{\"seq\":" + seq + ",\"status\":\"" + status + "\",\"step\":\"ANALYZE\",\"errorCode\":\"" + errorCode + "\"}"));
    }

    /** 그 매장의 검토 대기 쿠폰 제안 하나 (쿠폰 제안 작업을 만들어 내부 API 로 저장) */
    private long couponSuggestion(Long store) throws Exception {
        Long owner = storeRepository.findById(store).orElseThrow().getMemberId();
        long jobId = agentJobRepository.save(AgentJob.create(store, owner, AgentJobType.COUPON_SUGGEST, "coupon:" + UUID.randomUUID(),
                Map.of(), Instant.now().plus(Duration.ofMinutes(10)))).getId();
        String key = agentJobRepository.findById(jobId).orElseThrow().getWorkflowKey();
        String saved = internal(post("/internal/ai-jobs/" + jobId + "/suggestions").contentType(MediaType.APPLICATION_JSON).content("""
                { "workflowKey": "%s", "suggestionType": "COUPON", "title": "주말 쿠폰", "payload": { "name": "주말 쿠폰" }, "evidence": {} }
                """.formatted(key))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JSON.readTree(saved).get("suggestionId").asLong();
    }

    private long job(AgentJobType type, Map<String, Object> params) {
        return agentJobRepository.save(AgentJob.create(storeId, memberId, type, type.name().toLowerCase() + ":" + UUID.randomUUID(), params,
                Instant.now().plus(Duration.ofMinutes(10)))).getId();
    }

    private Long newMember() {
        return memberRepository.save(Member.create("a" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
    }

    private Long newStore(Long member) {
        return storeRepository.save(Store.create(member, "%09d4".formatted(member), "분석카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    private long jobId(ResultActions result) throws Exception {
        return JSON.readTree(result.andReturn().getResponse().getContentAsString()).get("jobId").asLong();
    }

    private ResultActions internal(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Internal-Token", INTERNAL));
    }

    private ResultActions user(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }
}
