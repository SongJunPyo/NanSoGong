package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.BankTransactionRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 실제 DB에서 조회 도중 포함 계좌를 교체한다. 두 요청의 커밋을 분리하기 위해 테스트 트랜잭션을 쓰지 않는다. */
@SpringBootTest
@Import(TestcontainersConfig.class)
class SalesCashflowAccountSnapshotTest {
    private static final String READER = "cashflow-account-reader";

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean BankTransactionRepository transactions;

    @Test
    void 조회_중_계좌를_교체해도_최초_거래일과_일별_합계는_같은_시점이다() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        Long memberId = members.saveAndFlush(Member.create("s" + UUID.randomUUID().toString().substring(0, 20),
                "hash", "테스트", "010-0000-0000")).getId();
        Long storeId = stores.saveAndFlush(Store.create(memberId, "%09d3".formatted(memberId),
                "입출금카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
        Long integrationId = jdbc.queryForObject("""
                INSERT INTO integration(store_id,provider,status,external_store_id,auth_ref,connected_at,last_synced_at)
                VALUES (?,'OPEN_BANKING','CONNECTED',?,'test/ref',now(),'2026-11-05T12:00:00+09:00') RETURNING integration_id
                """, Long.class, storeId, UUID.randomUUID().toString());
        Long original = account(storeId, integrationId, true, "2026-11-01T10:00:00+09:00", 100);
        Long replacement = account(storeId, integrationId, false, "2026-11-03T10:00:00+09:00", 200);
        String url = "/api/stores/" + storeId + "/sales/";

        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        Answer<?> real = mockingDetails(transactions).getMockCreationSettings().getDefaultAnswer();
        doAnswer(call -> {
            Object firstDate = real.answer(call); // 실제 최초 거래일을 읽은 직후, 합계 조회 전에 멈춘다
            if (READER.equals(Thread.currentThread().getName())) {
                paused.countDown();
                assertThat(resume.await(20, TimeUnit.SECONDS)).isTrue();
            }
            return firstDate;
        }).when(transactions).findFirstKoreanDate(storeId);

        try (var pool = Executors.newSingleThreadExecutor(r -> new Thread(r, READER))) {
            var read = pool.submit(() -> mvc.perform(query(url, memberId)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.receivedFrom").value("2026-11-01"))
                    .andExpect(jsonPath("$.inAmount").value(100))
                    .andExpect(jsonPath("$.days[0].inAmount").value(100))
                    .andExpect(jsonPath("$.days[2].inAmount").value(0)));
            try {
                assertThat(paused.await(20, TimeUnit.SECONDS)).isTrue();
                mvc.perform(change(url, memberId, original, false)).andExpect(status().isOk());
                mvc.perform(change(url, memberId, replacement, true)).andExpect(status().isOk());
            } finally {
                resume.countDown(); // 설정 요청이 실패해도 읽기 스레드를 기다리게 하지 않는다
            }
            read.get(20, TimeUnit.SECONDS);
        }

        // 다음 요청부터는 바뀐 계좌의 최초 거래일과 금액을 함께 본다
        mvc.perform(query(url, memberId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.receivedFrom").value("2026-11-03"))
                .andExpect(jsonPath("$.inAmount").value(200))
                .andExpect(jsonPath("$.days[0].inAmount").value(nullValue()))
                .andExpect(jsonPath("$.days[2].inAmount").value(200));
    }

    private Long account(Long storeId, Long integrationId, boolean included, String date, int amount) {
        Long id = jdbc.queryForObject("""
                INSERT INTO bank_account(store_id,integration_id,institution_name,account_mask,account_ref,is_included,status,connected_at)
                VALUES (?,?,'난소공은행','100-***-0001',?,?,'CONNECTED',now()) RETURNING bank_account_id
                """, Long.class, storeId, integrationId, UUID.randomUUID().toString(), included);
        jdbc.update("""
                INSERT INTO bank_transaction(store_id,bank_account_id,external_txn_id,txn_at,txn_time_precision,direction,amount,category,received_at)
                VALUES (?,?,?,?::timestamptz,'TIME','IN',?,'OTHER',now())
                """, storeId, id, UUID.randomUUID().toString(), date, amount);
        return id;
    }

    private MockHttpServletRequestBuilder query(String url, Long owner) {
        return get(url + "cashflow").param("from", "2026-11-01").param("to", "2026-11-05")
                .with(jwt().jwt(j -> j.subject(owner.toString())));
    }

    private MockHttpServletRequestBuilder change(String url, Long owner, Long account, boolean included) {
        return patch(url + "bank-accounts/" + account).contentType(MediaType.APPLICATION_JSON)
                .content("{\"included\":" + included + "}").with(jwt().jwt(j -> j.subject(owner.toString())));
    }
}
