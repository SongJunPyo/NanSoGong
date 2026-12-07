package com.nansogong;

import com.nansogong.common.AppProperties;
import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.Store;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.AgentAiClient;
import com.nansogong.service.AgentJobStartService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AI 레시피 초안 요청 (#82): 화면 → Spring(권한 · ai_job) → 가짜 Python POST /jobs → 진행 조회.
 * 작업 행은 Python 호출 전에 따로 커밋해서(REQUIRES_NEW) @Transactional 없이 실제로 커밋한다. 회원 · 매장은 테스트마다 새로 만든다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class RecipeDraftRequestFlowTest {

    static final String TOKEN = "test-ai-service-token";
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
    @Autowired MenuRepository menuRepository;
    @Autowired AgentJobRepository agentJobRepository;
    @Autowired AppProperties props;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId, latteId, shotId;

    @BeforeEach
    void setUp() {
        AI.reset();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("r" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d2".formatted(memberId), "초안카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        latteId = menuRepository.save(Menu.create(storeId, "딸기라떼", "음료", new BigDecimal("5500"), MenuSource.MANUAL)).getId();
        shotId = menuRepository.save(Menu.createOption(storeId, latteId, "샷 추가", new BigDecimal("500"), MenuSource.MANUAL)).getId();
    }

    @Test
    void 요청하면_202_작업이_생기고_Python에_작업_번호_업무_키_메뉴_이름을_넘긴다() throws Exception {
        long jobId = jobId(request(latteId).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobType").value("RECIPE_DRAFT"))
                .andExpect(jsonPath("$.status").value("PENDING")));

        assertThat(AI.calls.get()).isEqualTo(1);
        assertThat(AI.tokens).containsExactly(TOKEN);
        JsonNode sent = JSON.readTree(AI.bodies.get(0));
        assertThat(sent.get("jobId").asLong()).isEqualTo(jobId);
        assertThat(sent.get("jobType").asString()).isEqualTo("RECIPE_DRAFT");
        assertThat(sent.get("workflowKey").asString()).isEqualTo("recipe-draft:menu:" + latteId);
        assertThat(sent.at("/input/menuName").asString()).isEqualTo("딸기라떼");

        Map<String, Object> row = jdbc.queryForMap("SELECT store_id, requested_by_member_id, workflow_key, request_params ->> 'menuId' AS menu_id, "
                + "expires_at > now() + interval '4 minutes' AS five_minutes FROM ai_job WHERE ai_job_id = ?", jobId);
        assertThat(row).containsEntry("store_id", storeId).containsEntry("requested_by_member_id", memberId)
                .containsEntry("menu_id", String.valueOf(latteId)).containsEntry("five_minutes", true);

        mvc.perform(get("/api/stores/" + storeId + "/agent/jobs/" + jobId).with(owner()))   // 화면은 진행 조회로 이어 본다
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void 같은_메뉴의_초안이_진행_중이면_그_작업을_200으로_돌려주고_Python을_다시_부르지_않는다() throws Exception {
        long first = jobId(request(latteId).andExpect(status().isAccepted()));
        long second = jobId(request(latteId).andExpect(status().isOk()));
        assertThat(second).isEqualTo(first);
        assertThat(AI.calls.get()).isEqualTo(1);
    }

    @Test
    void 진행_중_작업_조회는_없으면_null_시작하면_그_메뉴의_작업만() throws Exception {
        running(latteId).andExpect(status().isOk()).andExpect(jsonPath("$.runningJob").value(nullValue()));

        long jobId = jobId(request(latteId).andExpect(status().isAccepted()));
        running(latteId).andExpect(status().isOk())
                .andExpect(jsonPath("$.runningJob.jobId").value(jobId))
                .andExpect(jsonPath("$.runningJob.jobType").value("RECIPE_DRAFT"))
                .andExpect(jsonPath("$.runningJob.status").value("PENDING"));
        running(shotId).andExpect(status().isOk()).andExpect(jsonPath("$.runningJob").value(nullValue()));   // 다른 메뉴(옵션)의 초안은 따로
    }

    @Test
    void 다른_매장의_진행_중_초안은_볼_수_없다() throws Exception {
        request(latteId).andExpect(status().isAccepted());
        Long other = memberRepository.save(Member.create("o" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        mvc.perform(get("/api/stores/" + storeId + "/menus/" + latteId + "/recipe-drafts/running-job").with(jwt().jwt(j -> j.subject(String.valueOf(other)))))
                .andExpect(status().isForbidden());
    }

    @Test
    void 동시에_두_번_눌러도_작업은_하나() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<MvcResult>> results = new ArrayList<>();
            Callable<MvcResult> press = () -> {
                go.await();
                return request(latteId).andReturn();
            };
            results.add(pool.submit(press));
            results.add(pool.submit(press));
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<MvcResult> r : results) {
                statuses.add(r.get(20, TimeUnit.SECONDS).getResponse().getStatus());
            }
            assertThat(statuses).containsExactlyInAnyOrder(202, 200);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_job WHERE store_id = ?", Long.class, storeId)).isEqualTo(1);
        assertThat(AI.calls.get()).isEqualTo(1);
    }

    @Test
    void Python이_503이면_한_번_더_보내고_그래도_안_되면_FAILED_503_다시_누르면_새_작업() throws Exception {
        AI.reply(503, "JOB_STORE_NOT_CONFIGURED");
        AI.reply(503, "JOB_STORE_NOT_CONFIGURED");
        request(latteId).andExpect(status().isServiceUnavailable());
        assertThat(AI.calls.get()).isEqualTo(2);
        assertThat(AI.bodies.get(0)).isEqualTo(AI.bodies.get(1));                 // 같은 jobId 로 다시 보냄
        Map<String, Object> failed = onlyJob();
        assertThat(failed).containsEntry("status", "FAILED").containsEntry("error_code", "JOB_STORE_NOT_CONFIGURED");
        assertThat(failed.get("finished_at")).isNotNull();

        long next = jobId(request(latteId).andExpect(status().isAccepted()));    // 실패한 작업은 끝났으니 새로 시작
        assertThat(next).isNotEqualTo(((Number) failed.get("ai_job_id")).longValue());
    }

    @Test
    void Python이_503_뒤에_접수하면_성공() throws Exception {
        AI.reply(503, "JOB_STORE_NOT_CONFIGURED");
        request(latteId).andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("PENDING"));
        assertThat(AI.calls.get()).isEqualTo(2);
    }

    @Test
    void Python이_400_401_이면_재시도_없이_FAILED_500() throws Exception {
        // 우리 요청 · 설정이 잘못된 것이라 다시 눌러도 같다 → 503 이 아니라 500 (모니터링에서 구분, PR #112 리뷰)
        AI.reply(400, "INVALID_JOB_INPUT");
        request(latteId).andExpect(status().isInternalServerError());
        assertThat(AI.calls.get()).isEqualTo(1);
        assertThat(onlyJob()).containsEntry("status", "FAILED").containsEntry("error_code", "INVALID_JOB_INPUT");

        AI.reset();
        AI.replies.add(new FakeAiService.Reply(401, "<html>Unauthorized</html>"));   // JSON 이 아닌 본문
        request(latteId).andExpect(status().isInternalServerError());
        assertThat(AI.calls.get()).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT error_code FROM ai_job WHERE store_id = ? ORDER BY ai_job_id", String.class, storeId))
                .containsExactly("INVALID_JOB_INPUT", "AI_HTTP_401");
    }

    @Test
    void 접수_응답이_실패여도_그사이_보고가_왔으면_닫지_않고_202() throws Exception {
        // 시간 초과처럼 응답은 실패인데 Python 은 실제로 접수해서 워커 보고가 먼저 도착한 경우 (PR #112 리뷰)
        AI.reply(503, "UPSTREAM_TIMEOUT");
        AI.reply(503, "UPSTREAM_TIMEOUT");
        AI.beforeReply.set(() -> jdbc.update("UPDATE ai_job SET status = 'RUNNING', last_report_seq = 1, current_step = 'LOAD_CONTEXT', "
                + "started_at = now() WHERE store_id = ? AND status = 'PENDING'", storeId));
        request(latteId).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.currentStep").value("LOAD_CONTEXT"));
        assertThat(onlyJob()).containsEntry("status", "RUNNING").containsEntry("error_code", null);
    }

    @Test
    void 기한이_지났는데_정리되지_않은_작업은_TIMED_OUT으로_닫고_새로_시작() throws Exception {
        Long stale = agentJobRepository.save(AgentJob.create(storeId, memberId, AgentJobType.RECIPE_DRAFT, "recipe-draft:menu:" + latteId,
                Map.of("menuId", latteId), Instant.now().minus(Duration.ofMinutes(1)))).getId();
        long jobId = jobId(request(latteId).andExpect(status().isAccepted()));
        assertThat(jobId).isNotEqualTo(stale);
        assertThat(jdbc.queryForMap("SELECT status, error_code FROM ai_job WHERE ai_job_id = ?", stale))
                .containsEntry("status", "FAILED").containsEntry("error_code", "TIMED_OUT");
    }

    @Test
    void 옵션_메뉴는_기본_메뉴_이름을_넣어_옵션_초안으로_시작한다() throws Exception {
        long jobId = jobId(request(shotId).andExpect(status().isAccepted()));

        JsonNode sent = JSON.readTree(AI.bodies.get(0));
        assertThat(sent.get("workflowKey").asString()).isEqualTo("recipe-draft:menu:" + shotId);   // 업무 키는 옵션 메뉴 번호
        assertThat(sent.at("/input/menuName").asString()).isEqualTo("샷 추가");
        assertThat(sent.at("/input/baseMenuName").asString()).isEqualTo("딸기라떼");             // 있으면 옵션 모드 (#220)
        assertThat(jdbc.queryForMap("SELECT request_params ->> 'menuId' AS menu_id, request_params ->> 'baseMenuId' AS base_id "
                + "FROM ai_job WHERE ai_job_id = ?", jobId))
                .containsEntry("menu_id", String.valueOf(shotId)).containsEntry("base_id", String.valueOf(latteId));

        // 기본 메뉴 초안 입력에는 baseMenuName 이 없다 (Python 이 기본 메뉴 모드로 본다)
        request(latteId).andExpect(status().isAccepted());
        assertThat(JSON.readTree(AI.bodies.get(1)).at("/input").has("baseMenuName")).isFalse();
    }

    @Test
    void 기본_메뉴가_삭제된_옵션은_409_Python은_부르지_않는다() throws Exception {
        menuRepository.findById(latteId).ifPresent(menu -> {
            menu.delete(Instant.now());
            menuRepository.save(menu);
        });
        request(shotId).andExpect(status().isConflict());
        assertThat(AI.calls.get()).isZero();
    }

    @Test
    void 기본_메뉴를_찾을_수_없는_옵션은_404_Python은_부르지_않는다() throws Exception {
        // 옵션의 기본 메뉴가 이 매장 메뉴가 아니다 → 복구할 수 없는 메뉴라 409 "복구해 주세요"가 아니라 404
        Long otherMember = memberRepository.save(Member.create("r" + UUID.randomUUID().toString().substring(0, 20), "hash", "옆", "010-0000-0001")).getId();
        Long otherStore = storeRepository.save(Store.create(otherMember, "%09d4".formatted(otherMember), "옆카페", "옆", LocalDate.of(2026, 1, 1))).getId();
        Long otherBase = menuRepository.save(Menu.create(otherStore, "옆메뉴", "음료", new BigDecimal("5000"), MenuSource.MANUAL)).getId();
        Long orphan = menuRepository.save(Menu.createOption(storeId, otherBase, "엉뚱한 옵션", new BigDecimal("500"), MenuSource.MANUAL)).getId();

        request(orphan).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("옵션의 기본 메뉴를 찾을 수 없어요"));
        assertThat(AI.calls.get()).isZero();
    }

    @Test
    void 다른_매장_메뉴_404_남의_매장_403_Python은_부르지_않는다() throws Exception {
        Long otherMember = memberRepository.save(Member.create("r" + UUID.randomUUID().toString().substring(0, 20), "hash", "옆", "010-0000-0001")).getId();
        Long otherStore = storeRepository.save(Store.create(otherMember, "%09d3".formatted(otherMember), "옆카페", "옆", LocalDate.of(2026, 1, 1))).getId();
        Long otherMenu = menuRepository.save(Menu.create(otherStore, "옆메뉴", "음료", new BigDecimal("5000"), MenuSource.MANUAL)).getId();
        request(otherMenu).andExpect(status().isNotFound());
        mvc.perform(post("/api/stores/" + otherStore + "/menus/" + otherMenu + "/recipe-drafts").with(owner()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/stores/" + storeId + "/menus/" + latteId + "/recipe-drafts")).andExpect(status().isUnauthorized());

        assertThat(AI.calls.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_job WHERE store_id IN (?, ?)", Long.class, storeId, otherStore)).isZero();
    }

    @Test
    void 주소나_토큰이_비어_있으면_부르지_않고_AI_서비스_미설정으로_FAILED() {
        AgentJobStartService unconfigured = startService(RestClient.create(), new AppProperties.AiService("", "", Duration.ofSeconds(30), Duration.ofMinutes(10)));
        assertThatThrownBy(() -> start(unconfigured))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("AI 서비스가 설정되지 않았어요");
        assertThat(onlyJob()).containsEntry("status", "FAILED").containsEntry("error_code", "AI_SERVICE_NOT_CONFIGURED");
        assertThat(AI.calls.get()).isZero();
    }

    @Test
    void Python에_닿지_않으면_한_번_더_보내고_FAILED() {
        // 내 PC 에서 --profile ai 를 띄우지 않은 경우와 같다 (연결 거부)
        AppProperties.AiService closed = new AppProperties.AiService("http://127.0.0.1:1", TOKEN, Duration.ofSeconds(30), Duration.ofMinutes(10));
        AgentJobStartService service = startService(RestClient.builder().baseUrl(closed.baseUrl()).build(), closed);
        assertThatThrownBy(() -> start(service))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("잠시 후 다시 시도해 주세요");
        assertThat(onlyJob()).containsEntry("status", "FAILED").containsEntry("error_code", "AI_SERVICE_UNAVAILABLE");
    }

    // ---- 도우미 ----

    private ResultActions request(Long menuId) throws Exception {
        return mvc.perform(post("/api/stores/" + storeId + "/menus/" + menuId + "/recipe-drafts").with(owner()));
    }

    private ResultActions running(Long menuId) throws Exception {
        return mvc.perform(get("/api/stores/" + storeId + "/menus/" + menuId + "/recipe-drafts/running-job").with(owner()));
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor owner() {
        return jwt().jwt(j -> j.subject(String.valueOf(memberId)));
    }

    private long jobId(ResultActions result) throws Exception {
        return JSON.readTree(result.andReturn().getResponse().getContentAsString()).get("jobId").asLong();
    }

    private Map<String, Object> onlyJob() {
        return jdbc.queryForMap("SELECT ai_job_id, status, error_code, finished_at FROM ai_job WHERE store_id = ?", storeId);
    }

    private AgentJobStartService startService(RestClient client, AppProperties.AiService ai) {
        AppProperties p = new AppProperties(props.cors(), props.jwt(), props.verification(), props.crypto(), props.external(),
                props.session(), props.sens(), props.internal(), props.inventory(), ai, props.forecast(), props.trendKeyword(), props.coupon(), props.purchase(), props.mallConnect(), props.sales(), props.tossplace());
        return new AgentJobStartService(agentJobRepository, new AgentAiClient(client, p, JSON), transactionManager);
    }

    private void start(AgentJobStartService service) {
        service.start(storeId, memberId, AgentJobType.RECIPE_DRAFT, "recipe-draft:menu:" + latteId,
                Map.of("menuId", latteId), Map.of("menuName", "딸기라떼"));
    }
}
