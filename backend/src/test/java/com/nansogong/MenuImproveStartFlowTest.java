package com.nansogong;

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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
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
 * 메뉴 개선 추천 (#185) 작업 시작: 작업 행을 따로 커밋 → 가짜 Python POST /jobs. @Transactional 없이 실제로 커밋한다.
 * 회원 · 매장은 테스트마다 새로 만든다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class MenuImproveStartFlowTest {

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
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId;
    String base;

    @BeforeEach
    void setUp() {
        AI.reset();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("m" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d6".formatted(memberId), "개선시작카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        base = "/api/stores/" + storeId + "/menus";
    }

    @Test
    void 후보_메뉴로_시작하면_202_Python에_업무_키와_menuId를_넘기고_진행_중이면_그_작업을_200으로() throws Exception {
        // 우유 200ml × 10원 = 2,000원 → 판매가 4,000원의 50% (기본 목표 30% 초과)
        Long menuId = menuRepository.save(Menu.create(storeId, "카페라떼", null, new BigDecimal("4000"), MenuSource.MANUAL)).getId();
        Long milk = jdbc.queryForObject("INSERT INTO item (store_id, name, item_type, category, unit) VALUES (?, '우유', 'INGREDIENT', '유제품', 'ML') RETURNING item_id",
                Long.class, storeId);
        jdbc.update("INSERT INTO item_cost (store_id, item_id, unit_cost, effective_from, source, created_at) VALUES (?, ?, 10, ?, 'MANUAL', now())",
                storeId, milk, Timestamp.from(Instant.now().minus(Duration.ofDays(1))));
        jdbc.update("INSERT INTO recipe_item (store_id, menu_id, item_id, quantity, applies_to, source, valid_from) VALUES (?, ?, ?, 200, 'ALL', 'OWNER', ?)",
                storeId, menuId, milk, Timestamp.from(Instant.now().minus(Duration.ofDays(1))));

        long jobId = jobId(user(post(base + "/" + menuId + "/improve-suggestions"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobType").value("MENU_IMPROVE_SUGGEST")));
        assertThat(AI.calls.get()).isEqualTo(1);
        JsonNode sent = JSON.readTree(AI.bodies.get(0));
        assertThat(sent.get("jobType").asString()).isEqualTo("MENU_IMPROVE_SUGGEST");
        assertThat(sent.get("workflowKey").asString()).isEqualTo("menu-improve:menu:" + menuId);
        assertThat(sent.at("/input/menuId").asLong()).isEqualTo(menuId);

        long again = jobId(user(post(base + "/" + menuId + "/improve-suggestions")).andExpect(status().isOk()));
        assertThat(again).isEqualTo(jobId);
        assertThat(AI.calls.get()).isEqualTo(1);                                       // 같은 메뉴는 진행 중 작업 하나

        // 도는 사이 단가가 내려 후보에서 빠져도, 진행 중이면 400 이 아니라 그 작업을 200 으로 (#188 리뷰 2)
        jdbc.update("INSERT INTO item_cost (store_id, item_id, unit_cost, effective_from, source, created_at) VALUES (?, ?, 1, ?, 'MANUAL', now())",
                storeId, milk, Timestamp.from(Instant.now().minusSeconds(1)));
        assertThat(jobId(user(post(base + "/" + menuId + "/improve-suggestions")).andExpect(status().isOk()))).isEqualTo(jobId);
        jdbc.update("UPDATE ai_job SET status = 'FAILED', error_code = 'TEST', finished_at = now() WHERE ai_job_id = ?", jobId);
        user(post(base + "/" + menuId + "/improve-suggestions")).andExpect(status().isBadRequest());   // 끝난 뒤에는 후보 검사 (200ml × 1원 = 5%)
    }

    @Test
    void 진행_중_작업_조회는_자동_시작_작업도_보이고_끝나면_null() throws Exception {
        Long menuId = menuRepository.save(Menu.create(storeId, "카페라떼", null, new BigDecimal("4000"), MenuSource.MANUAL)).getId();
        String running = base + "/" + menuId + "/improve-suggestions/running-job";
        user(get(running)).andExpect(status().isOk()).andExpect(jsonPath("$.runningJob").value(nullValue()));

        // 매일 05:00 자동 시작과 같은 모양 (시작한 회원 없음, 같은 업무 키)
        long jobId = agentJobRepository.save(AgentJob.create(storeId, null, AgentJobType.MENU_IMPROVE_SUGGEST, "menu-improve:menu:" + menuId,
                Map.of("menuId", menuId), Instant.now().plus(Duration.ofMinutes(10)))).getId();
        user(get(running)).andExpect(status().isOk())
                .andExpect(jsonPath("$.runningJob.jobId").value(jobId))
                .andExpect(jsonPath("$.runningJob.jobType").value("MENU_IMPROVE_SUGGEST"));

        jdbc.update("UPDATE ai_job SET status = 'FAILED', error_code = 'TEST', finished_at = now() WHERE ai_job_id = ?", jobId);
        user(get(running)).andExpect(status().isOk()).andExpect(jsonPath("$.runningJob").value(nullValue()));
    }

    @Test
    void 기한이_지났는데_정리되지_않은_작업은_조회에서_TIMED_OUT으로_보이고_DB는_바꾸지_않는다() throws Exception {
        Long menuId = menuRepository.save(Menu.create(storeId, "카페라떼", null, new BigDecimal("4000"), MenuSource.MANUAL)).getId();
        long jobId = agentJobRepository.save(AgentJob.create(storeId, null, AgentJobType.MENU_IMPROVE_SUGGEST, "menu-improve:menu:" + menuId,
                Map.of("menuId", menuId), Instant.now().plus(Duration.ofMinutes(10)))).getId();
        jdbc.update("UPDATE ai_job SET expires_at = now() - interval '1 minute' WHERE ai_job_id = ?", jobId);   // 정리 작업(1분마다)이 닫기 전

        user(get(base + "/" + menuId + "/improve-suggestions/running-job")).andExpect(status().isOk())
                .andExpect(jsonPath("$.runningJob.jobId").value(jobId))
                .andExpect(jsonPath("$.runningJob.status").value("FAILED"))
                .andExpect(jsonPath("$.runningJob.errorCode").value("TIMED_OUT"));
        assertThat(jdbc.queryForObject("SELECT status FROM ai_job WHERE ai_job_id = ?", String.class, jobId)).isEqualTo("PENDING");   // 조회는 DB 를 바꾸지 않는다
    }

    @Test
    void 다른_매장의_진행_중_개선_추천은_볼_수_없다() throws Exception {
        Long menuId = menuRepository.save(Menu.create(storeId, "카페라떼", null, new BigDecimal("4000"), MenuSource.MANUAL)).getId();
        Long other = memberRepository.save(Member.create("o" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        mvc.perform(get(base + "/" + menuId + "/improve-suggestions/running-job").with(jwt().jwt(j -> j.subject(String.valueOf(other)))))
                .andExpect(status().isForbidden());
    }

    private long jobId(ResultActions result) throws Exception {
        return JSON.readTree(result.andReturn().getResponse().getContentAsString()).get("jobId").asLong();
    }

    private ResultActions user(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }
}
