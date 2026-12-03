package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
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
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 입출금 조회 흐름 (#69, UF-17 5 · 6단계): 저장된 거래 → 조회 API 결과까지 실제 DB(Testcontainers)로 따라간다.
 * 계좌 · 거래를 쓰는 코드가 아직 없어서(마이데이터 수집은 다른 기능) 테스트 데이터는 SQL 로 넣는다.
 * 테스트마다 @Transactional 로 넣은 데이터를 되돌린다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class SalesCashflowFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired jakarta.persistence.EntityManager entityManager;

    MockMvc mockMvc;
    Long memberId, storeId;
    Long finId, mainAccountId, excludedAccountId, closedAccountId;
    String url;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId, 1);
        url = "/api/stores/" + storeId + "/sales/cashflow";

        // 11-03 12:00 (한국 시간) 까지 받은 금융 연동
        finId = newIntegration(storeId, "CONNECTED", "2026-11-03T12:00:00+09:00");
        mainAccountId = newAccount(storeId, finId, "정산 통장", true, false);
        excludedAccountId = newAccount(storeId, finId, "개인 통장", false, false);     // 조회에서 뺀 계좌
        closedAccountId = newAccount(storeId, finId, "옛 통장", true, true);           // 해지했지만 과거 거래는 남김

        newTxn(mainAccountId, "2026-11-01T10:00:00+09:00", "TIME", "IN", "100000", "SETTLEMENT", "카드 정산");
        newTxn(mainAccountId, "2026-11-01T23:30:00+09:00", "TIME", "OUT", "30000", "SUPPLIER_PAYMENT", "○○유통");
        newTxn(mainAccountId, "2026-11-02T00:10:00+09:00", "TIME", "OUT", "20000", "NEEDS_CHECK", "이체");      // 자정 직후 → 11-02
        newTxn(mainAccountId, "2026-11-03T00:00:00+09:00", "DATE", "OUT", "50000", "RENT", "임대료");           // 날짜만 받은 거래
        newTxn(excludedAccountId, "2026-11-01T11:00:00+09:00", "TIME", "IN", "999999", "OTHER", "개인 입금");
        newTxn(closedAccountId, "2026-11-01T12:00:00+09:00", "TIME", "IN", "5000", "OTHER", "옛 통장 입금");
    }

    @Test
    void 시연_출처와_시연_기간을_은행_수집_완료일과_분리하고_혼합이면_미검증으로_돌린다() throws Exception {
        call(get(url).param("from", "2026-11-01").param("to", "2026-11-05"))
                .andExpect(jsonPath("$.origin.source").value("STORED_UNVERIFIED"));
        jdbc.update("UPDATE integration SET sync_state=jsonb_set(sync_state,'{financeData}',?::jsonb) WHERE integration_id=?",
                "{\"source\":\"DEMO\",\"demoThrough\":\"2026-12-31\"}", finId);
        entityManager.clear();
        call(get(url).param("from", "2026-11-01").param("to", "2026-11-05"))
                .andExpect(jsonPath("$.origin.source").value("DEMO"))
                .andExpect(jsonPath("$.origin.demoThrough").value("2026-12-31"))
                .andExpect(jsonPath("$.days[4].inAmount").value(nullValue()));
        jdbc.update("UPDATE integration SET sync_state=jsonb_set(sync_state,'{financeData,demoThrough}','\"bad-date\"'::jsonb) WHERE integration_id=?", finId);
        entityManager.clear();
        call(get(url).param("from", "2026-11-01").param("to", "2026-11-05"))
                .andExpect(jsonPath("$.origin.source").value("STORED_UNVERIFIED"));
        jdbc.update("UPDATE integration SET sync_state=jsonb_set(sync_state,'{financeData,demoThrough}','\"2026-12-31\"'::jsonb) WHERE integration_id=?", finId);
        entityManager.clear();
        newIntegration(storeId, "DISCONNECTED", null);
        call(get(url).param("from", "2026-11-01").param("to", "2026-11-05"))
                .andExpect(jsonPath("$.origin.source").value("STORED_UNVERIFIED"));
    }

    @Test
    void 기간_합계와_날짜별_금액_받지_못한_날은_null() throws Exception {
        call(get(url).param("from", "2026-11-01").param("to", "2026-11-05"))
                .andExpect(status().isOk())
                // 입금 100,000 + 해지 계좌 5,000 (제외 계좌 999,999 는 빠짐), 출금 30,000 + 20,000 + 50,000
                .andExpect(jsonPath("$.inAmount").value(105000))
                .andExpect(jsonPath("$.outAmount").value(100000))
                .andExpect(jsonPath("$.netAmount").value(5000))
                .andExpect(jsonPath("$.receivedFrom").value("2026-11-01"))                 // 조회 계좌의 가장 이른 거래 날짜
                .andExpect(jsonPath("$.syncedUntil").value("2026-11-03T03:00:00Z"))
                .andExpect(jsonPath("$.connections[0].integrationId").value(finId))
                .andExpect(jsonPath("$.connections[0].status").value("CONNECTED"))
                .andExpect(jsonPath("$.days", hasSize(5)))
                .andExpect(jsonPath("$.days[*].date").value(contains("2026-11-01", "2026-11-02", "2026-11-03", "2026-11-04", "2026-11-05")))
                .andExpect(jsonPath("$.days[0].inAmount").value(105000))
                .andExpect(jsonPath("$.days[0].outAmount").value(30000))
                .andExpect(jsonPath("$.days[0].netAmount").value(75000))
                .andExpect(jsonPath("$.days[1].inAmount").value(0))                 // 받은 범위 안에서 입금이 없는 날은 0
                .andExpect(jsonPath("$.days[1].netAmount").value(-20000))
                .andExpect(jsonPath("$.days[2].outAmount").value(50000))            // 날짜만 받은 거래도 그날로
                .andExpect(jsonPath("$.days[3].inAmount").value(nullValue()))       // 마지막 동기화(11-03) 이후는 받지 못한 날
                .andExpect(jsonPath("$.days[3].outAmount").value(nullValue()))
                .andExpect(jsonPath("$.days[4].netAmount").value(nullValue()));
    }

    @Test
    void 한국_시간_자정_경계() throws Exception {
        // 11-01 23:30 출금은 11-01, 11-02 00:10 출금은 11-02 (UTC 로는 둘 다 11-01)
        call(get(url).param("from", "2026-11-02").param("to", "2026-11-02"))
                .andExpect(jsonPath("$.days", hasSize(1)))
                .andExpect(jsonPath("$.days[0].outAmount").value(20000))
                .andExpect(jsonPath("$.outAmount").value(20000));
        call(get(url + "/transactions").param("from", "2026-11-02").param("to", "2026-11-02"))
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].date").value("2026-11-02"))
                .andExpect(jsonPath("$.content[0].amount").value(20000));
    }

    @Test
    void 거래_내역은_최근부터_제외_계좌는_빠지고_해지_계좌는_포함() throws Exception {
        call(get(url + "/transactions").param("from", "2026-11-01").param("to", "2026-11-03"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(5))
                .andExpect(jsonPath("$.content[*].description").value(
                        contains("임대료", "이체", "○○유통", "옛 통장 입금", "카드 정산")))
                .andExpect(jsonPath("$.content[*].description").value(not(hasItem("개인 입금"))))
                .andExpect(jsonPath("$.content[0].date").value("2026-11-03"))
                .andExpect(jsonPath("$.content[0].timePrecision").value("DATE"))
                .andExpect(jsonPath("$.content[0].direction").value("OUT"))
                .andExpect(jsonPath("$.content[0].category").value("RENT"))
                .andExpect(jsonPath("$.content[1].category").value("NEEDS_CHECK"))     // 화면에서 "확인 필요"
                .andExpect(jsonPath("$.content[1].categorySource").value("AUTO"))
                .andExpect(jsonPath("$.content[3].account.alias").value("옛 통장"))
                .andExpect(jsonPath("$.content[3].account.accountMask").value("100-***-0003"));
    }

    @Test
    void 거래_내역_페이지() throws Exception {
        call(get(url + "/transactions").param("from", "2026-11-01").param("to", "2026-11-03").param("size", "2").param("page", "1"))
                .andExpect(jsonPath("$.totalElements").value(5))
                .andExpect(jsonPath("$.content[*].description").value(contains("○○유통", "옛 통장 입금")));
    }

    @Test
    void 금융_연동이_없으면_0이_아니라_null() throws Exception {
        Long emptyStoreId = newStore(memberId, 2);
        String emptyUrl = "/api/stores/" + emptyStoreId + "/sales/cashflow";

        call(get(emptyUrl).param("from", "2026-11-01").param("to", "2026-11-02"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.connections", hasSize(0)))
                .andExpect(jsonPath("$.receivedFrom").value(nullValue()))
                .andExpect(jsonPath("$.syncedUntil").value(nullValue()))
                .andExpect(jsonPath("$.inAmount").value(nullValue()))
                .andExpect(jsonPath("$.netAmount").value(nullValue()))
                .andExpect(jsonPath("$.days", hasSize(2)))
                .andExpect(jsonPath("$.days[0].inAmount").value(nullValue()))
                .andExpect(jsonPath("$.days[1].outAmount").value(nullValue()));
        call(get(emptyUrl + "/transactions").param("from", "2026-11-01").param("to", "2026-11-02"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)));
    }

    @Test
    void 한_번도_받지_않은_연동이면_null() throws Exception {
        Long newStoreId = newStore(memberId, 3);
        newIntegration(newStoreId, "CONNECTED", null);

        call(get("/api/stores/" + newStoreId + "/sales/cashflow").param("from", "2026-11-01").param("to", "2026-11-01"))
                .andExpect(jsonPath("$.connections[0].lastSyncedAt").value(nullValue()))
                .andExpect(jsonPath("$.syncedUntil").value(nullValue()))
                .andExpect(jsonPath("$.days[0].inAmount").value(nullValue()));
    }

    @Test
    void 수집_시작_전_날짜는_0이_아니라_null() throws Exception {
        // 조회에서 뺀 계좌의 더 이른 거래는 시작을 앞당기지 않는다
        newTxn(excludedAccountId, "2026-10-31T09:00:00+09:00", "TIME", "IN", "7000", "OTHER", "개인 입금 2");

        call(get(url).param("from", "2026-10-30").param("to", "2026-11-01"))
                .andExpect(jsonPath("$.receivedFrom").value("2026-11-01"))
                .andExpect(jsonPath("$.days[0].inAmount").value(nullValue()))      // 10-30: 수집 시작 전
                .andExpect(jsonPath("$.days[1].outAmount").value(nullValue()))     // 10-31: 수집 시작 전 (제외 계좌 거래만 있음)
                .andExpect(jsonPath("$.days[2].inAmount").value(105000))
                .andExpect(jsonPath("$.inAmount").value(105000));                  // 합계도 받은 날만
        // 리뷰 재현: 거래를 받기 훨씬 전 기간은 합계까지 모두 null
        call(get(url).param("from", "2025-01-01").param("to", "2025-01-31"))
                .andExpect(jsonPath("$.days", hasSize(31)))
                .andExpect(jsonPath("$.days[0].inAmount").value(nullValue()))
                .andExpect(jsonPath("$.days[30].netAmount").value(nullValue()))
                .andExpect(jsonPath("$.inAmount").value(nullValue()))
                .andExpect(jsonPath("$.netAmount").value(nullValue()));
    }

    @Test
    void 계좌를_모두_조회에서_빼면_받은_범위가_없다() throws Exception {
        jdbc.update("UPDATE bank_account SET is_included = false WHERE store_id = ?", storeId);

        call(get(url).param("from", "2026-11-01").param("to", "2026-11-02"))
                .andExpect(jsonPath("$.receivedFrom").value(nullValue()))
                .andExpect(jsonPath("$.inAmount").value(nullValue()))
                .andExpect(jsonPath("$.days[0].inAmount").value(nullValue()))
                .andExpect(jsonPath("$.days[1].outAmount").value(nullValue()));
        call(get(url + "/transactions").param("from", "2026-11-01").param("to", "2026-11-02"))
                .andExpect(jsonPath("$.content", hasSize(0)));
    }

    @Test
    void 연동을_해제했으면_마지막으로_받은_날까지만() throws Exception {
        jdbc.update("UPDATE integration SET status = 'DISCONNECTED', disconnected_at = ?, last_synced_at = ? WHERE integration_id = ?",
                at("2026-11-02T18:00:00+09:00"), at("2026-11-02T09:00:00+09:00"), finId);

        call(get(url).param("from", "2026-11-01").param("to", "2026-11-04"))
                .andExpect(jsonPath("$.connections[0].status").value("DISCONNECTED"))
                .andExpect(jsonPath("$.syncedUntil").value("2026-11-02T00:00:00Z"))
                .andExpect(jsonPath("$.days[1].outAmount").value(20000))
                .andExpect(jsonPath("$.days[2].outAmount").value(50000))       // 받은 거래가 있는 날은 그대로 보여 준다
                .andExpect(jsonPath("$.days[3].outAmount").value(nullValue()));
    }

    @Test
    void 남의_매장이면_403() throws Exception {
        Long intruderId = newMember();
        newStore(intruderId, 1);   // 자기 매장이 있어도 남의 매장은 막힌다

        mockMvc.perform(get(url).param("from", "2026-11-01").param("to", "2026-11-01").with(asMember(intruderId)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))                                   // { code, message } (#167)
                .andExpect(jsonPath("$.message").isNotEmpty());
        mockMvc.perform(get(url + "/transactions").param("from", "2026-11-01").param("to", "2026-11-01").with(asMember(intruderId)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void 기간이_잘못되면_400() throws Exception {
        call(get(url).param("from", "2026-11-02").param("to", "2026-11-01")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").isNotEmpty());
        call(get(url).param("from", "2026-01-01").param("to", "2027-01-02")).andExpect(status().isBadRequest());   // 367일
        call(get(url).param("from", "2026-01-01")).andExpect(status().isBadRequest())                              // to 없음
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("기간(to)을 YYYY-MM-DD 형식으로 넣어 주세요"));
        call(get(url).param("from", "abc").param("to", "2026-01-02")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("기간(from)을 YYYY-MM-DD 형식으로 넣어 주세요"));
        call(get(url + "/transactions").param("from", "2026-11-02").param("to", "2026-11-01")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        call(get(url).param("from", "2026-01-01").param("to", "2026-12-31")).andExpect(status().isOk());            // 365일은 된다
    }

    // ---- 도우미 ----

    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(asMember(memberId)));
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor asMember(Long id) {
        return jwt().jwt(j -> j.subject(String.valueOf(id)));
    }

    private Long newMember() {
        Member member = Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000");
        return memberRepository.save(member).getId();
    }

    private Long newStore(Long ownerId, int seq) {
        return storeRepository.save(Store.create(ownerId, "%09d%d".formatted(ownerId, seq), "테스트카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    private Long newIntegration(Long storeId, String status, String lastSyncedAt) {
        return jdbc.queryForObject("""
                INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at, last_synced_at)
                VALUES (?, 'OPEN_BANKING', ?, ?, 'test/ref', ?, ?) RETURNING integration_id
                """, Long.class, storeId, status, "OB-" + UUID.randomUUID(), at("2026-01-01T00:00:00+09:00"),
                lastSyncedAt == null ? null : at(lastSyncedAt));
    }

    private Long newAccount(Long storeId, Long integrationId, String alias, boolean included, boolean closed) {
        Integer seq = jdbc.queryForObject("SELECT count(*) + 1 FROM bank_account WHERE store_id = ?", Integer.class, storeId);
        return jdbc.queryForObject("""
                INSERT INTO bank_account (store_id, integration_id, institution_name, account_mask, account_ref, alias,
                                          is_included, status, connected_at, disconnected_at)
                VALUES (?, ?, '난소공은행', ?, ?, ?, ?, ?, ?, ?) RETURNING bank_account_id
                """, Long.class, storeId, integrationId, "100-***-%04d".formatted(seq), UUID.randomUUID().toString(), alias,
                included, closed ? "CLOSED" : "CONNECTED", at("2026-01-01T00:00:00+09:00"),
                closed ? at("2026-11-01T18:00:00+09:00") : null);
    }

    private void newTxn(Long accountId, String txnAt, String precision, String direction, String amount, String category, String description) {
        jdbc.update("""
                INSERT INTO bank_transaction (store_id, bank_account_id, external_txn_id, txn_at, txn_time_precision, direction,
                                              amount, description, category, received_at)
                VALUES (?, ?, ?, ?, ?, ?, ?::numeric, ?, ?, now())
                """, storeId, accountId, UUID.randomUUID().toString(), at(txnAt), precision, direction, amount, description, category);
    }

    private static OffsetDateTime at(String isoOffset) {
        return OffsetDateTime.parse(isoOffset);
    }
}
