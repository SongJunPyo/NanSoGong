package com.nansogong;

import com.nansogong.dto.ExpenseConfirmationRequest;
import com.nansogong.model.ExpenseCategory;
import com.nansogong.model.ExpenseConfirmationStatus;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.ExpenseService;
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

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.UUID;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 재무 캘린더 날짜별 운영 비용 흐름 (구현-5-2, #211): 비용 등록 → GET /sales/calendar/expenses?month= 를 실제 DB 로 따라간다.
 *
 * 11월: 월세 1,000,000 원 EVEN 10-16 ~ 11-15 (31일, 하루 32,258.06…) + 기타 5,000 원 ON_DATE 11-02
 * → 11월 몫 = 1,000,000 × 15 ÷ 31 + 5,000 = 488,870.97… → 월 합계 488,871 (날짜 칸을 더하면 488,870, 1원 차이)
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class SalesCalendarExpenseFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired ExpenseService expenseService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired JdbcTemplate jdbc;

    MockMvc mockMvc;
    Long memberId, storeId;
    String base;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId);
        base = "/api/stores/" + storeId + "/sales";

        expense("RENT", "1000000", "2026-10-16", "2026-11-15", "EVEN", "APPLIED");
        expense("OTHER", "5000", "2026-11-02", "2026-11-02", "ON_DATE", "APPLIED");
        expense("RENT", "1000000", "2026-10-16", "2026-11-15", "EVEN", "DUPLICATE_CANDIDATE");   // 중복 후보는 빠진다
        expense("UTILITY", "70000", "2026-11-05", "2026-11-05", "ON_DATE", "EXCLUDED");          // 제외한 비용도 빠진다
        expense("FEE", "30000", "2026-12-01", "2026-12-01", "ON_DATE", "APPLIED");               // 다음 달
    }

    @Test
    void 날짜별로_배분하고_월_합계는_한_번만_반올림한다() throws Exception {
        call(get(base + "/calendar/expenses").param("month", "2026-11"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.month").value("2026-11"))
                .andExpect(jsonPath("$.days", hasSize(30)))
                .andExpect(jsonPath("$.days[0].date").value("2026-11-01"))
                .andExpect(jsonPath("$.days[0].amount").value(32258))                       // 1,000,000 ÷ 31
                .andExpect(jsonPath("$.days[0].items", hasSize(1)))
                .andExpect(jsonPath("$.days[0].items[0].category").value("RENT"))
                .andExpect(jsonPath("$.days[0].items[0].allocation").value("EVEN"))
                .andExpect(jsonPath("$.days[0].items[0].amount").value(1000000))            // 원래 금액
                .andExpect(jsonPath("$.days[0].items[0].periodStart").value("2026-10-16"))  // 지난달부터 걸친 비용
                .andExpect(jsonPath("$.days[0].items[0].appliedAmount").value(32258))
                .andExpect(jsonPath("$.days[1].amount").value(37258))                       // 32,258.06 + 5,000 (발생일 전액)
                .andExpect(jsonPath("$.days[1].items[*].category").value(contains("RENT", "OTHER")))   // 분류 순
                .andExpect(jsonPath("$.days[4].amount").value(32258))                       // 제외한 공과금 없음
                .andExpect(jsonPath("$.days[14].amount").value(32258))                      // 11-15 적용 끝
                .andExpect(jsonPath("$.days[15].amount").value(0))                          // 11-16 비용 없음 → 0
                .andExpect(jsonPath("$.days[15].items", empty()))
                .andExpect(jsonPath("$.total").value(488871));                              // 날짜 칸 합 488,870 과 1원 차이

        // 월 합계는 원가율 · 비용 구성의 운영 비용과 같다 (같은 배분 · 반올림)
        call(get(base + "/costs").param("from", "2026-11-01").param("to", "2026-11-30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.operatingCost").value(488871));
    }

    @Test
    void 달마다_그_달의_날짜만_나온다() throws Exception {
        call(get(base + "/calendar/expenses").param("month", "2026-02"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days", hasSize(28)))
                .andExpect(jsonPath("$.total").value(0));
        call(get(base + "/calendar/expenses").param("month", "2028-02")).andExpect(jsonPath("$.days", hasSize(29)));
        call(get(base + "/calendar/expenses").param("month", "2026-12"))
                .andExpect(jsonPath("$.days", hasSize(31)))
                .andExpect(jsonPath("$.days[0].amount").value(30000))
                .andExpect(jsonPath("$.total").value(30000));
    }

    @Test
    void 확인하지_않은_분류는_따로_알린다() throws Exception {
        call(get(base + "/calendar/expenses").param("month", "2026-11"))
                .andExpect(jsonPath("$.unconfirmed", hasSize(5)));                          // 기록 없음 = 미확인

        confirm(ExpenseCategory.RENT, ExpenseConfirmationStatus.CONFIRMED);
        confirm(ExpenseCategory.PAYROLL, ExpenseConfirmationStatus.NOT_APPLICABLE);
        call(get(base + "/calendar/expenses").param("month", "2026-11"))
                .andExpect(jsonPath("$.unconfirmed[*].category").value(contains("FEE", "UTILITY", "OTHER")))
                .andExpect(jsonPath("$.unconfirmed[*].category").value(not(contains("RENT"))));
    }

    @Test
    void 남의_매장은_403_잘못된_달은_400() throws Exception {
        Long intruder = newMember();
        mockMvc.perform(get(base + "/calendar/expenses").param("month", "2026-11").with(asMember(intruder)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        call(get(base + "/calendar/expenses").param("month", "2026-13")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("월(month)을 YYYY-MM 형식으로 넣어 주세요"));
        call(get(base + "/calendar/expenses")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    // ---- 도우미 ----

    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(asMember(memberId)));
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor asMember(Long id) {
        return jwt().jwt(j -> j.subject(String.valueOf(id)));
    }

    private void expense(String category, String amount, String start, String end, String allocation, String status) {
        jdbc.update("""
                INSERT INTO expense (store_id, category, amount, period_start, period_end, source, allocation, status)
                VALUES (?, ?, ?, ?, ?, 'MANUAL', ?, ?)
                """, storeId, category, new BigDecimal(amount), Date.valueOf(LocalDate.parse(start)),
                Date.valueOf(LocalDate.parse(end)), allocation, status);
    }

    private void confirm(ExpenseCategory category, ExpenseConfirmationStatus status) {
        expenseService.confirmMonth(memberId, storeId, 2026, 11, category, new ExpenseConfirmationRequest(status));
    }

    private Long newMember() {
        return memberRepository.save(
                Member.create("c" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    private Long newStore(Long ownerId) {
        long seq = storeRepository.count() + 1;
        return storeRepository.save(Store.create(ownerId, "%09d%d".formatted(ownerId, seq % 10), "비용카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }
}
