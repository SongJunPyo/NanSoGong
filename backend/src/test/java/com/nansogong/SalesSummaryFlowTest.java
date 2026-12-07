package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.NullSource;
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
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 매출 조회 흐름 (구현-5-1 · 5-2, #52 매출 집계 기준): 저장된 판매 → 조회 API 결과까지 실제 DB(Testcontainers)로 따라간다.
 * 판매는 판매 저장(saveOrders)이 주문마다 새 트랜잭션으로 커밋해서, 여기서는 취소 · 할인 조합을 바로 넣으려고 SQL 로 넣는다.
 *
 * 판매 (2026-11, 11-02 이 월요일). POS 는 11-04 12:00 (한국 시간) 까지 받았다.
 *   11-02 09:10 A: 4500 × 2 중 1 취소 (줄 9000 → 4500) + 5000 × 1 할인 1000 (줄 4000)
 *   11-02 13:30 B: 5000 × 1 전부 취소 (취소는 11-03 에 들어옴) → 주문 건수에서 빠진다
 *   11-02 13:45 C: 3000 × 3 (줄 9000)
 *   11-03 23:50 D: 1000 × 3 할인 1 중 1 취소 (줄 2999 → 1999.33…) → 자정 직전이라 11-03
 *   11-09 12:00 E: 6000 × 1 (받은 범위 밖이지만 판매가 들어온 날)
 *   다른 매장의 11-02 판매는 섞이지 않는다
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class SalesSummaryFlowTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired jakarta.persistence.EntityManager entityManager;
    @Autowired com.nansogong.service.StoreService stores;
    @Autowired com.nansogong.service.IntegrationService integrations;
    @Autowired com.nansogong.repository.SalesOrderRepository orders;

    MockMvc mockMvc;
    Long memberId, storeId, posId;
    String base;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId, 1);
        base = "/api/stores/" + storeId + "/sales";
        posId = newPos(storeId, "CONNECTED", "2026-11-04T12:00:00+09:00");

        order(storeId, posId, "A", "2026-11-02T09:10:00+09:00", null, line(4500, 2, 1, 0), line(5000, 1, 0, 1000));
        order(storeId, posId, "B", "2026-11-02T13:30:00+09:00", "2026-11-03T10:00:00+09:00", line(5000, 1, 1, 0));
        order(storeId, posId, "C", "2026-11-02T13:45:00+09:00", null, line(3000, 3, 0, 0));
        order(storeId, posId, "D", "2026-11-03T23:50:00+09:00", null, line(1000, 3, 1, 1));
        order(storeId, posId, "E", "2026-11-09T12:00:00+09:00", null, line(6000, 1, 0, 0));

        Long otherStore = newStore(newMember(), 2);
        order(otherStore, newPos(otherStore, "CONNECTED", "2026-11-30T00:00:00+09:00"), "X", "2026-11-02T10:00:00+09:00", null,
                line(99999, 1, 0, 0));
    }

    // ---- 기간 매출 ----

    @Test
    void 기간결제는_분할결제와_여러판매줄을_중복없이_집계하고_환불은_원주문일에_반영한다() throws Exception {
        periodPayment("A", "p1", 6000, false);
        periodPayment("A", "p2", 2000, false);
        periodPayment("B", "p3", 5000, true);
        periodPayment("C", "p4", 9000, false);
        periodPayment("D", "p5", 1000, false);
        for (int i = 0; i < 2; i++) call(get(base + "/summary").param("from", "2026-11-02").param("to", "2026-11-02")
                .param("compareFrom", "2026-11-03").param("compareTo", "2026-11-03"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.payments.basis").value("STORED_POS_PAYMENT_RECORDS"))
                .andExpect(jsonPath("$.payments.totals.status").value("RECEIVED"))
                .andExpect(jsonPath("$.payments.totals.orderCount").value(3))
                .andExpect(jsonPath("$.payments.totals.recordCount").value(4))
                .andExpect(jsonPath("$.payments.totals.paymentAmount").value(17000))
                .andExpect(jsonPath("$.payments.totals.refundAmount").value(5000))
                .andExpect(jsonPath("$.payments.comparison.totals.paymentAmount").value(1000))
                .andExpect(jsonPath("$.payments.comparison.paymentAmount.amount").value(16000))
                .andExpect(jsonPath("$.payments.comparison.paymentAmount.rate").value(1600.0))
                .andExpect(jsonPath("$.payments.comparison.refundAmount.rate").value(nullValue()));
    }

    @Test
    void 결제기록_미수신과_일부수신과_실제0원은_서로다르다() throws Exception {
        var request = get(base + "/summary").param("from", "2026-11-02").param("to", "2026-11-02");
        call(request).andExpect(jsonPath("$.payments.totals.status").value("NOT_RECEIVED"))
                .andExpect(jsonPath("$.payments.totals.paymentAmount").value(nullValue()));
        periodPayment("A", "p1", 0, false);
        call(get(base + "/summary").param("from", "2026-11-02").param("to", "2026-11-02"))
                .andExpect(jsonPath("$.payments.totals.status").value("PARTIAL"))
                .andExpect(jsonPath("$.payments.totals.paymentAmount").value(nullValue()));
        periodPayment("B", "p2", 0, false);
        periodPayment("C", "p3", 0, false);
        call(get(base + "/summary").param("from", "2026-11-02").param("to", "2026-11-02"))
                .andExpect(jsonPath("$.payments.totals.status").value("RECEIVED"))
                .andExpect(jsonPath("$.payments.totals.paymentAmount").value(0))
                .andExpect(jsonPath("$.payments.totals.refundAmount").value(0));
    }

    @Test
    void 부분환불이나_취소시각이_확인되지않으면_판매취소액으로_대신하지않는다() throws Exception {
        periodPayment("A", "p1", 8000, false);
        periodPayment("B", "p2", 5000, true);
        periodPayment("C", "p3", 9000, false);
        jdbc.update("UPDATE sales_payment SET canceled_at=null WHERE store_id=? AND external_payment_id='p2'", storeId);
        call(get(base + "/summary").param("from", "2026-11-02").param("to", "2026-11-02"))
                .andExpect(jsonPath("$.payments.totals.status").value("UNVERIFIED"))
                .andExpect(jsonPath("$.payments.totals.refundAmount").value(nullValue()));
        jdbc.update("UPDATE sales_payment SET canceled_at=approved_at WHERE store_id=? AND external_payment_id='p2'", storeId);
        jdbc.update("UPDATE sales_order SET status='PARTIALLY_REFUNDED' WHERE store_id=? AND external_order_id='A'", storeId);
        call(get(base + "/summary").param("from", "2026-11-02").param("to", "2026-11-02"))
                .andExpect(jsonPath("$.payments.totals.status").value("UNVERIFIED"))
                .andExpect(jsonPath("$.payments.totals.paymentAmount").value(nullValue()));
    }

    private void periodPayment(String order, String payment, int amount, boolean canceled) {
        jdbc.update("""
                INSERT INTO sales_payment(store_id,sales_order_id,external_payment_id,method,amount,approved_at,status,canceled_at)
                SELECT store_id,sales_order_id,?,'CARD',?,ordered_at,?,
                       CASE WHEN ? THEN TIMESTAMPTZ '2026-11-10 12:00:00+09' END
                FROM sales_order WHERE store_id=? AND external_order_id=?
                """, payment, amount, canceled ? "CANCELED" : "APPROVED", canceled, storeId, order);
    }

    @Test
    void 판매유형은_취소를_제외한_주문수이며_여러줄과_다른매장을_중복집계하지_않는다() throws Exception {
        jdbc.update("UPDATE sales_order SET order_type='DINE_IN' WHERE store_id=? AND external_order_id='A'", storeId);
        jdbc.update("UPDATE sales_order SET order_type='TAKEOUT' WHERE store_id=? AND external_order_id='C'", storeId);
        jdbc.update("UPDATE sales_order SET order_type='DELIVERY' WHERE store_id=? AND external_order_id='D'", storeId);
        jdbc.update("UPDATE sales_order SET order_type='UNKNOWN' WHERE store_id=? AND external_order_id='B'", storeId);
        call(get(base + "/summary").param("from", "2026-11-01").param("to", "2026-11-05"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overview.orderTypes[0].type").value("DINE_IN"))
                .andExpect(jsonPath("$.overview.orderTypes[0].orderCount").value(1))
                .andExpect(jsonPath("$.overview.orderTypes[0].share").value(33.3))
                .andExpect(jsonPath("$.overview.orderTypes[1].orderCount").value(1))
                .andExpect(jsonPath("$.overview.orderTypes[2].orderCount").value(1))
                .andExpect(jsonPath("$.overview.orderTypes[3].orderCount").value(0));
        jdbc.update("UPDATE sales_order SET order_type='UNKNOWN' WHERE store_id=? AND external_order_id='D'", storeId);
        call(get(base + "/summary").param("from", "2026-11-03").param("to", "2026-11-03"))
                .andExpect(jsonPath("$.overview.orderTypes[3].orderCount").value(1))
                .andExpect(jsonPath("$.overview.orderTypes[3].share").value(100));
    }

    @Test
    void 평균은_수신된날만_나누며_실제0과_미수신을_구분한다() throws Exception {
        call(get(base + "/summary").param("from", "2026-11-01").param("to", "2026-11-05"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overview.receivedDays").value(3))
                .andExpect(jsonPath("$.overview.hourAverages[9].salesAmount").value(2833))
                .andExpect(jsonPath("$.overview.hourAverages[9].orderCount").value(0.3))
                .andExpect(jsonPath("$.overview.weekdayAverages[0].salesAmount").value(17500))
                .andExpect(jsonPath("$.overview.weekdayAverages[2].salesAmount").value(0))
                .andExpect(jsonPath("$.overview.weekdayAverages[3].salesAmount").value(nullValue()));
        call(get(base + "/summary").param("from", "2026-11-06").param("to", "2026-11-07"))
                .andExpect(jsonPath("$.overview.orderTypes", hasSize(0)))
                .andExpect(jsonPath("$.overview.hourAverages[0].salesAmount").value(nullValue()))
                .andExpect(jsonPath("$.overview.receivedDays").value(0));
    }

    @Test
    void 기간_합계는_취소를_비율로_빼고_전부_취소된_주문은_건수에서_뺀다() throws Exception {
        call(get(base + "/summary").param("from", "2026-11-01").param("to", "2026-11-05"))
                .andExpect(status().isOk())
                // 11-02: 4500 + 4000 + 9000 = 17500 (B 는 0), 11-03: 1999.33… → 합계 19499.33… → 19499
                .andExpect(jsonPath("$.totals.salesAmount").value(19499))
                .andExpect(jsonPath("$.totals.orderCount").value(3))                // A · C · D (B 는 전부 취소)
                .andExpect(jsonPath("$.totals.averageOrderValue").value(6500))      // 19499.33… ÷ 3 = 6499.78 → 6500
                .andExpect(jsonPath("$.totals.discountAmount").value(1001))         // 1000 + 1 × 2/3 = 1000.67 → 1001
                .andExpect(jsonPath("$.totals.canceledAmount").value(10500))        // 줄 금액 29999 − 19499
                .andExpect(jsonPath("$.comparison").value(nullValue()))
                .andExpect(jsonPath("$.receivedFrom").value("2026-11-02"))          // 첫 판매 영업일
                .andExpect(jsonPath("$.syncedUntil").value("2026-11-04T03:00:00Z"))
                .andExpect(jsonPath("$.connections[0].integrationId").value(posId))
                .andExpect(jsonPath("$.groupBy").value("DAY"))
                .andExpect(jsonPath("$.trend", hasSize(5)))
                .andExpect(jsonPath("$.trend[*].start").value(contains("2026-11-01", "2026-11-02", "2026-11-03", "2026-11-04", "2026-11-05")))
                .andExpect(jsonPath("$.trend[0].salesAmount").value(nullValue()))   // 첫 판매 전: 받지 못한 날
                .andExpect(jsonPath("$.trend[1].salesAmount").value(17500))
                .andExpect(jsonPath("$.trend[1].orderCount").value(2))
                .andExpect(jsonPath("$.trend[2].salesAmount").value(1999))          // 자정 직전 판매는 그날
                .andExpect(jsonPath("$.trend[3].salesAmount").value(0))             // 받은 범위 안 판매 없는 날은 0
                .andExpect(jsonPath("$.trend[3].orderCount").value(0))
                .andExpect(jsonPath("$.trend[4].salesAmount").value(nullValue()))   // 마지막 동기화(11-04) 뒤: 받지 못한 날
                .andExpect(jsonPath("$.trend[4].orderCount").value(nullValue()));
    }

    @Test
    void 나중에_들어온_취소도_원래_영업일에서_뺀다() throws Exception {
        // B 는 11-02 판매, 취소는 11-03 에 들어왔다 → 11-02 에서 빠지고 11-03 은 D 만
        call(get(base + "/summary").param("from", "2026-11-03").param("to", "2026-11-03"))
                .andExpect(jsonPath("$.totals.salesAmount").value(1999))
                .andExpect(jsonPath("$.totals.canceledAmount").value(1000));
    }

    @Test
    void 비교_기간을_주면_증감액과_증감률_비교쪽이_0이거나_받지_못했으면_null() throws Exception {
        call(get(base + "/summary").param("from", "2026-11-03").param("to", "2026-11-03")
                .param("compareFrom", "2026-11-02").param("compareTo", "2026-11-02"))
                .andExpect(jsonPath("$.comparison.from").value("2026-11-02"))
                .andExpect(jsonPath("$.comparison.totals.salesAmount").value(17500))
                .andExpect(jsonPath("$.comparison.salesAmount.amount").value(-15501))
                .andExpect(jsonPath("$.comparison.salesAmount.rate").value(-88.6))          // −15501 ÷ 17500 × 100 = −88.58
                .andExpect(jsonPath("$.comparison.orderCount.amount").value(-1))
                .andExpect(jsonPath("$.comparison.orderCount.rate").value(-50.0))
                .andExpect(jsonPath("$.comparison.averageOrderValue.amount").value(-6751))  // 1999 − 8750
                .andExpect(jsonPath("$.comparison.averageOrderValue.rate").value(-77.2));

        // 비교 쪽이 받은 날이지만 판매 0 → 증감액은 있고 증감률은 비교 불가, 객단가는 0건이라 null
        call(get(base + "/summary").param("from", "2026-11-03").param("to", "2026-11-03")
                .param("compareFrom", "2026-11-04").param("compareTo", "2026-11-04"))
                .andExpect(jsonPath("$.comparison.totals.salesAmount").value(0))
                .andExpect(jsonPath("$.comparison.totals.averageOrderValue").value(nullValue()))
                .andExpect(jsonPath("$.comparison.salesAmount.amount").value(1999))
                .andExpect(jsonPath("$.comparison.salesAmount.rate").value(nullValue()))
                .andExpect(jsonPath("$.comparison.averageOrderValue.amount").value(nullValue()));

        // 비교 쪽을 받지 못했으면 합계 · 증감 모두 null
        call(get(base + "/summary").param("from", "2026-11-03").param("to", "2026-11-03")
                .param("compareFrom", "2026-11-06").param("compareTo", "2026-11-06"))
                .andExpect(jsonPath("$.comparison.totals.salesAmount").value(nullValue()))
                .andExpect(jsonPath("$.comparison.salesAmount.amount").value(nullValue()))
                .andExpect(jsonPath("$.comparison.salesAmount.rate").value(nullValue()));
    }

    @Test
    void 추이는_시간대_주_월로_묶을_수_있다() throws Exception {
        call(get(base + "/summary").param("from", "2026-11-02").param("to", "2026-11-03").param("groupBy", "HOUR"))
                .andExpect(jsonPath("$.trend", hasSize(24)))
                .andExpect(jsonPath("$.trend[0].hour").value(0))
                .andExpect(jsonPath("$.trend[0].salesAmount").value(0))
                .andExpect(jsonPath("$.trend[9].salesAmount").value(8500))      // A
                .andExpect(jsonPath("$.trend[13].salesAmount").value(9000))     // C (B 는 전부 취소)
                .andExpect(jsonPath("$.trend[13].orderCount").value(1))
                .andExpect(jsonPath("$.trend[23].salesAmount").value(1999))     // D: 한국 시간 23시
                .andExpect(jsonPath("$.trend[23].start").value(nullValue()));

        // 11-01 은 일요일 → 그 주(10-26 시작)는 받지 못한 날뿐이라 null. 11-09 주는 판매가 들어온 11-09 만
        call(get(base + "/summary").param("from", "2026-11-01").param("to", "2026-11-10").param("groupBy", "WEEK"))
                .andExpect(jsonPath("$.trend[*].start").value(contains("2026-10-26", "2026-11-02", "2026-11-09")))
                .andExpect(jsonPath("$.trend[0].salesAmount").value(nullValue()))
                .andExpect(jsonPath("$.trend[1].salesAmount").value(19499))
                .andExpect(jsonPath("$.trend[1].orderCount").value(3))
                .andExpect(jsonPath("$.trend[2].salesAmount").value(6000));

        call(get(base + "/summary").param("from", "2026-11-01").param("to", "2026-11-30").param("groupBy", "MONTH"))
                .andExpect(jsonPath("$.trend", hasSize(1)))
                .andExpect(jsonPath("$.trend[0].start").value("2026-11-01"))
                .andExpect(jsonPath("$.trend[0].salesAmount").value(25499))     // 19499.33… + 6000
                .andExpect(jsonPath("$.trend[0].orderCount").value(4));
    }

    // ---- 캘린더 · 하루 상세 ----

    @Test
    void 캘린더는_한_달_모든_날짜와_월_누적_받지_못한_날은_null() throws Exception {
        call(get(base + "/calendar").param("month", "2026-11"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.month").value("2026-11"))
                .andExpect(jsonPath("$.days", hasSize(30)))
                .andExpect(jsonPath("$.salesAmount").value(25499))
                .andExpect(jsonPath("$.orderCount").value(4))
                .andExpect(jsonPath("$.days[0].salesAmount").value(nullValue()))
                .andExpect(jsonPath("$.days[0].cumulativeSalesAmount").value(nullValue()))
                .andExpect(jsonPath("$.days[1].cumulativeSalesAmount").value(17500))
                .andExpect(jsonPath("$.days[2].cumulativeSalesAmount").value(19499))
                .andExpect(jsonPath("$.days[3].salesAmount").value(0))
                .andExpect(jsonPath("$.days[3].cumulativeSalesAmount").value(19499))
                .andExpect(jsonPath("$.days[4].salesAmount").value(nullValue()))
                .andExpect(jsonPath("$.days[8].date").value("2026-11-09"))
                .andExpect(jsonPath("$.days[8].salesAmount").value(6000))
                .andExpect(jsonPath("$.days[8].cumulativeSalesAmount").value(25499));
    }

    @Test
    void 하루_상세는_전일과_지난주_같은_요일_대비() throws Exception {
        call(get(base + "/days/2026-11-09"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.salesAmount").value(6000))
                .andExpect(jsonPath("$.totals.averageOrderValue").value(6000))
                .andExpect(jsonPath("$.previousDay.from").value("2026-11-08"))
                .andExpect(jsonPath("$.previousDay.salesAmount.amount").value(nullValue()))   // 11-08 은 받지 못한 날
                .andExpect(jsonPath("$.sameWeekdayLastWeek.from").value("2026-11-02"))
                .andExpect(jsonPath("$.sameWeekdayLastWeek.salesAmount.amount").value(-11500))
                .andExpect(jsonPath("$.sameWeekdayLastWeek.salesAmount.rate").value(-65.7))
                .andExpect(jsonPath("$.sameWeekdayLastWeek.orderCount.rate").value(-50.0))
                .andExpect(jsonPath("$.hours", hasSize(24)))
                .andExpect(jsonPath("$.hours[12].salesAmount").value(6000));
    }

    @Test
    void 판매도_POS_연동도_없는_매장은_모두_null() throws Exception {
        Long emptyStore = newStore(memberId, 3);
        call(get("/api/stores/" + emptyStore + "/sales/summary").param("from", "2026-11-01").param("to", "2026-11-02"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.salesAmount").value(nullValue()))
                .andExpect(jsonPath("$.totals.orderCount").value(nullValue()))
                .andExpect(jsonPath("$.receivedFrom").value(nullValue()))
                .andExpect(jsonPath("$.connections", hasSize(0)))
                .andExpect(jsonPath("$.trend[*].salesAmount").value(contains(nullValue(), nullValue())));
    }

    // ---- 권한 · 입력 ----

    @Test
    void 남의_매장은_403_잘못된_입력은_400() throws Exception {
        Long intruder = newMember();
        mockMvc.perform(get(base + "/summary").param("from", "2026-11-01").param("to", "2026-11-02").with(asMember(intruder)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))                                                               // { code, message } (#167)
                .andExpect(jsonPath("$.message").isNotEmpty());
        mockMvc.perform(get(base + "/calendar").param("month", "2026-11").with(asMember(intruder))).andExpect(status().isForbidden());
        mockMvc.perform(get(base + "/days/2026-11-02").with(asMember(intruder))).andExpect(status().isForbidden());

        call(get(base + "/summary").param("from", "2026-11-05").param("to", "2026-11-01")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").isNotEmpty());
        call(get(base + "/summary").param("from", "2025-01-01").param("to", "2026-01-02")).andExpect(status().isBadRequest());   // 367일
        call(get(base + "/summary").param("from", "2025-01-01").param("to", "2025-12-31")).andExpect(status().isOk());          // 365일
        call(get(base + "/summary").param("from", "2026-11-01").param("to", "2026-11-02").param("compareFrom", "2026-10-01"))
                .andExpect(status().isBadRequest());                                                                             // 비교 끝 없음
        call(get(base + "/summary").param("from", "2026-11-01").param("to", "2026-11-02").param("groupBy", "YEAR"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("묶음 단위(groupBy)는 HOUR · DAY · WEEK · MONTH 중 하나예요"));
        call(get(base + "/calendar").param("month", "2026-13")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("월(month)을 YYYY-MM 형식으로 넣어 주세요"));
        call(get(base + "/days/2026-11-31")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("날짜를 YYYY-MM-DD 형식으로 넣어 주세요"));
    }

    // ---- 도우미 ----

    private record Line(int unitPrice, int quantity, int canceled, int discount) {
        BigDecimal amount() {
            return BigDecimal.valueOf((long) unitPrice * quantity - discount);
        }
    }

    private static Line line(int unitPrice, int quantity, int canceled, int discount) {
        return new Line(unitPrice, quantity, canceled, discount);
    }

    /** 주문 1건과 줄들. 영업일은 주문 시각의 한국 날짜 */
    @Test
    void 결제_수단은_분할_승인과_취소_기록을_별도로_집계하고_판매줄_수로_증식하지_않는다() throws Exception {
        payment("A", "CARD", "6000", "APPROVED");
        payment("A", "CASH", "7000", "APPROVED");
        payment("B", "CARD", "5000", "CANCELED");
        call(get(base + "/days/2026-11-02"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.salesAmount").value(17500))
                .andExpect(jsonPath("$.payments.available").value(true))
                .andExpect(jsonPath("$.payments.basis").value("STORED_POS_PAYMENT_RECORDS"))
                .andExpect(jsonPath("$.payments.methods", hasSize(2)))
                .andExpect(jsonPath("$.payments.methods[0].method").value("CARD"))
                .andExpect(jsonPath("$.payments.methods[0].approvedAmount").value(6000))
                .andExpect(jsonPath("$.payments.methods[0].canceledAmount").value(5000))
                .andExpect(jsonPath("$.payments.methods[0].approvedCount").value(1))
                .andExpect(jsonPath("$.payments.methods[0].canceledCount").value(1))
                .andExpect(jsonPath("$.payments.methods[1].method").value("CASH"))
                .andExpect(jsonPath("$.payments.methods[1].approvedAmount").value(7000));
    }

    @Test
    void 결제_기록_미수신과_수신된_0원을_구분하고_다른_매장_결제는_섞이지_않는다() throws Exception {
        call(get(base + "/days/2026-11-02"))
                .andExpect(jsonPath("$.payments.available").value(false))
                .andExpect(jsonPath("$.payments.methods", hasSize(0)));
        payment("C", "EASY_PAY", "0", "APPROVED");
        jdbc.update("""
                INSERT INTO sales_payment (store_id,sales_order_id,external_payment_id,method,amount,approved_at,status)
                SELECT store_id,sales_order_id,'OTHER-STORE-PAYMENT','CARD',99999,ordered_at,'APPROVED'
                FROM sales_order WHERE external_order_id='X'
                """);
        call(get(base + "/days/2026-11-02"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payments.methods", hasSize(1)))
                .andExpect(jsonPath("$.payments.methods[0].method").value("EASY_PAY"))
                .andExpect(jsonPath("$.payments.methods[0].approvedAmount").value(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-12-04T00:00:00+09:00", "2027-01-01T10:20:30.123456+09:00", "2026-12-04T23:59:59.999998+09:00"})
    void 홈은_전주_같은시각까지_비교하고_일반_매출은_전주_하루전체를_유지한다(String at) {
        var cutoff = OffsetDateTime.parse(at);
        var previous = cutoff.minusWeeks(1);
        var day = cutoff.toLocalDate();
        syncedAt(posId, at);
        order(storeId, posId, "HOME_NOW", cutoff.toString(), null, line(20000, 1, 0, 0));
        order(storeId, posId, "HOME_FUTURE", cutoff.plusNanos(1000).toString(), null, line(90000, 1, 0, 0));
        order(storeId, posId, "PREVIOUS_EXACT", previous.toString(), null, line(10000, 1, 0, 0));
        order(storeId, posId, "PREVIOUS_LATER", previous.plusNanos(1000).toString(), null, line(90000, 1, 0, 0));
        var sales = serviceAt(at);
        for (int i = 0; i < 2; i++) {
            var home = sales.getHomeSummary(memberId, storeId, cutoff.toInstant());
            assertEquals(new BigDecimal("20000"), home.totals().salesAmount());
            assertEquals(new BigDecimal("10000"), home.comparison().totals().salesAmount());
            assertEquals(new BigDecimal("100.0"), home.comparison().salesAmount().rate());
            assertEquals(previous.toLocalDate(), home.comparison().from());
        }
        var fullDay = sales.getSummary(memberId, storeId, day, day, com.nansogong.dto.SalesGroupBy.DAY,
                previous.toLocalDate(), previous.toLocalDate());
        assertEquals(new BigDecimal("100000"), fullDay.comparison().totals().salesAmount());
        assertEquals(new BigDecimal("-80.0"), fullDay.comparison().salesAmount().rate());
        var forbidden = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> sales.getHomeSummary(newMember(), storeId, cutoff.toInstant()));
        assertEquals(org.springframework.http.HttpStatus.FORBIDDEN, forbidden.getStatusCode());
    }

    @Test
    void 홈_전주_주문마감과_현재까지_확인된_취소의_기준은_구분한다() {
        var at = "2026-12-04T13:00:00+09:00";
        syncedAt(posId, at);
        order(storeId, posId, "HOME_TODAY", "2026-12-04T10:00:00+09:00", null, line(20000, 1, 0, 0));
        order(storeId, posId, "PREVIOUS_CANCELED", "2026-11-27T12:00:00+09:00", "2026-11-27T14:00:00+09:00", line(10000, 1, 1, 0));
        order(storeId, posId, "PREVIOUS_CANCEL_FUTURE", "2026-11-27T12:30:00+09:00", "2026-12-04T14:00:00+09:00", line(5000, 1, 1, 0));
        var home = serviceAt(at).getHomeSummary(memberId, storeId, OffsetDateTime.parse(at).toInstant());
        assertEquals(new BigDecimal("5000"), home.comparison().totals().salesAmount());
        assertEquals(new BigDecimal("300.0"), home.comparison().salesAmount().rate());
        syncedAt(posId, "2026-12-04T15:00:00+09:00");
        var later = serviceAt("2026-12-04T15:00:00+09:00").getHomeSummary(memberId, storeId,
                OffsetDateTime.parse("2026-12-04T15:00:00+09:00").toInstant());
        assertEquals(BigDecimal.ZERO, later.comparison().totals().salesAmount());
        assertNull(later.comparison().salesAmount().rate());
    }

    @Test
    void 홈_같은시각_매출은_미수신과_수신된_0원을_구분한다() {
        var cutoff = OffsetDateTime.parse("2026-12-04T10:00:00+09:00");
        order(storeId, posId, "HOME_BEFORE", cutoff.toString(), null, line(20000, 1, 0, 0));
        order(storeId, posId, "PREVIOUS_AFTER", "2026-11-27T11:00:00+09:00", null, line(90000, 1, 0, 0));
        syncedAt(posId, null);
        var missing = serviceAt(cutoff.toString()).getHomeSummary(memberId, storeId, cutoff.toInstant());
        assertEquals(new BigDecimal("20000"), missing.totals().salesAmount());
        assertNull(missing.comparison());
        syncedAt(posId, cutoff.toString());
        var zero = serviceAt(cutoff.toString()).getHomeSummary(memberId, storeId, cutoff.toInstant());
        assertEquals(BigDecimal.ZERO, zero.comparison().totals().salesAmount());
        assertNull(zero.comparison().salesAmount().rate());
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-12-04T10:00:00+09:00", "2026-12-04T13:00:00+09:00", "2026-12-05T10:00:00+09:00"})
    void 홈은_여러POS중_이른_동기화와_조회시각을_넘지_않게_비교한다(String synced) {
        var asOf = OffsetDateTime.parse("2026-12-04T13:00:00+09:00");
        syncedAt(posId, "2026-12-05T15:00:00+09:00");
        newPos(storeId, "CONNECTED", synced);
        var cutoff = OffsetDateTime.parse(synced).isBefore(asOf) ? OffsetDateTime.parse(synced) : asOf;
        var previous = cutoff.minusWeeks(1);
        order(storeId, posId, "HOME_EXACT", cutoff.toString(), null, line(20000, 1, 0, 0));
        order(storeId, posId, "HOME_AFTER", cutoff.plusNanos(1000).toString(), null, line(90000, 1, 0, 0));
        order(storeId, posId, "PREVIOUS_EXACT", previous.toString(), null, line(10000, 1, 0, 0));
        order(storeId, posId, "PREVIOUS_AFTER", previous.plusNanos(1000).toString(), null, line(90000, 1, 0, 0));
        // 주문 마감 뒤지만 조회 전에 확인된 취소는 원 영업일에 반영한다.
        order(storeId, posId, "PREVIOUS_CANCELED", previous.minusMinutes(1).toString(),
                asOf.minusMinutes(1).toString(), line(5000, 1, 1, 0));
        var home = serviceAt(asOf.toString()).getHomeSummary(memberId, storeId, asOf.toInstant());
        assertEquals(new BigDecimal("20000"), home.totals().salesAmount());
        assertEquals(new BigDecimal("10000"), home.comparison().totals().salesAmount());
        assertEquals(new BigDecimal("100.0"), home.comparison().salesAmount().rate());
        assertEquals(OffsetDateTime.parse(synced).toInstant(), home.syncedUntil());
        assertEquals(new BigDecimal("20000"), home.trend().getFirst().salesAmount());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"2026-12-03T23:59:59+09:00"})
    void 홈은_POS하나라도_오늘_동기화가_없으면_매출을_보존하고_비교하지_않는다(String synced) {
        var asOf = OffsetDateTime.parse("2026-12-04T13:00:00+09:00");
        syncedAt(posId, asOf.toString());
        newPos(storeId, "CONNECTED", synced);
        order(storeId, posId, "HOME_TODAY", "2026-12-04T10:00:00+09:00", null, line(20000, 1, 0, 0));
        order(storeId, posId, "PREVIOUS", "2026-11-27T10:00:00+09:00", null, line(10000, 1, 0, 0));
        var home = serviceAt(asOf.toString()).getHomeSummary(memberId, storeId, asOf.toInstant());
        assertEquals(new BigDecimal("20000"), home.totals().salesAmount());
        assertEquals(new BigDecimal("20000"), home.trend().getFirst().salesAmount());
        assertNull(home.comparison());
    }

    @ParameterizedTest
    @ValueSource(strings = {"00:00:00", "08:00:00", "12:00:00", "23:59:59"})
    void 자정_주문은_조회시각과_무관하게_오늘매출과_당월수신일수에_포함된다(String time) {
        var day = LocalDate.of(2026, 12, 4);
        var previousWeek = day.minusWeeks(1);
        order(storeId, posId, "LAST_WEEK", previousWeek.atStartOfDay(KST).toOffsetDateTime().toString(),
                null, line(5000, 1, 0, 0));
        for (int date = 1; date <= day.getDayOfMonth(); date++) {
            order(storeId, posId, "MONTH_" + date,
                    day.withDayOfMonth(date).atStartOfDay(KST).toOffsetDateTime().toString(),
                    null, line(10000, 1, 0, 0));
        }
        order(storeId, posId, "NEXT_DAY", day.plusDays(1).atStartOfDay(KST).toOffsetDateTime().toString(),
                null, line(99999, 1, 0, 0));
        var sales = serviceAt(day + "T" + time + "+09:00");

        var home = sales.getSummary(memberId, storeId, day, day, com.nansogong.dto.SalesGroupBy.DAY,
                previousWeek, previousWeek);
        assertEquals(new BigDecimal("10000"), home.totals().salesAmount());
        assertEquals(new BigDecimal("5000"), home.comparison().totals().salesAmount());
        assertEquals(new BigDecimal("100.0"), home.comparison().salesAmount().rate());

        var month = sales.getSummary(memberId, storeId, day.withDayOfMonth(1), day,
                com.nansogong.dto.SalesGroupBy.DAY, null, null);
        assertEquals(4L, month.trend().stream().filter(bucket -> bucket.salesAmount() != null).count());
        assertEquals(new BigDecimal("40000"), month.totals().salesAmount());

        var includingTomorrow = sales.getSummary(memberId, storeId, day, day.plusDays(1),
                com.nansogong.dto.SalesGroupBy.DAY, null, null);
        assertEquals(new BigDecimal("10000"), includingTomorrow.totals().salesAmount());
        assertNull(includingTomorrow.trend().getLast().salesAmount());
    }

    @Test
    void 조회시각_13시와15시에_매출결제객단가건수환불유형을_같은기준으로집계한다() {
        var day = LocalDate.of(2026, 12, 4);
        order(storeId, posId, "MORNING", "2026-12-04T10:00:00+09:00", null, line(10000, 1, 0, 0));
        order(storeId, posId, "AFTERNOON", "2026-12-04T14:00:00+09:00", null, line(20000, 1, 0, 0));
        order(storeId, posId, "LATE_CANCEL", "2026-12-04T12:00:00+09:00", "2026-12-04T14:30:00+09:00", line(3000, 1, 1, 0));
        order(storeId, posId, "REFUND", "2026-12-04T11:00:00+09:00", "2026-12-04T11:10:00+09:00", line(2000, 1, 1, 0));
        order(storeId, posId, "TOMORROW", "2026-12-05T10:00:00+09:00", null, line(50000, 1, 0, 0));
        payment("MORNING", "CARD", "10000", "APPROVED");
        payment("AFTERNOON", "CARD", "20000", "APPROVED");
        payment("LATE_CANCEL", "CARD", "3000", "CANCELED");
        payment("REFUND", "CARD", "2000", "CANCELED");
        payment("TOMORROW", "CARD", "50000", "APPROVED");
        jdbc.update("UPDATE sales_payment p SET canceled_at=o.canceled_at FROM sales_order o WHERE p.sales_order_id=o.sales_order_id AND p.store_id=? AND p.status='CANCELED'", storeId);
        jdbc.update("UPDATE sales_order SET order_type=CASE external_order_id WHEN 'MORNING' THEN 'TAKEOUT' WHEN 'AFTERNOON' THEN 'DELIVERY' ELSE 'DINE_IN' END WHERE store_id=? AND business_date>=?", storeId, Date.valueOf(day));
        var at13 = overviewAt(day, "2026-12-04T13:00:00+09:00");
        assertEquals(new BigDecimal("13000"), at13.totals().salesAmount());
        assertEquals(2L, at13.totals().orderCount());
        assertEquals(new BigDecimal("6500"), at13.totals().averageOrderValue());
        assertEquals(new BigDecimal("13000"), at13.payments().totals().paymentAmount());
        assertEquals(new BigDecimal("2000"), at13.payments().totals().refundAmount());
        assertEquals(1, at13.overview().orderTypes().stream().filter(t -> t.type().equals("DINE_IN")).findFirst().orElseThrow().orderCount());
        assertEquals(new BigDecimal("0"), at13.trend().get(14).salesAmount());
        var detail13 = serviceAt("2026-12-04T13:00:00+09:00").getDay(memberId, storeId, day);
        assertEquals(at13.totals(), detail13.totals());
        assertEquals(new BigDecimal("13000.00"), detail13.payments().methods().getFirst().approvedAmount());
        assertEquals(new BigDecimal("2000.00"), detail13.payments().methods().getFirst().canceledAmount());
        assertEquals(2L, detail13.payments().methods().getFirst().approvedCount());
        assertEquals(1L, detail13.payments().methods().getFirst().canceledCount());
        assertEquals(new BigDecimal("0"), detail13.hours().get(14).salesAmount());
        var at15 = overviewAt(day, "2026-12-04T15:00:00+09:00");
        assertEquals(new BigDecimal("30000"), at15.totals().salesAmount());
        assertEquals(2L, at15.totals().orderCount());
        assertEquals(new BigDecimal("15000"), at15.totals().averageOrderValue());
        assertEquals(new BigDecimal("30000"), at15.payments().totals().paymentAmount());
        assertEquals(new BigDecimal("5000"), at15.payments().totals().refundAmount());
        assertEquals(0, at15.overview().orderTypes().stream().filter(t -> t.type().equals("DINE_IN")).findFirst().orElseThrow().orderCount());
        assertEquals(1, at15.overview().orderTypes().stream().filter(t -> t.type().equals("DELIVERY")).findFirst().orElseThrow().orderCount());
        assertEquals(new BigDecimal("20000"), at15.trend().get(14).salesAmount());
        var detail15 = serviceAt("2026-12-04T15:00:00+09:00").getDay(memberId, storeId, day);
        assertEquals(at15.totals(), detail15.totals());
        assertEquals(new BigDecimal("30000.00"), detail15.payments().methods().getFirst().approvedAmount());
        assertEquals(new BigDecimal("5000.00"), detail15.payments().methods().getFirst().canceledAmount());
        assertEquals(2L, detail15.payments().methods().getFirst().canceledCount());
    }

    @Test
    void 주문이있어도_미래승인결제를_현재결제금액으로채우지않는다() {
        var day = LocalDate.of(2026, 12, 4);
        order(storeId, posId, "PAY_LATER", "2026-12-04T12:00:00+09:00", null, line(5000, 1, 0, 0));
        payment("PAY_LATER", "CARD", "5000", "APPROVED");
        jdbc.update("UPDATE sales_payment SET approved_at=? WHERE store_id=? AND external_payment_id='PAY_LATER-CARD'", Timestamp.from(OffsetDateTime.parse("2026-12-04T14:00:00+09:00").toInstant()), storeId);
        assertNull(overviewAt(day, "2026-12-04T13:00:00+09:00").payments().totals().paymentAmount());
        assertEquals(false, serviceAt("2026-12-04T13:00:00+09:00").getDay(memberId, storeId, day).payments().available());
        assertEquals(new BigDecimal("5000"), overviewAt(day, "2026-12-04T15:00:00+09:00").payments().totals().paymentAmount());
        assertEquals(new BigDecimal("5000.00"), serviceAt("2026-12-04T15:00:00+09:00").getDay(memberId, storeId, day)
                .payments().methods().getFirst().approvedAmount());
    }

    @Test
    void 미래환불은_발생전_결제검증상태를_미확인으로_바꾸지않는다() {
        var day = LocalDate.of(2026, 12, 4);
        order(storeId, posId, "FUTURE_REFUND", "2026-12-04T12:00:00+09:00", "2026-12-04T14:00:00+09:00", line(5000, 1, 0, 0));
        payment("FUTURE_REFUND", "CARD", "5000", "APPROVED");
        for (String state : new String[]{"PARTIALLY_REFUNDED", "REFUNDED"}) {
            jdbc.update("UPDATE sales_order SET status=? WHERE store_id=? AND external_order_id='FUTURE_REFUND'", state, storeId);
            var before = overviewAt(day, "2026-12-04T13:00:00+09:00").payments().totals();
            assertEquals(com.nansogong.dto.SalesPaymentSummaryResponse.Status.RECEIVED, before.status());
            assertEquals(new BigDecimal("5000"), before.paymentAmount());
            assertEquals(com.nansogong.dto.SalesPaymentSummaryResponse.Status.UNVERIFIED,
                    overviewAt(day, "2026-12-04T14:00:00+09:00").payments().totals().status());
        }
    }

    private com.nansogong.dto.SalesSummaryResponse overviewAt(LocalDate day, String at) {
        return serviceAt(at).getOverview(memberId, storeId, day, day.plusDays(1), com.nansogong.dto.SalesGroupBy.HOUR, null, null);
    }

    private com.nansogong.service.SalesSummaryService serviceAt(String at) {
        return new com.nansogong.service.SalesSummaryService(stores, integrations, orders,
                Clock.fixed(OffsetDateTime.parse(at).toInstant(), KST));
    }

    private void syncedAt(Long integrationId, String at) {
        jdbc.update("UPDATE integration SET last_synced_at=? WHERE integration_id=?",
                at == null ? null : Timestamp.from(OffsetDateTime.parse(at).toInstant()), integrationId);
        // SQL로 바꾼 동기화 시각을 다음 조회에서 다시 읽는다.
        entityManager.clear();
    }

    private void payment(String order, String method, String amount, String status) {
        jdbc.update("""
                INSERT INTO sales_payment (store_id,sales_order_id,external_payment_id,method,amount,approved_at,status,canceled_at)
                SELECT store_id,sales_order_id,?, ?, ?,ordered_at,?,CASE WHEN ? = 'CANCELED' THEN canceled_at END
                FROM sales_order WHERE store_id=? AND external_order_id=?
                """, order + "-" + method, method, new BigDecimal(amount), status, status, storeId, order);
    }

    private void order(Long store, Long integrationId, String externalId, String orderedAt, String canceledAt, Line... lines) {
        OffsetDateTime ordered = OffsetDateTime.parse(orderedAt);
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal discount = BigDecimal.ZERO;
        for (Line l : lines) {
            total = total.add(l.amount());
            discount = discount.add(BigDecimal.valueOf(l.discount()));
        }
        Long orderId = jdbc.queryForObject("""
                INSERT INTO sales_order (store_id, integration_id, external_order_id, ordered_at, business_date, total_amount,
                                         discount_amount, status, canceled_at, received_at, raw_payload)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '{}'::jsonb) RETURNING sales_order_id
                """, Long.class, store, integrationId, externalId, Timestamp.from(ordered.toInstant()),
                Date.valueOf(ordered.atZoneSameInstant(KST).toLocalDate()), total, discount,
                canceledAt == null ? "COMPLETED" : "CANCELED",
                canceledAt == null ? null : Timestamp.from(OffsetDateTime.parse(canceledAt).toInstant()),
                Timestamp.from(ordered.toInstant()));
        for (int i = 0; i < lines.length; i++) {
            Line l = lines[i];
            jdbc.update("""
                    INSERT INTO sales_order_item (store_id, sales_order_id, line_no, pos_menu_code, menu_name, quantity, canceled_quantity,
                                                  unit_price, discount_amount, amount)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, store, orderId, i + 1, "M" + l.unitPrice(), "메뉴" + l.unitPrice(), l.quantity(), l.canceled(),
                    BigDecimal.valueOf(l.unitPrice()), BigDecimal.valueOf(l.discount()), l.amount());
        }
    }

    private Long newPos(Long store, String status, String lastSyncedAt) {
        return jdbc.queryForObject("""
                INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at, last_synced_at)
                VALUES (?, 'TOSS_PLACE', ?, ?, 'test/ref', ?, ?) RETURNING integration_id
                """, Long.class, store, status, "TP-" + UUID.randomUUID(),
                Timestamp.from(OffsetDateTime.parse("2026-01-01T00:00:00+09:00").toInstant()),
                lastSyncedAt == null ? null : Timestamp.from(OffsetDateTime.parse(lastSyncedAt).toInstant()));
    }

    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(asMember(memberId)));
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor asMember(Long id) {
        return jwt().jwt(j -> j.subject(String.valueOf(id)));
    }

    private Long newMember() {
        return memberRepository.save(
                Member.create("s" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }

    private Long newStore(Long ownerId, int seq) {
        return storeRepository.save(Store.create(ownerId, "%09d%d".formatted(ownerId, seq), "매출카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }
}
