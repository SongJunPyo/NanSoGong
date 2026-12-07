package com.nansogong;

import com.nansogong.dto.SalesForecastResponse;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.SalesForecastService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 별도 Testcontainers DB의 저장 정산·비용 → 읽기 전용 계산 API. 예측만 가짜이며 실제 은행·모델을 부르지 않는다. */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class SalesFundsPlanFlowTest {
    @Autowired WebApplicationContext context;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean SalesForecastService forecasts;
    MockMvc mvc;
    Long owner, store, pos;
    String url;
    LocalDate today;

    @BeforeEach void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        owner = members.save(Member.create("fp" + UUID.randomUUID().toString().substring(0, 20), "hash", "검증", "010-0000-0000")).getId();
        store = stores.save(Store.create(owner, "%010d".formatted(owner), "검증 카페", "검증", LocalDate.of(2026, 1, 1))).getId();
        today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        url = "/api/stores/" + store + "/sales/funds-plan";
        pos = jdbc.queryForObject("INSERT INTO integration(store_id,provider,status,auth_ref,connected_at) VALUES (?,'TOSS_PLACE','CONNECTED','test-reference',now()) RETURNING integration_id", Long.class, store);
        when(forecasts.get(eq(owner), eq(store), any(), any())).thenReturn(forecast(List.of()));
    }

    @Test void 미입력잔액과_정산미수신은_0원이_아니며_달력은_오늘부터_정확한기간이다() throws Exception {
        call("{}").andExpect(status().isOk()).andExpect(jsonPath("$.source").value("STORE_RECORDS"))
                .andExpect(jsonPath("$.asOfDate").value(today.toString()))
                .andExpect(jsonPath("$.through").value(today.plusDays(6).toString()))
                .andExpect(jsonPath("$.calendar", hasSize(7)))
                .andExpect(jsonPath("$.projection.status").value("NEEDS_BALANCE"))
                .andExpect(jsonPath("$.projection.shortfall").value(nullValue()))
                .andExpect(jsonPath("$.settlements.todayAmount").value(nullValue()));
        call("{\"days\":30,\"openingBalance\":0}").andExpect(jsonPath("$.calendar", hasSize(30)))
                .andExpect(jsonPath("$.projection.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.projection.shortfall").value(0));
    }

    @Test void 저장정산과_확인결제일을_한번씩_반영하고_반복계산은_거래나비용을_만들지않는다() throws Exception {
        payment("APPROVED", "CARD", 200, today, 200);
        long expense = expense(500);
        String body = """
                {"openingBalance":100,"expenseDates":[{"expenseId":%d,"paymentDate":"%s"}],
                 "additionalExpenses":[{"label":"원재료 결제","date":"%s","amount":50}]}
                """.formatted(expense, today.plusDays(1), today.plusDays(2));
        for (int i = 0; i < 2; i++) call(body).andExpect(status().isOk())
                .andExpect(jsonPath("$.settlements.todayAmount").value(200))
                .andExpect(jsonPath("$.calendar[0].balance").value(300))
                .andExpect(jsonPath("$.calendar[1].expense").value(500))
                .andExpect(jsonPath("$.projection.firstShortfallDate").value(today.plusDays(1).toString()))
                .andExpect(jsonPath("$.projection.minimumDate").value(today.plusDays(2).toString()))
                .andExpect(jsonPath("$.projection.shortfall").value(250));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM bank_transaction WHERE store_id=?", Long.class, store));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM expense WHERE store_id=?", Long.class, store));
    }

    @Test void 취소현금대사완료_정산은_예정액에서_빠지고_실제0원은_보존한다() throws Exception {
        payment("CANCELED", "CARD", 900, today, 900);
        payment("APPROVED", "CASH", 800, today, 800);
        long matched = payment("APPROVED", "CARD", 700, today, 700);
        jdbc.update("UPDATE sales_payment SET match_status='MATCHED' WHERE sales_payment_id=?", matched);
        payment("APPROVED", "EASY_PAY", 0, today, 0);
        call("{\"openingBalance\":100}").andExpect(status().isOk())
                .andExpect(jsonPath("$.settlements.todayAmount").value(0))
                .andExpect(jsonPath("$.settlements.todayCount").value(1))
                .andExpect(jsonPath("$.projection.closingBalance").value(100));
    }

    @Test void 결제일미확인은_자동출금으로_잡지않고_예비자금과_보관가능액을_구분한다() throws Exception {
        expense(1000);
        long order = order(today, 1000);
        jdbc.update("""
                INSERT INTO sales_order_item(store_id,sales_order_id,line_no,pos_menu_code,menu_name,quantity,unit_price,amount)
                VALUES (?,?,1,'TEST','검증 메뉴',1,1000,1000)
                """, store, order);
        call("{\"openingBalance\":5000,\"reservePercentage\":10}").andExpect(status().isOk())
                .andExpect(jsonPath("$.undatedExpenses").value(1))
                .andExpect(jsonPath("$.projection.closingBalance").value(5000))
                .andExpect(jsonPath("$.reserveAmount").value(nullValue()))
                .andExpect(jsonPath("$.parkingAmount").value(nullValue()));
    }

    @Test void 시작잔액이_이미_부족하면_오늘을_부족일로_보여준다() throws Exception {
        payment("APPROVED", "CARD", 200, today, 200);
        call("{\"openingBalance\":-100}").andExpect(status().isOk())
                .andExpect(jsonPath("$.projection.firstShortfallDate").value(today.toString()))
                .andExpect(jsonPath("$.projection.shortfall").value(100))
                .andExpect(jsonPath("$.projection.closingBalance").value(100));
    }

    @Test void 예측누락이면_예상잔액은_미확인이고_등록내역만의_계산은_남긴다() throws Exception {
        call("{\"openingBalance\":100,\"depositDelayDays\":1,\"receiptPercentage\":50}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.projection.status").value("FORECAST_INCOMPLETE"))
                .andExpect(jsonPath("$.projection.minimumBalance").value(nullValue()))
                .andExpect(jsonPath("$.registeredProjection.closingBalance").value(100))
                .andExpect(jsonPath("$.missingForecastDays").value(5));
    }

    @Test void 예측은_지연비율을_반영하고_저장주문이있는날은_중복입금하지않는다() throws Exception {
        var days = IntStream.rangeClosed(1, 6).mapToObj(i -> new SalesForecastResponse.Day(today.plusDays(i),
                BigDecimal.valueOf(100), BigDecimal.valueOf(100), 1, 1, List.of(), null, null, null)).toList();
        when(forecasts.get(eq(owner), eq(store), any(), any())).thenReturn(forecast(days));
        order(today.plusDays(1), 100);
        call("{\"openingBalance\":0,\"depositDelayDays\":1,\"receiptPercentage\":50}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.calendar[2].estimatedReceipt").value(0))
                .andExpect(jsonPath("$.calendar[3].estimatedReceipt").value(50))
                .andExpect(jsonPath("$.projection.closingBalance").value(200));
    }

    @Test void 잘못된금액기간날짜_중복지출과_다른매장_접근을_거절한다() throws Exception {
        for (String body : List.of("{\"days\":8}", "{\"operatingMinimum\":-1}", "{\"receiptPercentage\":50}",
                "{\"openingBalance\":0.001}", "{\"depositDelayDays\":15,\"receiptPercentage\":50}",
                "{\"reservePercentage\":101}", "{\"expenseDates\":[{\"expenseId\":999999,\"paymentDate\":\"" + today + "\"}]}"))
            call(body).andExpect(status().isBadRequest());
        long expense = expense(100);
        call("{\"expenseDates\":[{\"expenseId\":" + expense + ",\"paymentDate\":\"" + today.minusDays(1) + "\"}]}").andExpect(status().isBadRequest());
        call("{\"expenseDates\":[{\"expenseId\":" + expense + ",\"paymentDate\":\"" + today + "\"},{\"expenseId\":" + expense + ",\"paymentDate\":\"" + today + "\"}]}").andExpect(status().isBadRequest());
        mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content("{}").with(jwt().jwt(j -> j.subject(Long.toString(owner + 10000)))))
                .andExpect(status().isForbidden());
        mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
    }

    @Test void 예측을_끄면_예측장애와_무관하게_등록내역으로_계산한다() throws Exception {
        when(forecasts.get(any(), any(), any(), any())).thenThrow(new IllegalStateException("예측 조회 장애"));
        payment("APPROVED", "CARD", 200, today, 200);
        for (String body : List.of("{\"openingBalance\":100}",
                "{\"openingBalance\":100,\"depositDelayDays\":1,\"receiptPercentage\":0}",
                "{\"openingBalance\":100,\"depositDelayDays\":14,\"receiptPercentage\":50}")) {
            call(body).andExpect(status().isOk()).andExpect(jsonPath("$.projection.closingBalance").value(300))
                    .andExpect(jsonPath("$.registeredProjection.closingBalance").value(300))
                    .andExpect(jsonPath("$.forecastSales").value(nullValue()));
        }
        verifyNoInteractions(forecasts);
    }

    @Test void 입금예정일이_지난_미입금은_안내하되_오늘입금이나_잔액에_더하지않는다() throws Exception {
        payment("APPROVED", "CARD", 500, today.minusDays(40), 500);
        payment("CANCELED", "CARD", 600, today.minusDays(1), 600);
        payment("APPROVED", "CASH", 700, today.minusDays(1), 700);
        call("{\"openingBalance\":100}").andExpect(status().isOk())
                .andExpect(jsonPath("$.settlements.overdueAmount").value(500))
                .andExpect(jsonPath("$.settlements.overdueCount").value(1))
                .andExpect(jsonPath("$.settlements.entries[0].date").value(today.minusDays(40).toString()))
                .andExpect(jsonPath("$.settlements.todayCount").value(0))
                .andExpect(jsonPath("$.projection.closingBalance").value(100));
    }

    @Test void 이전달_미결제비용도_날짜를_확인한뒤_반영한다() throws Exception {
        long id = expense(500);
        jdbc.update("UPDATE expense SET period_start=?, period_end=? WHERE expense_id=?", today.minusMonths(1).withDayOfMonth(1), today.withDayOfMonth(1).minusDays(1), id);
        call("{\"openingBalance\":1000}").andExpect(status().isOk())
                .andExpect(jsonPath("$.undatedExpenses").value(1))
                .andExpect(jsonPath("$.expenses[0].expenseId").value(id))
                .andExpect(jsonPath("$.projection.closingBalance").value(1000));
        call("{\"openingBalance\":1000,\"expenseDates\":[{\"expenseId\":" + id + ",\"paymentDate\":\"" + today.plusDays(1) + "\"}]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.calendar[1].expense").value(500))
                .andExpect(jsonPath("$.projection.closingBalance").value(500));
        jdbc.update("UPDATE expense SET status='EXCLUDED' WHERE expense_id=?", id);
        call("{\"expenseDates\":[{\"expenseId\":" + id + ",\"paymentDate\":\"" + today + "\"}]}")
                .andExpect(status().isBadRequest());
    }

    @Test void 당월_매출을_모두_받은경우만_예비자금을_계산한다() throws Exception {
        for (int day = 1; day <= today.getDayOfMonth(); day++) {
            long id = order(today.withDayOfMonth(day), 1000);
            jdbc.update("""
                INSERT INTO sales_order_item(store_id,sales_order_id,line_no,pos_menu_code,menu_name,quantity,unit_price,amount)
                VALUES (?,?,1,'TEST','검증 메뉴',1,1000,1000)
                """, store, id);
        }
        call("{\"openingBalance\":5000,\"reservePercentage\":10}").andExpect(status().isOk())
                .andExpect(jsonPath("$.receivedSalesDays").value(today.getDayOfMonth()))
                .andExpect(jsonPath("$.reserveAmount").value(today.getDayOfMonth() * 100));
    }

    private ResultActions call(String body) throws Exception {
        return mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body).with(jwt().jwt(j -> j.subject(owner.toString()))));
    }
    private long order(LocalDate date, int amount) {
        // 오전에도 당일 주문이 미래 매출로 제외되지 않도록 한국 자정에 발생한 판매로 만든다.
        return jdbc.queryForObject("""
                INSERT INTO sales_order(store_id,integration_id,external_order_id,ordered_at,business_date,total_amount,status,received_at,raw_payload)
                VALUES (?,?,?,?,?,?,'COMPLETED',now(),'{}') RETURNING sales_order_id
                """, Long.class, store, pos, UUID.randomUUID().toString(), Timestamp.from(date.atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant()), date, amount);
    }
    private long payment(String status, String method, int amount, LocalDate date, int expected) {
        return jdbc.queryForObject("""
                INSERT INTO sales_payment(store_id,sales_order_id,external_payment_id,method,amount,approved_at,status,canceled_at,expected_deposit_date,expected_deposit_amount)
                VALUES (?,?,?,?,?,now(),?,CASE WHEN ?='CANCELED' THEN now() END,?,?) RETURNING sales_payment_id
                """, Long.class, store, order(today, amount), UUID.randomUUID().toString(), method, amount, status, status, date, expected);
    }
    private long expense(int amount) {
        return jdbc.queryForObject("""
                INSERT INTO expense(store_id,category,amount,period_start,period_end,source,allocation,status)
                VALUES (?,'RENT',?,?,?,'MANUAL','EVEN','APPLIED') RETURNING expense_id
                """, Long.class, store, amount, today, today.plusDays(29));
    }
    private SalesForecastResponse forecast(List<SalesForecastResponse.Day> days) {
        return new SalesForecastResponse(store, today.plusDays(1), today.plusDays(6), today, null, today, "PARTIAL", null,
                List.of(), List.of(), days, new SalesForecastResponse.Totals(null, null, null, null, null), null, List.of(), List.of());
    }
}
