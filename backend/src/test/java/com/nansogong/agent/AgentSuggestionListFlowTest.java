package com.nansogong.agent;

import com.nansogong.TestcontainersConfig;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionType;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.repository.SuggestionRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 사장님 제안 목록 (#142 Step 3): GET /api/stores/{storeId}/agent/suggestions.
 * 홈 알림 · 제안 전체보기가 읽는다. 긴급도 → 표시 순서 → 최근 순, 유형 · 상태 거르기, 내 매장 것만.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class AgentSuggestionListFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired SuggestionRepository suggestionRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;

    MockMvc mvc;
    Long memberId, storeId, otherStoreId;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId);
        otherStoreId = newStore(newMember());
    }

    private Long newMember() {
        return memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner) {
        return storeRepository.save(Store.create(owner, "%09d1".formatted(owner), "제안카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    /** 제안 하나. 긴급도 · 상태 · 표시 순서는 AI 저장 경로(createByAi)가 고정값이라 DB 에서 바꾼다 */
    private Long suggestion(Long store, SuggestionType type, String title, String urgency, String status, int priority) {
        Suggestion s = suggestionRepository.saveAndFlush(Suggestion.createByAi(store, type + ":" + UUID.randomUUID(), 1, null, type,
                priority, title, null, Map.of("title", title), Map.of(), Map.of("step", "DRAFT"), LocalDate.now(), "trace-1"));
        jdbc.update("update suggestion set urgency_level = ?, status = ? where suggestion_id = ?", urgency, status, s.getId());
        return s.getId();
    }

    private ResultActions list(Long store, MockHttpServletRequestBuilder request) throws Exception {
        entityManager.clear();   // DB 에서 바꾼 긴급도 · 상태를 다시 읽게
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }

    private ResultActions list(Long store) throws Exception {
        return list(store, get("/api/stores/" + store + "/agent/suggestions"));
    }

    @Test
    void 긴급도_다음_표시_순서_다음_최근_순으로_준다() throws Exception {
        suggestion(storeId, SuggestionType.COUPON, "쿠폰 제안", "NORMAL", "PENDING", 1);
        suggestion(storeId, SuggestionType.STOCK_ALERT, "원두 부족 예상", "WARNING", "PENDING", 1);
        suggestion(storeId, SuggestionType.PURCHASE, "우유 발주안", "URGENT", "PENDING", 2);
        suggestion(storeId, SuggestionType.STOCK_ALERT, "우유 부족 예상", "URGENT", "PENDING", 1);
        suggestion(storeId, SuggestionType.MENU, "신메뉴 추천 (먼저)", "NORMAL", "PENDING", 1);   // 같은 긴급도 · 순서면 최근 것 먼저

        list(storeId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].title").value(contains(
                        "우유 부족 예상", "우유 발주안", "원두 부족 예상", "신메뉴 추천 (먼저)", "쿠폰 제안")))
                .andExpect(jsonPath("$.content[0].urgency").value("URGENT"))
                .andExpect(jsonPath("$.content[0].payload.title").value("우유 부족 예상"))
                .andExpect(jsonPath("$.content[0].generationContext").doesNotExist())   // 생성 맥락 · 추적 번호는 주지 않는다
                .andExpect(jsonPath("$.content[0].langsmithTraceId").doesNotExist());
    }

    @Test
    void 상태를_안_주면_대체된_옛_버전만_빼고_주고_상태를_주면_그_상태만() throws Exception {
        suggestion(storeId, SuggestionType.STOCK_ALERT, "검토 대기", "NORMAL", "PENDING", 1);
        suggestion(storeId, SuggestionType.STOCK_ALERT, "확인 완료", "NORMAL", "ACKNOWLEDGED", 1);
        suggestion(storeId, SuggestionType.STOCK_ALERT, "옛 버전", "NORMAL", "SUPERSEDED", 1);

        list(storeId).andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[*].title").value(contains("확인 완료", "검토 대기")));
        list(storeId, get("/api/stores/" + storeId + "/agent/suggestions").param("status", "PENDING"))
                .andExpect(jsonPath("$.content[*].title").value(contains("검토 대기")));
        list(storeId, get("/api/stores/" + storeId + "/agent/suggestions").param("status", "SUPERSEDED"))
                .andExpect(jsonPath("$.content[*].title").value(contains("옛 버전")));
    }

    @Test
    void 메뉴_개선_추천은_목록에_넣지_않는다() throws Exception {
        suggestion(storeId, SuggestionType.MENU, "신메뉴 추천", "NORMAL", "PENDING", 1);
        Long improve = suggestion(storeId, SuggestionType.MENU, "라떼 개선 방향", "NORMAL", "PENDING", 1);
        jdbc.update("update suggestion set workflow_key = 'menu-improve:menu:1' where suggestion_id = ?", improve);

        list(storeId).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[*].title").value(contains("신메뉴 추천")));
        list(storeId, get("/api/stores/" + storeId + "/agent/suggestions").param("type", "MENU").param("status", "PENDING"))
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void 유형으로_거른다() throws Exception {
        suggestion(storeId, SuggestionType.STOCK_ALERT, "우유 부족 예상", "URGENT", "PENDING", 1);
        suggestion(storeId, SuggestionType.PURCHASE, "우유 발주안", "URGENT", "PENDING", 2);
        suggestion(storeId, SuggestionType.COUPON, "쿠폰 제안", "NORMAL", "PENDING", 1);

        list(storeId, get("/api/stores/" + storeId + "/agent/suggestions").param("type", "STOCK_ALERT"))
                .andExpect(jsonPath("$.content[*].title").value(contains("우유 부족 예상")));
        list(storeId, get("/api/stores/" + storeId + "/agent/suggestions").param("type", "STOCK_ALERT", "PURCHASE"))
                .andExpect(jsonPath("$.content[*].title").value(contains("우유 부족 예상", "우유 발주안")));
    }

    @Test
    void 페이지로_나눠_주고_한_번에_최대_100개() throws Exception {
        for (int i = 1; i <= 3; i++) {
            suggestion(storeId, SuggestionType.STOCK_ALERT, "알림 " + i, "NORMAL", "PENDING", i);
        }

        list(storeId, get("/api/stores/" + storeId + "/agent/suggestions").param("size", "2").param("page", "1"))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.content[*].title").value(contains("알림 3")));
        // 화면이 sort 를 보내도 정렬은 고정이다
        list(storeId, get("/api/stores/" + storeId + "/agent/suggestions").param("sort", "title,desc"))
                .andExpect(jsonPath("$.content[*].title").value(contains("알림 1", "알림 2", "알림 3")));
        // 한 번에 최대 100개: 더 큰 size 는 100 으로 줄인다
        list(storeId, get("/api/stores/" + storeId + "/agent/suggestions").param("size", "2000"))
                .andExpect(jsonPath("$.size").value(100))
                .andExpect(jsonPath("$.totalElements").value(3));
    }

    @Test
    void 내_매장_제안만_보이고_남의_매장_주소는_403() throws Exception {
        suggestion(storeId, SuggestionType.STOCK_ALERT, "내 알림", "URGENT", "PENDING", 1);
        suggestion(otherStoreId, SuggestionType.STOCK_ALERT, "옆 가게 알림", "URGENT", "PENDING", 1);

        list(storeId).andExpect(jsonPath("$.content[*].title").value(contains("내 알림")));
        list(otherStoreId).andExpect(status().isForbidden());
    }
}
