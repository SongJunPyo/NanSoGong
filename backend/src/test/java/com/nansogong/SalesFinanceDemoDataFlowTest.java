package com.nansogong;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 실제 Flyway 스키마와 독립 PostgreSQL에서 선택 적재 SQL을 실행한다. 각 테스트는 전체 롤백한다. */
@Testcontainers
class SalesFinanceDemoDataFlowTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
    private static final Path SQL = Path.of("..", "infra", "demo-data", "optional", "76_bank_demo_extension.sql");

    private record Store(long owner, long id, long integration, long account) {}
    private final List<Store> demos = new ArrayList<>();
    private Connection connection;
    private JdbcTemplate jdbc;
    private Store other;
    private String script;

    @BeforeAll
    static void migrate() {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration").load().migrate();
    }

    @BeforeEach
    void setUp() throws Exception {
        connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        connection.setAutoCommit(false);
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        jdbc.execute("SET TIME ZONE 'Asia/Seoul'");
        script = Files.readString(SQL);
        for (String login : List.of("demo-office", "demo-campus", "demo-home")) demos.add(store(login, true));
        other = store("other-owner", false);
    }

    @AfterEach
    void cleanUp() throws Exception {
        if (connection != null) {
            try { connection.rollback(); } finally { connection.close(); }
        }
    }

    @Test
    void 세_회원의_38일을_채우고_재실행과_기존_기록을_보존한다() {
        List<String> before = preserved();
        jdbc.execute(script);
        assertThat(addedCount()).isEqualTo(129); // 날짜별 정산 114 + 명시한 지출 15
        assertCoverage();
        // 실사용의 커밋 때 ON COMMIT DROP으로 사라지는 임시 표만 정리해 재실행한다.
        jdbc.execute("DROP TABLE finance_demo_entry, finance_demo_store");
        jdbc.execute(script);
        assertThat(addedCount()).isEqualTo(129);
        assertThat(preserved()).isEqualTo(before);
        for (Store demo : demos) {
            assertThat(jdbc.queryForObject("SELECT sync_state->'financeData'->>'source' FROM integration WHERE integration_id=?",
                    String.class, demo.integration())).isEqualTo("DEMO");
        }
    }

    @Test
    void 제외_계좌의_기존_거래로_날짜_누락을_숨기지_않는다() throws Exception {
        missingFirstSettlement(false);
        assertRejected("기간 안에 정산·출금 근거가 없는 날짜");
    }

    @Test
    void 포함_계좌의_기존_거래는_날짜_근거로_인정한다() {
        missingFirstSettlement(true);
        jdbc.execute(script);
        assertThat(addedCount()).isEqualTo(128);
        assertCoverage();
    }

    @Test
    void 제외된_주_계좌에_생성할_거래도_날짜_근거가_되지_않는다() throws Exception {
        jdbc.update("UPDATE bank_account SET is_included=false WHERE bank_account_id=?", demos.getFirst().account());
        assertRejected("기간 안에 정산·출금 근거가 없는 날짜");
    }

    @Test
    void 세_매장이어도_회원_하나가_빠지고_다른_회원이_두_매장이면_중단한다() throws Exception {
        jdbc.update("UPDATE store SET member_id=? WHERE store_id=?", demos.getFirst().owner(), demos.getLast().id());
        assertRejected("세 시연 매장과 각 매장의 주 금융 계좌");
    }

    private void assertRejected(String reason) throws Exception {
        List<String> before = preserved();
        var savepoint = connection.setSavepoint();
        try {
            assertThatThrownBy(() -> jdbc.execute(script)).isInstanceOf(DataAccessException.class).hasMessageContaining(reason);
        } finally {
            connection.rollback(savepoint); // SQL 실패로 중단된 트랜잭션을 되돌려 보존 여부도 확인한다.
            connection.releaseSavepoint(savepoint);
        }
        assertThat(addedCount()).isZero();
        assertThat(preserved()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM integration WHERE sync_state ? 'financeData'", Integer.class)).isZero();
    }

    private void missingFirstSettlement(boolean included) {
        Store demo = demos.getFirst();
        jdbc.update("DELETE FROM sales_payment WHERE store_id=? AND expected_deposit_date=DATE '2026-11-24'", demo.id());
        transaction(demo.id(), account(demo.id(), demo.integration(), false, included), "2026-11-24");
    }

    private void assertCoverage() {
        for (Store demo : demos) {
            assertThat(jdbc.queryForObject("""
                    SELECT count(DISTINCT (t.txn_at AT TIME ZONE 'Asia/Seoul')::date)
                    FROM bank_transaction t JOIN bank_account a ON a.bank_account_id=t.bank_account_id
                    WHERE t.store_id=? AND a.is_included
                      AND t.txn_at >= '2026-11-24T00:00:00+09:00' AND t.txn_at < '2027-01-01T00:00:00+09:00'
                    """, Integer.class, demo.id())).isEqualTo(38);
        }
    }

    private int addedCount() {
        return jdbc.queryForObject("SELECT count(*) FROM bank_transaction WHERE external_txn_id NOT LIKE 'BASE:%'", Integer.class);
    }

    private List<String> preserved() {
        return List.of(digest("bank_account", "bank_account_id", "true"), digest("expense", "expense_id", "true"),
                digest("sales_order", "sales_order_id", "true"), digest("sales_payment", "sales_payment_id", "true"),
                digest("bank_transaction", "bank_transaction_id", "external_txn_id LIKE 'BASE:%'"),
                digest("integration", "integration_id", "store_id=" + other.id()),
                jdbc.queryForObject("""
                        SELECT jsonb_agg(jsonb_build_object('id',integration_id,'received',last_synced_at,
                            'state',sync_state-'financeData') ORDER BY integration_id)::text FROM integration
                        """, String.class));
    }

    private String digest(String table, String key, String where) {
        return jdbc.queryForObject("SELECT md5(jsonb_agg(to_jsonb(t) ORDER BY " + key + ")::text) FROM " + table + " t WHERE " + where, String.class);
    }

    private Store store(String login, boolean demo) {
        long owner = jdbc.queryForObject("""
                INSERT INTO member(login_id,password_hash,name,phone,phone_verified_at)
                VALUES (?,'hash','테스트','01000000000',now()) RETURNING member_id
                """, Long.class, login);
        long store = jdbc.queryForObject("""
                INSERT INTO store(member_id,biz_reg_no,owner_name,business_opened_on,name)
                VALUES (?,?,'테스트',DATE '2026-01-01','테스트') RETURNING store_id
                """, Long.class, owner, "%010d".formatted(owner));
        long integration = jdbc.queryForObject("""
                INSERT INTO integration(store_id,provider,status,external_store_id,auth_ref,connected_at,last_synced_at,sync_state)
                VALUES (?,'OPEN_BANKING','CONNECTED',?,'test/ref',now(),'2026-11-24T12:00:00+09:00','{"other":"keep"}') RETURNING integration_id
                """, Long.class, store, (demo ? "DEMO-FIN-" : "OTHER-") + store);
        long account = account(store, integration, true, true);
        transaction(store, account, "2026-11-23");
        jdbc.update("""
                INSERT INTO expense(store_id,category,amount,period_start,period_end,source,allocation,status)
                VALUES (?,'RENT',500,DATE '2026-12-01',DATE '2026-12-31','MANUAL','EVEN','APPLIED')
                """, store);
        if (demo) {
            long pos = jdbc.queryForObject("""
                    INSERT INTO integration(store_id,provider,status,external_store_id,auth_ref,connected_at)
                    VALUES (?,'TOSS_PLACE','CONNECTED',?,'test/ref',now()) RETURNING integration_id
                    """, Long.class, store, "POS-" + store);
            jdbc.update("""
                    INSERT INTO sales_order(store_id,integration_id,external_order_id,ordered_at,business_date,total_amount,status,received_at,raw_payload)
                    SELECT ?,?,day::date::text,day,day::date,1000,'COMPLETED',now(),'{}'
                    FROM generate_series(DATE '2026-11-24',DATE '2026-12-31',INTERVAL '1 day') day
                    """, store, pos);
            jdbc.update("""
                    INSERT INTO sales_payment(store_id,sales_order_id,external_payment_id,method,card_company,amount,approved_at,status,expected_deposit_date,expected_deposit_amount)
                    SELECT store_id,sales_order_id,'payment','CARD','시연카드',1000,ordered_at,'APPROVED',business_date,1000
                    FROM sales_order WHERE store_id=?
                    """, store);
        }
        return new Store(owner, store, integration, account);
    }

    private long account(long store, long integration, boolean primary, boolean included) {
        return jdbc.queryForObject("""
                INSERT INTO bank_account(store_id,integration_id,institution_name,account_mask,account_ref,is_primary,is_included,balance,balance_at,connected_at)
                VALUES (?,?,'테스트은행','***0001',?,?,?,123456,now(),now()) RETURNING bank_account_id
                """, Long.class, store, integration, primary ? "main" : "other", primary, included);
    }

    private void transaction(long store, long account, String day) {
        jdbc.update("""
                INSERT INTO bank_transaction(store_id,bank_account_id,external_txn_id,txn_at,txn_time_precision,direction,amount,category,received_at)
                VALUES (?,?,?,?::date+time '10:00','TIME','IN',123,'OTHER',now())
                """, store, account, "BASE:" + account, day);
    }
}
