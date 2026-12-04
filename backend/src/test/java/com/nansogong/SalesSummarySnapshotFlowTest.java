package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.SalesOrderRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 실제 조회 중 다른 트랜잭션에서 POS 판매·결제를 커밋한다. 테스트 트랜잭션 없이 서비스의 격리 수준을 검증한다. */
@SpringBootTest
@Import(TestcontainersConfig.class)
class SalesSummarySnapshotFlowTest {
    private static final String READER = "sales-snapshot-reader";
    private static final LocalDate DAY = LocalDate.of(2026, 11, 2);
    @Autowired WebApplicationContext context;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoSpyBean SalesOrderRepository orders;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void 현황과_하루상세는_조회중_수집된_POS를_다음요청부터_함께반영한다(boolean detail) throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        Long owner = members.saveAndFlush(Member.create("s" + UUID.randomUUID().toString().substring(0, 20),
                "hash", "테스트", "010-0000-0000")).getId();
        Long store = stores.saveAndFlush(Store.create(owner, "%09d1".formatted(owner),
                "매출카페", "테스트", DAY)).getId();
        Long pos = jdbc.queryForObject("""
                INSERT INTO integration(store_id,provider,status,external_store_id,auth_ref,connected_at)
                VALUES (?,'TOSS_PLACE','CONNECTED',?,'test/ref',now()) RETURNING integration_id
                """, Long.class, store, UUID.randomUUID().toString());
        save(store, pos, 100);
        var request = get("/api/stores/" + store + "/sales/" + (detail ? "days/" + DAY : "summary"))
                .param("from", DAY.toString()).param("to", DAY.toString()).with(jwt().jwt(j -> j.subject(owner.toString())));
        String paymentPath = detail ? "$.payments.methods[0].approvedAmount" : "$.payments.totals.paymentAmount";
        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        Answer<?> real = mockingDetails(orders).getMockCreationSettings().getDefaultAnswer();
        doAnswer(call -> {
            Object daily = real.answer(call);
            if (READER.equals(Thread.currentThread().getName())) {
                paused.countDown();
                assertThat(resume.await(20, TimeUnit.SECONDS)).isTrue();
            }
            return daily;
        }).when(orders).sumByBusinessDate(eq(store), eq(DAY), eq(DAY), any());

        try (var pool = Executors.newSingleThreadExecutor(r -> new Thread(r, READER))) {
            var read = pool.submit(() -> mvc.perform(request).andExpect(status().isOk())
                    .andExpect(jsonPath("$.totals.salesAmount").value(100))
                    .andExpect(jsonPath("$.totals.orderCount").value(1))
                    .andExpect(jsonPath(paymentPath).value(100)));
            try {
                assertThat(paused.await(20, TimeUnit.SECONDS)).isTrue();
                save(store, pos, 200);
            } finally {
                resume.countDown();
            }
            read.get(20, TimeUnit.SECONDS);
        }
        mvc.perform(request).andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.salesAmount").value(300))
                .andExpect(jsonPath("$.totals.orderCount").value(2))
                .andExpect(jsonPath(paymentPath).value(300));
    }

    private void save(Long store, Long pos, int amount) {
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            Long order = jdbc.queryForObject("""
                    INSERT INTO sales_order(store_id,integration_id,external_order_id,ordered_at,business_date,total_amount,status,received_at,raw_payload)
                    VALUES (?,?,?,'2026-11-02T10:00:00+09:00','2026-11-02',?,'COMPLETED',now(),'{}') RETURNING sales_order_id
                    """, Long.class, store, pos, UUID.randomUUID().toString(), amount);
            jdbc.update("""
                    INSERT INTO sales_order_item(store_id,sales_order_id,line_no,pos_menu_code,menu_name,quantity,unit_price,amount)
                    VALUES (?,?,1,'M1','테스트 메뉴',1,?,?)
                    """, store, order, amount, amount);
            jdbc.update("""
                    INSERT INTO sales_payment(store_id,sales_order_id,external_payment_id,method,amount,approved_at,status)
                    VALUES (?,?,?,'CARD',?,'2026-11-02T10:00:00+09:00','APPROVED')
                    """, store, order, UUID.randomUUID().toString(), amount);
        });
    }
}
