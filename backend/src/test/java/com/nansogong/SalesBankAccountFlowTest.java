package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDate;
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 저장된 계좌 → 설정 저장 → 기존 입출금·비용 조회. 실제 은행 호출 없이 독립 DB에서 검증한다. */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class SalesBankAccountFlowTest {
    @Autowired WebApplicationContext context;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    MockMvc mvc;
    Long memberId, storeId, integrationId, mainId, excludedId, closedId;
    String url;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = member();
        storeId = store(memberId);
        url = "/api/stores/" + storeId + "/sales/bank-accounts";
        integrationId = jdbc.queryForObject("""
                INSERT INTO integration(store_id,provider,status,external_store_id,auth_ref,connected_at,last_synced_at)
                VALUES (?,'OPEN_BANKING','CONNECTED',?,'test/ref',now(),'2026-11-03T12:00:00+09:00') RETURNING integration_id
                """, Long.class, storeId, UUID.randomUUID().toString());
        mainId = account("정산 통장", true, "CONNECTED");
        excludedId = account("제외 통장", false, "ERROR");
        closedId = account("해지 통장", true, "CLOSED");
        transaction(mainId, "IN", 10000);
        transaction(excludedId, "IN", 90000);
        transaction(closedId, "IN", 5000);
        Long rent = transaction(mainId, "OUT", 1000);
        jdbc.update("""
                INSERT INTO expense(store_id,category,amount,period_start,period_end,source,bank_transaction_id,allocation,status)
                VALUES (?,'RENT',1000,'2026-11-01','2026-11-01','BANK',?,'ON_DATE','APPLIED')
                """, storeId, rent);
    }

    @Test
    void 가린_계좌와_포함_설정만_공개하고_인증참조와_잔액은_보내지_않는다() throws Exception {
        call(get(url)).andExpect(status().isOk()).andExpect(jsonPath("$.source").value("STORED_RECORDS"))
                .andExpect(jsonPath("$.accounts.content", hasSize(3)))
                .andExpect(jsonPath("$.accounts.content[0].accountId").value(mainId))
                .andExpect(jsonPath("$.accounts.content[0].accountMask").value("100-***-0001"))
                .andExpect(jsonPath("$.accounts.content[1].included").value(false))
                .andExpect(jsonPath("$.accounts.content[2].status").value("CLOSED"))
                .andExpect(jsonPath("$.accounts.content[0].accountRef").doesNotExist())
                .andExpect(jsonPath("$.accounts.content[0].balance").doesNotExist())
                .andExpect(jsonPath("$.connections[0].authRef").doesNotExist());
    }

    @Test
    void 포함_제외를_저장하면_집계가_바뀌고_반복_요청에도_거래와_비용은_유지한다() throws Exception {
        call(get(cashflow()).param("from", "2026-11-01").param("to", "2026-11-01"))
                .andExpect(jsonPath("$.inAmount").value(15000)).andExpect(jsonPath("$.outAmount").value(1000));
        for (int i = 0; i < 2; i++) {
            call(change(mainId, "{\"included\":false}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.included").value(false));
        }
        em.flush();
        call(get(cashflow()).param("from", "2026-11-01").param("to", "2026-11-01"))
                .andExpect(jsonPath("$.inAmount").value(5000)).andExpect(jsonPath("$.outAmount").value(0));
        assertEquals(4, jdbc.queryForObject("SELECT count(*) FROM bank_transaction WHERE store_id=?", Integer.class, storeId));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM expense WHERE store_id=? AND status='APPLIED'", Integer.class, storeId));
        call(change(mainId, "{\"included\":true}"));
        em.flush();
        call(get(cashflow()).param("from", "2026-11-01").param("to", "2026-11-01"))
                .andExpect(jsonPath("$.inAmount").value(15000)).andExpect(jsonPath("$.outAmount").value(1000));
    }

    @Test
    void 해지_계좌도_과거_기록의_포함_여부를_선택할_수_있다() throws Exception {
        call(change(closedId, "{\"included\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));
        em.flush();
        call(get(cashflow()).param("from", "2026-11-01").param("to", "2026-11-01"))
                .andExpect(jsonPath("$.inAmount").value(10000));
    }

    @Test
    void 남의_매장_조회와_설정은_403_소유_매장에_없는_계좌는_404() throws Exception {
        Long otherMember = member();
        Long otherStore = store(otherMember);
        mvc.perform(get(url).with(jwt().jwt(j -> j.subject(otherMember.toString())))).andExpect(status().isForbidden());
        mvc.perform(change(mainId, "{\"included\":false}").with(jwt().jwt(j -> j.subject(otherMember.toString())))).andExpect(status().isForbidden());
        mvc.perform(patch("/api/stores/" + otherStore + "/sales/bank-accounts/" + mainId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"included\":false}").with(jwt().jwt(j -> j.subject(otherMember.toString()))))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SALES_BANK_ACCOUNT_NOT_FOUND"));
    }

    @Test
    void 잘못된_요청은_400이며_기존_설정을_바꾸지_않는다() throws Exception {
        for (String body : new String[]{"{}", "{\"included\":null}", "{\"included\":\"wrong\"}", "{"}) {
            call(change(mainId, body)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                    .andExpect(jsonPath("$.message").value("요청 본문과 입력값을 확인해 주세요"));
        }
        call(get(url).param("size", "101")).andExpect(status().isBadRequest());
        assertEquals(true, jdbc.queryForObject("SELECT is_included FROM bank_account WHERE bank_account_id=?", Boolean.class, mainId));
    }

    @Test
    void 페이지_순서는_계좌ID순으로_고정하고_빈_매장과_미인증도_구분한다() throws Exception {
        call(get(url).param("page", "1").param("size", "1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.accounts.content", hasSize(1))).andExpect(jsonPath("$.accounts.content[0].accountId").value(excludedId));
        Long emptyStore = store(memberId);
        call(get("/api/stores/" + emptyStore + "/sales/bank-accounts")).andExpect(status().isOk())
                .andExpect(jsonPath("$.accounts.content", hasSize(0))).andExpect(jsonPath("$.connections", hasSize(0)));
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
    }

    private String cashflow() { return "/api/stores/" + storeId + "/sales/cashflow"; }
    private MockHttpServletRequestBuilder change(Long id, String body) { return patch(url + "/" + id).contentType(MediaType.APPLICATION_JSON).content(body); }
    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception { return mvc.perform(request.with(jwt().jwt(j -> j.subject(memberId.toString())))); }
    private Long member() { return members.save(Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId(); }
    private Long store(Long owner) { return stores.save(Store.create(owner, "%010d".formatted(System.nanoTime() % 10000000000L), "테스트 매장", "테스트", LocalDate.of(2026, 1, 1))).getId(); }
    private Long account(String alias, boolean included, String status) {
        return jdbc.queryForObject("""
                INSERT INTO bank_account(store_id,integration_id,institution_name,account_mask,account_ref,alias,is_included,status,balance,balance_at,connected_at)
                VALUES (?,?,'난소공은행','100-***-0001',?,?,?, ?,123456,now(),now()) RETURNING bank_account_id
                """, Long.class, storeId, integrationId, UUID.randomUUID().toString(), alias, included, status);
    }
    private Long transaction(Long account, String direction, int amount) {
        return jdbc.queryForObject("""
                INSERT INTO bank_transaction(store_id,bank_account_id,external_txn_id,txn_at,txn_time_precision,direction,amount,category,received_at)
                VALUES (?,?,?,'2026-11-01T10:00:00+09:00','TIME',?,?,'OTHER',now()) RETURNING bank_transaction_id
                """, Long.class, storeId, account, UUID.randomUUID().toString(), direction, amount);
    }
}
