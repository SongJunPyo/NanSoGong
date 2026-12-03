package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.SalesFinanceCalculator.Scenario;
import com.nansogong.service.SalesFinanceScenarioService;
import com.nansogong.service.StoreService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 실제 은행·모델 호출 없이 요청 → 소유권 DB 조회 → 계산 → 후보 응답을 검증한다. */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class SalesFinanceGuidanceFlowTest {
    @Autowired WebApplicationContext context;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean SalesFinanceScenarioService scenarios;
    @MockitoSpyBean StoreService ownership;
    MockMvc mvc;
    Long owner, store;
    String url;

    @BeforeEach void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        owner = members.save(Member.create("f" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
        store = stores.save(Store.create(owner, "%010d".formatted(System.nanoTime() % 10000000000L), "시연", "테스트", LocalDate.of(2026, 1, 1))).getId();
        url = "/api/stores/" + store + "/sales/finance-guidance";
        when(scenarios.get(any(), anyInt())).thenAnswer(invocation -> new SalesFinanceScenarioService().get(invocation.getArgument(0), invocation.getArgument(1)));
    }

    @Test void 반복_조회는_같은_후보를_반환하고_실제_거래와_비용은_만들지_않는다() throws Exception {
        Long before = jdbc.queryForObject("select count(*) from bank_transaction where store_id=?", Long.class, store);
        for (int i = 0; i < 2; i++) {
            mvc.perform(get(url).with(jwt().jwt(j -> j.subject(owner.toString()))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.source").value("DEMO"))
                    .andExpect(jsonPath("$.method").value("RULES"))
                    .andExpect(jsonPath("$.projection.points", hasSize(8)))
                    .andExpect(jsonPath("$.projection.shortfall").value(200000))
                    .andExpect(jsonPath("$.candidates[0].productId").value("P020006667"))
                    .andExpect(jsonPath("$.candidates[0].evidence.shortfall").value(200000))
                    .andExpect(jsonPath("$.candidates[0].interestRate").doesNotExist());
        }
        assertEquals(before, jdbc.queryForObject("select count(*) from bank_transaction where store_id=?", Long.class, store));
        assertEquals(0L, jdbc.queryForObject("select count(*) from expense where store_id=?", Long.class, store));
    }

    @Test void 잘못된_조건은_400_다른_매장은_403_비로그인은_401이다() throws Exception {
        for (String query : new String[]{"days=8", "days=x", "days=-1", "days=31", "purpose=OTHER", "prerequisite=true"}) {
            mvc.perform(get(url + "?" + query).with(jwt().jwt(j -> j.subject(owner.toString()))))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SALES_FINANCE_INVALID_REQUEST"));
        }
        mvc.perform(get(url).with(jwt().jwt(j -> j.subject(Long.toString(owner + 10000)))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
    }

    @Test void 용도별_후보와_필수조건_불일치를_구분한다() throws Exception {
        mvc.perform(get(url).param("days", "7").param("purpose", "REFINANCE").with(jwt().jwt(j -> j.subject(owner.toString()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.projection.points", hasSize(8)))
                .andExpect(jsonPath("$.candidates[0].productId").value("P020006795"));
        mvc.perform(get(url).param("purpose", "INTERIOR").param("prerequisite", "NOT_MET").with(jwt().jwt(j -> j.subject(owner.toString()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.candidates", hasSize(0)))
                .andExpect(jsonPath("$.candidateReason").value("PURPOSE_REQUIREMENT_NOT_MET"));
    }

    @Test void 삼십일_실제_시연은_여유자금과_대출후보_없음을_보여준다() throws Exception {
        mvc.perform(get(url).param("days", "30").param("purpose", "INTERIOR").with(jwt().jwt(j -> j.subject(owner.toString()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.projection.points", hasSize(31)))
                .andExpect(jsonPath("$.projection.minimumBalance").value(1600000))
                .andExpect(jsonPath("$.projection.shortfall").value(0))
                .andExpect(jsonPath("$.projection.surplus").value(600000))
                .andExpect(jsonPath("$.candidateReason").value("NO_SHORTFALL"))
                .andExpect(jsonPath("$.candidates", hasSize(0)));
    }

    @Test void 누락_시나리오는_null_여유자금은_부족경고와_대출후보가_없다() throws Exception {
        when(scenarios.get(any(), anyInt())).thenAnswer(invocation -> new Scenario("DEMO", invocation.getArgument(0), 7, null, BigDecimal.valueOf(1000000), null));
        mvc.perform(get(url).with(jwt().jwt(j -> j.subject(owner.toString())))).andExpect(status().isOk())
                .andExpect(jsonPath("$.projection.status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.projection.shortfall").isEmpty()).andExpect(jsonPath("$.candidates", hasSize(0)));
        when(scenarios.get(any(), anyInt())).thenAnswer(invocation -> {
            var good = new SalesFinanceScenarioService().get(invocation.getArgument(0), 7);
            return new Scenario("DEMO", good.asOfDate(), 7, BigDecimal.valueOf(9000000), good.operatingMinimum(), good.entries());
        });
        mvc.perform(get(url).with(jwt().jwt(j -> j.subject(owner.toString())))).andExpect(status().isOk())
                .andExpect(jsonPath("$.projection.shortfall").value(0)).andExpect(jsonPath("$.projection.surplus").value(5600000))
                .andExpect(jsonPath("$.candidateReason").value("NO_SHORTFALL")).andExpect(jsonPath("$.candidates", hasSize(0)));
    }

    @Test void 조회_실패는_503이며_가짜_성공으로_바꾸지_않는다() throws Exception {
        for (RuntimeException error : new RuntimeException[]{new DataAccessResourceFailureException("test-only"),
                new CannotCreateTransactionException("test-only")}) {
            doThrow(error).when(ownership).checkOwner(owner, store);
            mvc.perform(get(url).with(jwt().jwt(j -> j.subject(owner.toString()))))
                    .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("UNAVAILABLE"));
        }
    }
}
