package com.nansogong.agent;

import com.nansogong.TestcontainersConfig;
import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobStatus;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.repository.SuggestionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 화면의 AI 작업 진행 · 제안 조회 (#82) 흐름 테스트: 사장님 JWT → 매장 권한 → ai_job · suggestion.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class AgentQueryFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired AgentJobRepository agentJobRepository;
    @Autowired SuggestionRepository suggestionRepository;

    MockMvc mvc;
    Long memberId, storeId, otherMemberId, otherStoreId;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("agent-query-owner", "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "1230000093", "내카페", "사장", LocalDate.of(2023, 1, 1))).getId();
        otherMemberId = memberRepository.save(Member.create("agent-query-other", "hash", "옆사장", "010-0000-0001")).getId();
        otherStoreId = storeRepository.save(Store.create(otherMemberId, "1230000094", "옆카페", "옆사장", LocalDate.of(2023, 1, 1))).getId();
    }

    // ---- 작업 진행 ----

    @Test
    void 접수한_작업은_PENDING_이고_단계_결과가_비어_있다() throws Exception {
        Long jobId = job(storeId).getId();
        call(storeId, "/jobs/" + jobId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobId").value(jobId))
                .andExpect(jsonPath("$.jobType").value("RECIPE_DRAFT"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.currentStep").value(nullValue()))
                .andExpect(jsonPath("$.suggestionId").value(nullValue()))
                .andExpect(jsonPath("$.startedAt").value(nullValue()))
                .andExpect(jsonPath("$.expiresAt").isNotEmpty())
                .andExpect(jsonPath("$.requestParams").doesNotExist())     // 요청 내용 · 추적 번호는 주지 않는다
                .andExpect(jsonPath("$.langsmithTraceId").doesNotExist());
    }

    @Test
    void 진행_보고와_결과_제안이_그대로_보인다() throws Exception {
        AgentJob job = job(storeId);
        Instant now = Instant.now();
        job.applyReport(1, "DRAFT", AgentJobStatus.RUNNING, null, "trace-1", now, now.plus(Duration.ofMinutes(5)));
        agentJobRepository.flush();
        call(storeId, "/jobs/" + job.getId())
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.currentStep").value("DRAFT"))
                .andExpect(jsonPath("$.startedAt").isNotEmpty());

        Suggestion s = suggestion(storeId, 1);
        job.linkSuggestion(s.getId());
        job.applyReport(2, "SAVE", AgentJobStatus.SUCCEEDED, null, null, now, null);
        agentJobRepository.flush();
        call(storeId, "/jobs/" + job.getId())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.suggestionId").value(s.getId()))
                .andExpect(jsonPath("$.finishedAt").isNotEmpty());
    }

    @Test
    void 실패한_작업은_오류_코드를_준다() throws Exception {
        AgentJob job = job(storeId);
        job.applyReport(1, "VALIDATE", AgentJobStatus.FAILED, "VALIDATION_FAILED", null, Instant.now(), null);
        agentJobRepository.flush();
        call(storeId, "/jobs/" + job.getId())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.finishedAt").isNotEmpty());
    }

    @Test
    void 기한이_지난_진행_중_작업은_TIMED_OUT으로_보인다_DB는_그대로() throws Exception {
        // 워커가 죽어 보고가 끊긴 경우: 만료 정리 작업이 생기기 전에도 화면이 RUNNING 에 멈추지 않게 (PR #112 리뷰)
        AgentJob job = job(storeId);
        Instant past = Instant.now().minus(Duration.ofMinutes(10));
        job.applyReport(1, "DRAFT", AgentJobStatus.RUNNING, null, null, past, past.plus(Duration.ofMinutes(5)));
        agentJobRepository.flush();
        call(storeId, "/jobs/" + job.getId())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.errorCode").value("TIMED_OUT"))
                .andExpect(jsonPath("$.currentStep").value("DRAFT"))
                .andExpect(jsonPath("$.finishedAt").isNotEmpty());
        assertThat(agentJobRepository.findById(job.getId()).orElseThrow().getStatus()).isEqualTo(AgentJobStatus.RUNNING);
    }

    @Test
    void 주문서_작업도_기한이_지나면_시간_초과로_보인다() throws Exception {
        // 주문서 AI 작업은 결제하지 않으므로(#408 · #457) 다른 작업과 같이 기한이 지나면 TIMED_OUT 으로 보인다
        Long jobId = agentJobRepository.save(AgentJob.create(storeId, memberId, AgentJobType.PURCHASE_EXECUTE, "purchase-checkout:1",
                Map.of(), Instant.now().minus(Duration.ofMinutes(1)))).getId();
        call(storeId, "/jobs/" + jobId).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.errorCode").value("TIMED_OUT"));
    }

    // ---- 제안 ----

    @Test
    void 제안은_내용_근거_상태_버전을_주고_생성_맥락은_주지_않는다() throws Exception {
        Suggestion s = suggestion(storeId, 2);
        call(storeId, "/suggestions/" + s.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.suggestionId").value(s.getId()))
                .andExpect(jsonPath("$.suggestionType").value("MENU"))
                .andExpect(jsonPath("$.workflowKey").value("recipe-draft:menu:1"))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.changeSource").value("AI_GENERATED"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.title").value("딸기라떼 레시피 초안"))
                .andExpect(jsonPath("$.payload.menuName").value("딸기라떼"))
                .andExpect(jsonPath("$.payload.lines[0].itemName").value("우유"))
                .andExpect(jsonPath("$.evidence.valid").value(true))
                .andExpect(jsonPath("$.generationContext").doesNotExist())
                .andExpect(jsonPath("$.langsmithTraceId").doesNotExist());
    }

    // ---- 권한 ----

    @Test
    void 남의_매장_주소는_403() throws Exception {
        Long jobId = job(otherStoreId).getId();
        Long suggestionId = suggestion(otherStoreId, 1).getId();
        call(otherStoreId, "/jobs/" + jobId).andExpect(status().isForbidden());
        call(otherStoreId, "/suggestions/" + suggestionId).andExpect(status().isForbidden());
    }

    @Test
    void 내_매장_주소에_다른_매장의_번호를_넣거나_없는_번호면_404() throws Exception {
        Long otherJob = job(otherStoreId).getId();
        Long otherSuggestion = suggestion(otherStoreId, 1).getId();
        call(storeId, "/jobs/" + otherJob).andExpect(status().isNotFound());
        call(storeId, "/suggestions/" + otherSuggestion).andExpect(status().isNotFound());
        call(storeId, "/jobs/999999999").andExpect(status().isNotFound());
        call(storeId, "/suggestions/999999999").andExpect(status().isNotFound());
    }

    @Test
    void 토큰이_없으면_401() throws Exception {
        Long jobId = job(storeId).getId();
        mvc.perform(get("/api/stores/" + storeId + "/agent/jobs/" + jobId)).andExpect(status().isUnauthorized());
    }

    // ---- 도우미 ----

    private AgentJob job(Long store) {
        Long member = store.equals(storeId) ? memberId : otherMemberId;
        return agentJobRepository.save(AgentJob.create(store, member, AgentJobType.RECIPE_DRAFT, "recipe-draft:menu:1",
                Map.of("menuId", 1, "menuName", "딸기라떼"), Instant.now().plus(Duration.ofMinutes(5))));
    }

    private Suggestion suggestion(Long store, int version) {
        return suggestionRepository.save(Suggestion.createByAi(store, "recipe-draft:menu:1", version, null, SuggestionType.MENU, 100,
                "딸기라떼 레시피 초안", null,
                Map.of("menuName", "딸기라떼", "lines", List.of(Map.of("itemName", "우유", "quantity", "200", "unit", "ML"))),
                Map.of("valid", true),
                Map.of("graphVersion", "recipe-draft/2"),
                LocalDate.of(2026, 11, 30), "trace-1"));
    }

    private ResultActions call(Long store, String path) throws Exception {
        return mvc.perform(get("/api/stores/" + store + "/agent" + path).with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }
}
