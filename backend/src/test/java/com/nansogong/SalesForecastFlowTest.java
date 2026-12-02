package com.nansogong;

import com.nansogong.common.AppProperties;
import com.nansogong.model.*;
import com.nansogong.repository.*;
import com.nansogong.service.AgentForecastService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.hamcrest.Matchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class SalesForecastFlowTest {
    @Autowired WebApplicationContext context;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired MenuRepository menus;
    @Autowired DemandForecastRepository forecasts;
    @Autowired AgentForecastService forecastService;
    @Autowired AppProperties props;
    MockMvc mvc;
    Long owner, store, a, b;
    LocalDate today;
    String path, version;
    @BeforeEach void prepare() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        owner = members.save(Member.create("forecast" + UUID.randomUUID().toString().substring(0, 15), "hash", "검증", "01000000000")).getId();
        today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        // 사업자번호는 유일하다. 다른 테스트의 "%09dN" (0 으로 시작) 과 겹치지 않게 8 로 시작한다
        store = stores.save(Store.create(owner, "8%09d".formatted(owner), "예측카페", "검증", today.minusYears(1))).getId();
        a = menus.save(Menu.create(store, "커피", "음료", new BigDecimal("1000"), MenuSource.MANUAL)).getId();
        b = menus.save(Menu.create(store, "라떼", "음료", new BigDecimal("2000"), MenuSource.MANUAL)).getId();
        path = "/api/stores/" + store + "/sales/forecast";
        version = props.forecast().modelVersion();
    }
    void row(Long menu, LocalDate date, String qty, Instant asOf) {
        forecasts.saveAndFlush(DemandForecast.create(store, menu, date, new BigDecimal(qty), null, null, version, Map.of("method", "BASELINE"), asOf));
    }
    org.springframework.test.web.servlet.ResultActions call(LocalDate from, LocalDate to) throws Exception {
        return mvc.perform(get(path).param("from", from.toString()).param("to", to.toString()).with(jwt().jwt(j -> j.subject(owner.toString()))));
    }
    @Test void 저장된_최신_수요_조회부터_현재_가격_환산까지() throws Exception {
        row(a, today, "99", Instant.now().minusSeconds(3 * 86400));
        row(a, today, "10.25", Instant.now().minusSeconds(86400));
        row(b, today, "2.50", Instant.now().minusSeconds(86400));
        call(today, today).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETE"))
                .andExpect(jsonPath("$.totals.total").value(15250))
                .andExpect(jsonPath("$.forecast[0].receivedMenus").value(2))
                .andExpect(jsonPath("$.modelVersions[0]").value(version));
    }
    @Test void 메뉴_날짜_누락과_실제_예측_0을_구분한다() throws Exception {
        row(a, today, "0", Instant.now()); row(b, today, "0", Instant.now());
        row(a, today.plusDays(1), "3", Instant.now());
        call(today, today.plusDays(2)).andExpect(jsonPath("$.status").value("PARTIAL"))
                .andExpect(jsonPath("$.forecast[0].amount").value(0))
                .andExpect(jsonPath("$.forecast[1].amount").isEmpty())
                .andExpect(jsonPath("$.forecast[1].receivedAmount").value(3000))
                .andExpect(jsonPath("$.forecast[2].receivedAmount").isEmpty())
                .andExpect(jsonPath("$.totals.total").isEmpty());
    }
    @Test void 저장_거부_후에도_이전_예측과_기준시각을_유지한다() throws Exception {
        var old = Instant.now().minusSeconds(2 * 86400);
        row(a, today, "1", old); row(b, today, "1", old);
        var rejected = forecastService.saveForecasts(store, List.of(a,b), today, today, Instant.now(), null);
        org.junit.jupiter.api.Assertions.assertEquals(AgentForecastService.SaveOutcome.REJECTED, rejected.outcome());
        call(today, today).andExpect(jsonPath("$.totals.total").value(3000))
                .andExpect(jsonPath("$.forecast[0].dataAgeDays").value(2))
                .andExpect(jsonPath("$.limitations", hasItem("EARLIER_DATA_INCLUDED")));
    }
    @Test void 미수신_실제_매출과_예측_없음을_0으로_만들지_않는다() throws Exception {
        call(today.minusDays(1), today).andExpect(jsonPath("$.status").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.actual[0].amount").isEmpty())
                .andExpect(jsonPath("$.totals.total").isEmpty())
                .andExpect(jsonPath("$.coverage.completeForecastDays").value(0));
    }
    @Test void 소유권과_기간_입력_오류를_본문과_함께_반환한다() throws Exception {
        mvc.perform(get(path).param("from",today.toString()).param("to",today.toString()).with(jwt().jwt(j->j.subject("999999999"))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        call(today, today.minusDays(1)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isNotEmpty());
        mvc.perform(get(path).param("from","bad").param("to",today.toString()).with(jwt().jwt(j->j.subject(owner.toString()))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get(path).with(jwt().jwt(j->j.subject(owner.toString())))).andExpect(status().isBadRequest());
    }
}
