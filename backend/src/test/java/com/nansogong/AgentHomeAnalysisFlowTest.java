package com.nansogong;

import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.Store;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PurchaseSupplierRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.MenuImproveCheckService;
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

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 홈 AI 운영 분석 (#165). Python 은 가짜 서버(FakeAiService)라 실제 모델 호출은 없다.
 * 홈 진입 자동 시작 → (Python 대신) 내부 API 로 맥락을 읽고 결과 저장 · 완료 보고 → 홈 브리핑 aiAnalysis 로 결과를 본다.
 * 정상 요약 · 데이터 부족 · 제안 충돌 · 생성 실패 · 오래된 결과를 확인한다.
 */
@SpringBootTest(properties = {"app.internal.token=" + AgentHomeAnalysisFlowTest.INTERNAL, "app.inventory.deduct-job-enabled=false"})
@Import(TestcontainersConfig.class)
class AgentHomeAnalysisFlowTest {

    static final String TOKEN = "home-analysis-ai-service-token";
    static final String INTERNAL = "home-analysis-internal-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FakeAiService AI = new FakeAiService();
    /** 재시도 가능한 접수 실패(503)는 같은 작업으로 두 번 보낸다 (AgentJobStartService.SUBMIT_ATTEMPTS) */
    private static final int FAIL_REPLIES_PER_JOB = 2;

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
    @Autowired PurchaseSupplierRepository purchaseSupplierRepository;
    @Autowired InventoryItemRepository inventoryItemRepository;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId;
    String base;
    LocalDate today;

    @BeforeEach
    void setUp() {
        AI.reset();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId);
        base = "/api/stores/" + storeId + "/agent/home-analysis";
        today = LocalDate.now(ZoneId.of("Asia/Seoul"));
    }

    // ---- 시작 ----

    @Test
    void 홈_진입_자동_시작은_하루_한_번이고_실패해도_다시_자동_시작하지_않으며_다시_분석은_새로_시작한다() throws Exception {
        long first = runningJobId(start(false).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.businessDate").value(today.toString()))
                .andExpect(jsonPath("$.runningJob.jobType").value("OPERATIONS_ANALYSIS"))
                .andExpect(jsonPath("$.result").value(nullValue())));
        assertThat(AI.calls.get()).isEqualTo(1);
        JsonNode sent = JSON.readTree(AI.bodies.get(0));
        assertThat(sent.get("workflowKey").asString()).isEqualTo(key(today));
        assertThat(sent.get("input").get("scope").asString()).isEqualTo("HOME");
        assertThat(sent.get("input").get("businessDate").asString()).isEqualTo(today.toString());

        // 진행 중에 다시 들어오면 그 작업
        assertThat(runningJobId(start(false).andExpect(status().isOk()))).isEqualTo(first);

        // 생성 실패: 화면은 실패를 보고, 다시 들어와도 자동으로 다시 시작하지 않는다
        report(first, 1, "FAILED", "GENERATION_FAILED").andExpect(status().isOk());
        start(false).andExpect(status().isOk())
                .andExpect(jsonPath("$.runningJob").value(nullValue()))
                .andExpect(jsonPath("$.failedJob.jobId").value(first))
                .andExpect(jsonPath("$.failedJob.errorCode").value("GENERATION_FAILED"));
        assertThat(AI.calls.get()).isEqualTo(1);

        // 다시 분석은 새로 시작하고, 진행 중에는 실패가 아니라 진행 중으로 보인다
        long second = runningJobId(start(true).andExpect(status().isAccepted()).andExpect(jsonPath("$.failedJob").value(nullValue())));
        assertThat(second).isNotEqualTo(first);
        assertThat(AI.calls.get()).isEqualTo(2);
    }

    @Test
    void AI_접수에_실패해도_자동_시작은_200으로_실패를_보여_주고_다시_분석은_503() throws Exception {
        AI.reply(503, "UNAVAILABLE");
        AI.reply(503, "UNAVAILABLE");
        start(false).andExpect(status().isOk())
                .andExpect(jsonPath("$.runningJob").value(nullValue()))
                .andExpect(jsonPath("$.failedJob.status").value("FAILED"));
        brief().andExpect(status().isOk())
                .andExpect(jsonPath("$.aiAnalysis.available").value(true))
                .andExpect(jsonPath("$.aiAnalysis.data.failedJob.status").value("FAILED"))
                .andExpect(jsonPath("$.inventory.available").value(true));   // 일반 홈 조회는 정상

        AI.reply(503, "UNAVAILABLE");
        AI.reply(503, "UNAVAILABLE");
        start(true).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("REQUEST_FAILED"))
                .andExpect(jsonPath("$.message").value("AI 서비스에 연결하지 못했어요. 잠시 후 다시 시도해 주세요"));
    }

    @Test
    void 자동_시작이_동시에_와도_작업은_하나이고_첫_작업이_접수에_실패해도_다시_만들지_않는다() throws Exception {
        int requests = 6;
        for (int i = 0; i < requests * FAIL_REPLIES_PER_JOB; i++) {
            AI.reply(503, "UNAVAILABLE");                                // 몇 번 접수하든 모두 실패
        }
        CyclicBarrier ready = new CyclicBarrier(requests);
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        try {
            List<Future<Integer>> statuses = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                statuses.add(pool.submit(() -> {
                    ready.await(10, TimeUnit.SECONDS);
                    return start(false).andReturn().getResponse().getStatus();
                }));
            }
            for (Future<Integer> s : statuses) {
                assertThat(s.get(30, TimeUnit.SECONDS)).isEqualTo(200);   // 자동 시작의 접수 실패는 200 (failedJob)
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_job WHERE store_id = ? AND workflow_key = ?", Long.class,
                storeId, key(today))).isEqualTo(1L);
        assertThat(AI.calls.get()).isEqualTo(FAIL_REPLIES_PER_JOB);   // 한 작업의 접수 시도만
    }

    @Test
    void 남의_매장은_403() throws Exception {
        Long other = newMember();
        mvc.perform(post(base).with(jwt().jwt(j -> j.subject(String.valueOf(other))))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").isNotEmpty());
        assertThat(AI.calls.get()).isZero();
    }

    // ---- 맥락 ----

    @Test
    void 맥락은_부족한_자료를_0이_아니라_null과_코드로_주고_결정_대기_제안만_붙인다() throws Exception {
        long pending = couponSuggestion(storeId);
        long needsFix = couponSuggestion(storeId);
        long approved = couponSuggestion(storeId);
        setStatus(needsFix, "NEEDS_FIX");
        setStatus(approved, "APPROVED");
        couponSuggestion(newStore(newMember()));                     // 다른 매장 제안은 빠진다
        long jobId = runningJobId(start(false).andExpect(status().isAccepted()));

        String body = context(jobId).andExpect(status().isOk())
                .andExpect(jsonPath("$.home.businessDate").value(today.toString()))
                .andExpect(jsonPath("$.home.dataAsOf").isNotEmpty())                    // 자료가 없으면 읽은 시각
                .andExpect(jsonPath("$.home.sales.salesAmount").value(nullValue()))     // 받지 못한 매출은 0 이 아니다
                .andExpect(jsonPath("$.home.sales.compareDate").value(today.minusWeeks(1).toString()))
                .andExpect(jsonPath("$.home.missing", hasItem("SALES_NOT_RECEIVED")))
                .andExpect(jsonPath("$.home.missing", hasItem("COMPARE_SALES_NOT_RECEIVED")))
                .andExpect(jsonPath("$.home.inventory.checkCount").value(0))
                .andExpect(jsonPath("$.home.receiving.openCount").value(0))
                .andExpect(jsonPath("$.pendingSuggestions.length()").value(2))
                .andExpect(jsonPath("$.pendingSuggestions[*].suggestionId", hasItem((int) pending)))
                .andExpect(jsonPath("$.pendingSuggestions[*].suggestionId", hasItem((int) needsFix)))
                .andExpect(jsonPath("$.pendingSuggestions[*].suggestionId", not(hasItem((int) approved))))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("ownerName", "bizRegNo", "010-0000-0000");

        // 홈 분석이 아니면 409, 없는 작업은 404, 끝난 작업은 409
        context(job(AgentJobType.OPERATIONS_ANALYSIS, Map.of("scope", "SALES"), "sales-analysis:" + UUID.randomUUID()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AGENT_JOB_CONFLICT"));
        context(job(AgentJobType.COUPON_SUGGEST, Map.of(), "coupon:" + UUID.randomUUID())).andExpect(status().isConflict());
        context(999_999L).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("AGENT_JOB_NOT_FOUND"));
        report(jobId, 1, "FAILED", "GENERATION_FAILED").andExpect(status().isOk());
        context(jobId).andExpect(status().isConflict());
    }

    // ---- 결과 저장 ----

    @Test
    void 결과를_저장해야_완료되고_다시_보내면_처음_결과를_돌려준다() throws Exception {
        long jobId = runningJobId(start(false).andExpect(status().isAccepted()));
        report(jobId, 1, "SUCCEEDED").andExpect(status().isConflict());   // 결과 없이 완료 불가

        saveResult(jobId, result(today, "첫 요약", "REVIEW", null, null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary[0]").value("첫 요약"));
        saveResult(jobId, result(today, "다른 요약", "REVIEW", null, null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary[0]").value("첫 요약"));
        report(jobId, 1, "SUCCEEDED").andExpect(status().isOk());
        saveResult(jobId, result(today, "끝난 뒤", "REVIEW", null, null)).andExpect(jsonPath("$.summary[0]").value("첫 요약"));
    }

    @Test
    void 날짜가_다르거나_제안_연결_충돌이_틀리면_400이고_저장되지_않는다() throws Exception {
        long jobId = runningJobId(start(false).andExpect(status().isAccepted()));
        long coupon = couponSuggestion(storeId);
        long otherStoreCoupon = couponSuggestion(newStore(newMember()));

        saveResult(jobId, result(today.minusDays(1), "x", "REVIEW", null, null)).andExpect(status().isBadRequest());   // 날짜
        saveResult(jobId, result(today, "x", "RECEIVING", coupon, null)).andExpect(status().isBadRequest());   // 입고 확인은 제안을 가리키지 않는다
        saveResult(jobId, result(today, "x", "PURCHASE", coupon, null)).andExpect(status().isBadRequest());    // 유형이 다름
        saveResult(jobId, result(today, "x", "COUPON", otherStoreCoupon, null)).andExpect(status().isBadRequest());   // 다른 매장
        saveResult(jobId, result(today, "x", "REVIEW", null, otherStoreCoupon)).andExpect(status().isBadRequest());   // 다른 매장 제안과 충돌
        saveResult(jobId, result(today, "x", "REVIEW", null, 999_999L)).andExpect(status().isBadRequest());           // 없는 제안
        saveResult(jobId, result(today, "x", "REVIEW", null, coupon).replace("\"relatedSuggestionId\": null",
                "\"relatedSuggestionId\": " + coupon)).andExpect(status().isBadRequest());                             // 자기 자신과 충돌
        saveResult(jobId, result(today, "", "REVIEW", null, null)).andExpect(status().isBadRequest());                // 빈 요약
        saveResult(jobId, result(today, "x".repeat(101), "REVIEW", null, null)).andExpect(status().isBadRequest());   // 글자 수
        saveResult(jobId, result(today, "x", "REVIEW", null, null).replace("\"summary\": [\"x\"]", "\"summary\": []")).andExpect(status().isBadRequest());
        saveResult(jobId, result(today, "x", "REVIEW", null, null).replace("\"SALES_NOT_RECEIVED\"", "\"NO_SUCH_CODE\""))
                .andExpect(status().isBadRequest());
        assertThat(agentJobRepository.findById(jobId).orElseThrow().hasResult()).isFalse();

        // 매출 분석 결과 주소로는 홈 결과를 저장할 수 없고, 매출 분석 작업은 홈 결과를 저장할 수 없다
        internal(post("/internal/ai-jobs/" + jobId + "/analysis-result").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        saveResult(job(AgentJobType.OPERATIONS_ANALYSIS, Map.of("scope", "SALES"), "sales-analysis:" + UUID.randomUUID()),
                result(today, "x", "REVIEW", null, null)).andExpect(status().isConflict());

        // 사장님이 이미 결정한 제안이어도 연결된다 (지금 상태는 조회가 준다)
        setStatus(coupon, "APPROVED");
        saveResult(jobId, result(today, "x", "COUPON", coupon, coupon)).andExpect(status().isOk());
    }

    // ---- 홈 브리핑 조회 ----

    @Test
    void 브리핑은_저장된_결과를_긴급_먼저_보여_주고_충돌_제안의_지금_상태와_결정_대기_제안을_준다() throws Exception {
        long coupon = couponSuggestion(storeId);
        long other = couponSuggestion(storeId);
        long jobId = runningJobId(start(false).andExpect(status().isAccepted()));
        brief().andExpect(jsonPath("$.aiAnalysis.data.result").value(nullValue()))
                .andExpect(jsonPath("$.aiAnalysis.data.runningJob.jobId").value(jobId));

        saveResult(jobId, """
                { "dataAsOf": "%s", "businessDate": "%s",
                  "summary": ["재고 확인 대상이 0개예요"],
                  "tasks": [ { "type": "RECEIVING", "urgency": "NORMAL", "title": "입고 확인", "reason": "도착 후 확인", "suggestionId": null },
                             { "type": "COUPON", "urgency": "URGENT", "title": "쿠폰 검토", "reason": "검토 대기", "suggestionId": %d } ],
                  "conflicts": [ { "kind": "DUPLICATE", "suggestionId": %d, "relatedSuggestionId": %d, "reason": "같은 목적의 쿠폰이 두 개예요" } ],
                  "missing": ["SALES_NOT_RECEIVED"] }
                """.formatted(contextDataAsOf(jobId), today, coupon, coupon, other)).andExpect(status().isOk());   // Python 처럼 맥락의 기준 시각
        report(jobId, 1, "SUCCEEDED").andExpect(status().isOk());
        setStatus(other, "REJECTED");

        brief().andExpect(status().isOk())
                .andExpect(jsonPath("$.summarySource").value("SERVER_DATA"))       // 서버 사실 요약은 AI 결과와 따로
                .andExpect(jsonPath("$.aiAnalysis.available").value(true))
                .andExpect(jsonPath("$.aiAnalysis.data.resultJobId").value(jobId))
                .andExpect(jsonPath("$.aiAnalysis.data.result.summary[0]").value("재고 확인 대상이 0개예요"))
                .andExpect(jsonPath("$.aiAnalysis.data.result.tasks[0].urgency").value("URGENT"))
                .andExpect(jsonPath("$.aiAnalysis.data.result.tasks[0].suggestionStatus").value("PENDING"))
                .andExpect(jsonPath("$.aiAnalysis.data.result.tasks[1].type").value("RECEIVING"))
                .andExpect(jsonPath("$.aiAnalysis.data.result.conflicts[0].kind").value("DUPLICATE"))
                .andExpect(jsonPath("$.aiAnalysis.data.result.conflicts[0].suggestionStatus").value("PENDING"))
                .andExpect(jsonPath("$.aiAnalysis.data.result.conflicts[0].relatedSuggestionId").value(other))
                .andExpect(jsonPath("$.aiAnalysis.data.result.conflicts[0].relatedSuggestionStatus").value("REJECTED"))
                .andExpect(jsonPath("$.aiAnalysis.data.result.missing[0]").value("SALES_NOT_RECEIVED"))
                .andExpect(jsonPath("$.aiAnalysis.data.runningJob").value(nullValue()))
                .andExpect(jsonPath("$.aiAnalysis.data.failedJob").value(nullValue()))
                .andExpect(jsonPath("$.aiAnalysis.data.stale").value(false))
                .andExpect(jsonPath("$.suggestions.available").value(true))
                .andExpect(jsonPath("$.suggestions.data.totalElements").value(1))   // 반려된 제안은 빠진다
                .andExpect(jsonPath("$.suggestions.data.content[0].suggestionId").value(coupon));

        // 다시 분석이 실패해도 이전 결과를 계속 보여 주고 실패를 함께 준다
        long second = runningJobId(start(true).andExpect(status().isAccepted()));
        report(second, 1, "FAILED", "GENERATION_FAILED").andExpect(status().isOk());
        brief().andExpect(jsonPath("$.aiAnalysis.data.resultJobId").value(jobId))
                .andExpect(jsonPath("$.aiAnalysis.data.failedJob.jobId").value(second));
    }

    @Test
    void 결과를_만든_뒤_자료가_바뀌면_DATA_CHANGED_어제_결과면_DATE_PASSED() throws Exception {
        long jobId = runningJobId(start(false).andExpect(status().isAccepted()));
        saveResult(jobId, result(today, "오늘 요약", "REVIEW", null, null)).andExpect(status().isOk());   // dataAsOf 오늘 0시
        report(jobId, 1, "SUCCEEDED").andExpect(status().isOk());
        brief().andExpect(jsonPath("$.aiAnalysis.data.stale").value(false))
                .andExpect(jsonPath("$.aiAnalysis.data.staleReason").value(nullValue()));

        // 결과 뒤에 매장 자료(비용)가 바뀌면 오래됨
        jdbc.update("""
                INSERT INTO expense (store_id, category, amount, period_start, period_end, source, allocation, status, updated_at)
                VALUES (?, 'RENT', 300000, ?, ?, 'MANUAL', 'EVEN', 'APPLIED', ?)
                """, storeId, today, today, Timestamp.from(Instant.now()));
        brief().andExpect(jsonPath("$.aiAnalysis.data.stale").value(true))
                .andExpect(jsonPath("$.aiAnalysis.data.staleReason").value("DATA_CHANGED"))
                .andExpect(jsonPath("$.aiAnalysis.data.resultJobId").value(jobId));

        // 다른 매장의 어제 결과만 있으면 DATE_PASSED
        Long owner = newMember();
        Long store = newStore(owner);
        LocalDate yesterday = today.minusDays(1);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("scope", "HOME");
        params.put("businessDate", yesterday.toString());
        long old = agentJobRepository.save(AgentJob.create(store, owner, AgentJobType.OPERATIONS_ANALYSIS, key(yesterday), params,
                Instant.now().plus(Duration.ofMinutes(10)))).getId();
        saveResult(old, result(yesterday, "어제 요약", "REVIEW", null, null)).andExpect(status().isOk());
        report(old, 1, "SUCCEEDED").andExpect(status().isOk());
        mvc.perform(get("/api/stores/" + store + "/home/briefing").with(jwt().jwt(j -> j.subject(String.valueOf(owner)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.aiAnalysis.data.result.summary[0]").value("어제 요약"))
                .andExpect(jsonPath("$.aiAnalysis.data.result.businessDate").value(yesterday.toString()))
                .andExpect(jsonPath("$.aiAnalysis.data.stale").value(true))
                .andExpect(jsonPath("$.aiAnalysis.data.staleReason").value("DATE_PASSED"));
    }

    @Test
    void 분석_뒤_제안이_새로_생기거나_결정되면_DATA_CHANGED_다른_매장_제안은_무관() throws Exception {
        // 시각 조작 없이 실제 API 로만 바꾼다: 제안 생성은 Python 과 같은 내부 API, 결정은 사장님 쿠폰 결정 API
        long before = couponSuggestion(storeId);
        String asOf = analyze(false);
        // 맥락의 기준 시각은 이 매장 제안의 마지막 변경 시각 이후다 (자료가 없으면 맥락을 읽은 시각)
        assertThat(OffsetDateTime.parse(asOf).toInstant()).isAfterOrEqualTo(suggestionUpdatedAt(before));
        brief().andExpect(jsonPath("$.aiAnalysis.data.stale").value(false));

        // 분석 입력에 없는 메뉴 개선 추천이 생겨도 오래됨이 아니다 (매일 05:00 정기 생성 · 사장님 요청)
        jdbc.update("""
                INSERT INTO suggestion (store_id, workflow_key, version, change_source, suggestion_type, urgency_level, priority,
                                        title, payload, evidence, status, business_date)
                VALUES (?, ?, 1, 'AI_GENERATED', 'MENU', 'NORMAL', 100, '라떼 개선 방향', '{}', '{}', 'PENDING', CURRENT_DATE)
                """, storeId, MenuImproveCheckService.workflowKey(1L));
        brief().andExpect(jsonPath("$.aiAnalysis.data.stale").value(false));

        // 다른 매장 제안이 생기고 결정돼도 오래됨이 아니다
        Long otherOwner = newMember();
        Long otherStore = newStore(otherOwner);
        long others = couponSuggestion(otherStore);
        decideCoupon(otherStore, otherOwner, others, "REJECTED");
        brief().andExpect(jsonPath("$.aiAnalysis.data.stale").value(false));

        // 분석 뒤 이 매장에 새 제안 → 오래됨. 그 제안이 반려돼 대기에서 빠져도 오래됨은 풀리지 않는다 (PR #426 리뷰)
        long added = couponSuggestion(storeId);
        brief().andExpect(jsonPath("$.aiAnalysis.data.stale").value(true))
                .andExpect(jsonPath("$.aiAnalysis.data.staleReason").value("DATA_CHANGED"));
        decideCoupon(storeId, memberId, added, "REJECTED");
        brief().andExpect(jsonPath("$.aiAnalysis.data.stale").value(true))
                .andExpect(jsonPath("$.aiAnalysis.data.staleReason").value("DATA_CHANGED"));

        // 다시 분석하면 풀리고, 분석 때 대기였던 제안이 결정(반려)되면 다시 오래됨
        String again = analyze(true);
        assertThat(OffsetDateTime.parse(again).toInstant()).isAfterOrEqualTo(suggestionUpdatedAt(added));
        brief().andExpect(jsonPath("$.aiAnalysis.data.stale").value(false));
        decideCoupon(storeId, memberId, before, "REJECTED");
        brief().andExpect(jsonPath("$.aiAnalysis.data.stale").value(true))
                .andExpect(jsonPath("$.aiAnalysis.data.staleReason").value("DATA_CHANGED"));
    }

    @Test
    void 분석_뒤_발주를_취소하면_DATA_CHANGED_다른_매장_발주는_무관() throws Exception {
        long orderId = manualOrder(storeId, memberId);
        Long otherOwner = newMember();
        Long otherStore = newStore(otherOwner);
        long otherOrder = manualOrder(otherStore, otherOwner);

        long jobId = runningJobId(start(false).andExpect(status().isAccepted()));
        String asOf = contextDataAsOf(jobId);
        context(jobId).andExpect(jsonPath("$.home.receiving.openCount").value(1));
        saveResult(jobId, result(today, "오늘 요약", "RECEIVING", null, null).replace(today + "T00:00:00+09:00", asOf))
                .andExpect(status().isOk());
        report(jobId, 1, "SUCCEEDED").andExpect(status().isOk());
        brief().andExpect(jsonPath("$.aiAnalysis.data.stale").value(false));

        // 다른 매장 발주 취소는 오래됨이 아니다
        cancelOrder(otherStore, otherOwner, otherOrder);
        brief().andExpect(jsonPath("$.aiAnalysis.data.stale").value(false));

        // 이 매장 발주를 취소하면 미입고 목록에서 빠져도 오래됨 (#369 · #412)
        cancelOrder(storeId, memberId, orderId);
        brief().andExpect(jsonPath("$.aiAnalysis.data.stale").value(true))
                .andExpect(jsonPath("$.aiAnalysis.data.staleReason").value("DATA_CHANGED"));
    }

    // ---- 도우미 ----

    /** 그 매장에 거래처 · 품목을 만들고 직접 발주 API 로 미입고 발주 하나 (발주 번호) */
    private long manualOrder(Long store, Long owner) throws Exception {
        Long supplier = purchaseSupplierRepository.saveAndFlush(
                PurchaseSupplier.register(store, "○○유통", PurchaseOrderChannel.MANUAL, null, 1)).getId();
        Long item = inventoryItemRepository.saveAndFlush(
                InventoryItem.create(store, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, "팩", new BigDecimal("1000"))).getId();
        String body = mvc.perform(post("/api/stores/" + store + "/purchase-orders").with(jwt().jwt(j -> j.subject(String.valueOf(owner))))
                        .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "supplierId": %d, "orderedAt": "%s",
                                  "lines": [ { "itemId": %d, "quantity": 2, "unitPrice": 2500, "productName": "우유" } ] }
                                """.formatted(supplier, Instant.now().minus(Duration.ofHours(1)).atOffset(java.time.ZoneOffset.ofHours(9)), item)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JSON.readTree(body).get("id").asLong();
    }

    private void cancelOrder(Long store, Long owner, long orderId) throws Exception {
        mvc.perform(post("/api/stores/" + store + "/purchase-orders/" + orderId + "/cancel")
                        .with(jwt().jwt(j -> j.subject(String.valueOf(owner)))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));
    }

    /** 홈 분석 한 번: 시작 → (Python 처럼) 맥락의 home.dataAsOf 로 결과 저장 → 완료 보고. 결과의 dataAsOf */
    private String analyze(boolean refresh) throws Exception {
        long jobId = runningJobId(start(refresh).andExpect(status().isAccepted()));
        String asOf = contextDataAsOf(jobId);
        saveResult(jobId, result(today, "오늘 요약", "REVIEW", null, null).replace(today + "T00:00:00+09:00", asOf))
                .andExpect(status().isOk());
        report(jobId, 1, "SUCCEEDED").andExpect(status().isOk());
        return asOf;
    }

    /** 사장님 쿠폰 추천안 결정 API (승인 · 보류 · 반려) */
    private void decideCoupon(Long store, Long owner, long suggestionId, String decision) throws Exception {
        mvc.perform(post("/api/stores/" + store + "/coupons/suggestions/" + suggestionId + "/decisions")
                        .with(jwt().jwt(j -> j.subject(String.valueOf(owner))))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"" + decision + "\",\"reason\":\"확인\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.suggestionStatus").value(decision));
    }

    private Instant suggestionUpdatedAt(long suggestionId) {
        return jdbc.queryForObject("SELECT updated_at FROM suggestion WHERE suggestion_id = ?", Timestamp.class, suggestionId).toInstant();
    }

    /** Python 처럼 맥락을 읽고 home.dataAsOf 를 그대로 받는다 */
    private String contextDataAsOf(long jobId) throws Exception {
        return JSON.readTree(context(jobId).andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
                .get("home").get("dataAsOf").asString();
    }

    private static String key(LocalDate date) {
        return "home-analysis:" + date.format(DateTimeFormatter.BASIC_ISO_DATE);
    }

    /** contracts/home-analysis/result.request.json 과 같은 모양. conflictId 가 있으면 STOCK_SHORTAGE 충돌 하나 */
    private static String result(LocalDate date, String summary, String taskType, Long taskSuggestionId, Long conflictId) {
        String conflicts = conflictId == null ? "[]" : """
                [ { "kind": "STOCK_SHORTAGE", "suggestionId": %d, "relatedSuggestionId": null, "reason": "부족한 재료를 더 써요" } ]
                """.formatted(conflictId);
        return """
                { "dataAsOf": "%sT00:00:00+09:00", "businessDate": "%s",
                  "summary": ["%s"],
                  "tasks": [ { "type": "%s", "urgency": "URGENT", "title": "확인할 일", "reason": "이유", "suggestionId": %s } ],
                  "conflicts": %s,
                  "missing": ["SALES_NOT_RECEIVED"] }
                """.formatted(date, date, summary, taskType, taskSuggestionId, conflicts);
    }

    private ResultActions start(boolean refresh) throws Exception {
        return user(post(base).param("refresh", String.valueOf(refresh)));
    }

    private ResultActions brief() throws Exception {
        return user(get("/api/stores/" + storeId + "/home/briefing"));
    }

    private ResultActions saveResult(long jobId, String body) throws Exception {
        return internal(post("/internal/ai-jobs/" + jobId + "/home-analysis-result").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions context(long jobId) throws Exception {
        return internal(get("/internal/ai-jobs/" + jobId + "/home-analysis-context"));
    }

    private ResultActions report(long jobId, int seq, String status) throws Exception {
        return internal(post("/internal/ai-jobs/" + jobId + "/reports").contentType(MediaType.APPLICATION_JSON)
                .content("{\"seq\":" + seq + ",\"status\":\"" + status + "\",\"step\":\"SAVE\"}"));
    }

    private ResultActions report(long jobId, int seq, String status, String errorCode) throws Exception {
        return internal(post("/internal/ai-jobs/" + jobId + "/reports").contentType(MediaType.APPLICATION_JSON)
                .content("{\"seq\":" + seq + ",\"status\":\"" + status + "\",\"step\":\"ANALYZE\",\"errorCode\":\"" + errorCode + "\"}"));
    }

    private void setStatus(long suggestionId, String status) {
        jdbc.update("UPDATE suggestion SET status = ? WHERE suggestion_id = ?", status, suggestionId);
    }

    /** 그 매장의 검토 대기 쿠폰 제안 하나 (쿠폰 제안 작업을 만들어 내부 API 로 저장) */
    private long couponSuggestion(Long store) throws Exception {
        Long owner = storeRepository.findById(store).orElseThrow().getMemberId();
        String key = "coupon:" + UUID.randomUUID();
        long jobId = agentJobRepository.save(AgentJob.create(store, owner, AgentJobType.COUPON_SUGGEST, key,
                Map.of(), Instant.now().plus(Duration.ofMinutes(10)))).getId();
        String saved = internal(post("/internal/ai-jobs/" + jobId + "/suggestions").contentType(MediaType.APPLICATION_JSON).content("""
                { "workflowKey": "%s", "suggestionType": "COUPON", "title": "주말 쿠폰", "payload": { "name": "주말 쿠폰" }, "evidence": {} }
                """.formatted(key))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        report(jobId, 1, "SUCCEEDED").andExpect(status().isOk());   // Python 처럼 저장 뒤 완료 (진행 중이면 사장님 결정이 409)
        return JSON.readTree(saved).get("suggestionId").asLong();
    }

    private long job(AgentJobType type, Map<String, Object> params, String key) {
        return agentJobRepository.save(AgentJob.create(storeId, memberId, type, key, params, Instant.now().plus(Duration.ofMinutes(10)))).getId();
    }

    private Long newMember() {
        return memberRepository.save(Member.create("a" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
    }

    private Long newStore(Long member) {
        return storeRepository.save(Store.create(member, "%09d4".formatted(member), "홈카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    private long runningJobId(ResultActions result) throws Exception {
        return JSON.readTree(result.andReturn().getResponse().getContentAsString()).get("runningJob").get("jobId").asLong();
    }

    private ResultActions internal(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Internal-Token", INTERNAL));
    }

    private ResultActions user(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }
}
