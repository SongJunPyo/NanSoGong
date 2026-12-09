package com.nansogong;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** 보충 적재를 독립 DB의 실제 psql로 실행한다. include·변수·트랜잭션까지 운영 명령과 같은 방식으로 확인한다. */
@Testcontainers
class SalesDemoExtensionFlowTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void migrate() {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        for (String file : List.of("50_sales.sql", "optional/51_sales_demo_extension.sql")) {
            POSTGRES.copyFileToContainer(MountableFile.forHostPath(Path.of("..", "infra", "demo-data", file).toAbsolutePath()),
                    "/tmp/sales-demo/" + file);
        }
    }

    @BeforeEach
    void seed() {
        jdbc.execute("TRUNCATE member CASCADE"); // 이 테스트 전용 컨테이너에서만 초기화한다.
        for (String login : List.of("demo-office", "demo-office2", "demo-office3", "demo-office4", "demo-office5")) {
            long owner = jdbc.queryForObject("""
                    INSERT INTO member(login_id,password_hash,name,phone,phone_verified_at)
                    VALUES (?,'hash','테스트','01000000000',now()) RETURNING member_id
                    """, Long.class, login);
            long store = jdbc.queryForObject("""
                    INSERT INTO store(member_id,biz_reg_no,owner_name,business_opened_on,name)
                    VALUES (?,?,'테스트','2026-01-01','테스트') RETURNING store_id
                    """, Long.class, owner, "%010d".formatted(owner));
            long pos = jdbc.queryForObject("""
                    INSERT INTO integration(store_id,provider,status,external_store_id,auth_ref,connected_at)
                    VALUES (?,'TOSS_PLACE','CONNECTED',?,'demo-ref-POS-test',now()) RETURNING integration_id
                    """, Long.class, store, login);
            for (String name : List.of("아메리카노", "초코쿠키")) {   // 다섯 매장 모두 같은 모닝컵 메뉴
                long menu = jdbc.queryForObject("""
                        INSERT INTO menu(store_id,name,category,price,source)
                        VALUES (?,?,?,4000,'POS') RETURNING menu_id
                        """, Long.class, store, name, name.startsWith("아메리카노") ? "커피" : "디저트");
                jdbc.update("""
                        INSERT INTO pos_menu_mapping(store_id,integration_id,pos_menu_code,pos_name,menu_id,status)
                        VALUES (?,?,?,?,?,'MAPPED')
                        """, store, pos, "M" + menu, name, menu);
            }
        }
    }

    @Test
    void 다섯계정의_보충적재는_재고미반영이며_재실행은_기존장부와금액을_보존한다() throws Exception {
        assertSuccess(run());
        long count = jdbc.queryForObject("SELECT count(*) FROM sales_order", Long.class);
        assertThat(count).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT store_id) FROM sales_order", Long.class)).isEqualTo(5);
        // 다섯 매장의 판매는 demo-office 것을 복사해 같다
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT (n, amount)) FROM (SELECT store_id, count(*) n, sum(total_amount) amount FROM sales_order GROUP BY 1) x", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sales_order_item WHERE deduct_status <> 'NEEDS_FIX' OR processing_error IS DISTINCT FROM 'DEMO_SALES_ONLY'", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory_transaction", Long.class)).isZero();

        // 이전 버전으로 잘못 완료된 줄과, 실제 장부까지 있는 줄을 각각 재현한다.
        var lines = jdbc.queryForList("SELECT sales_order_item_id FROM sales_order_item ORDER BY sales_order_item_id LIMIT 2", Long.class);
        jdbc.update("UPDATE sales_order_item SET deduct_status='DONE', processing_error=null WHERE sales_order_item_id IN (?,?)", lines.get(0), lines.get(1));
        long store = jdbc.queryForObject("SELECT store_id FROM sales_order_item WHERE sales_order_item_id=?", Long.class, lines.getFirst());
        long item = jdbc.queryForObject("INSERT INTO item(store_id,name,item_type,unit) VALUES (?,'원두','INGREDIENT','G') RETURNING item_id", Long.class, store);
        var amounts = jdbc.queryForList("SELECT sum(total_amount) AS amount FROM sales_order");
        var payments = jdbc.queryForList("SELECT * FROM sales_payment ORDER BY sales_payment_id");
        // 정정 SQL이 주문 잠금을 기다리는 사이 재고 작업이 장부를 커밋해도, 정정은 그 장부와 DONE을 보존한다.
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var pool = Executors.newSingleThreadExecutor()) {
            connection.setAutoCommit(false);
            var writer = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            writer.queryForObject("SELECT sales_order_id FROM sales_order WHERE sales_order_id=(SELECT sales_order_id FROM sales_order_item WHERE sales_order_item_id=?) FOR UPDATE", Long.class, lines.getFirst());
            var repair = pool.submit(this::run);
            try {
                int waiting = 0;
                for (int retry = 0; retry < 200 && waiting == 0; retry++) {
                    waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock' AND query LIKE '%CREATE TEMP TABLE demo_sales_only_order%'", Integer.class);
                    if (waiting == 0) Thread.sleep(25);
                }
                assertThat(waiting).isPositive();
                writer.update("""
                        INSERT INTO inventory_transaction(store_id,item_id,txn_type,qty_delta,unit_cost,sales_order_item_id,occurred_at,recorded_at,idempotency_key)
                        VALUES (?,?,'SALE',-18,20,?,now(),now(),'preserved-sale')
                        """, store, item, lines.getFirst());
                connection.commit();
            } finally {
                connection.rollback();
            }
            assertSuccess(repair.get(20, TimeUnit.SECONDS));
        }
        var ledger = jdbc.queryForList("SELECT * FROM inventory_transaction ORDER BY inventory_transaction_id");
        assertThat(ledger).hasSize(1);
        assertSuccess(run());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sales_order", Long.class)).isEqualTo(count);
        assertThat(jdbc.queryForList("SELECT sum(total_amount) AS amount FROM sales_order")).isEqualTo(amounts);
        assertThat(jdbc.queryForList("SELECT * FROM sales_payment ORDER BY sales_payment_id")).isEqualTo(payments);
        assertThat(jdbc.queryForList("SELECT * FROM inventory_transaction ORDER BY inventory_transaction_id")).isEqualTo(ledger);
        assertThat(jdbc.queryForObject("SELECT deduct_status FROM sales_order_item WHERE sales_order_item_id=?", String.class, lines.getFirst())).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT processing_error FROM sales_order_item WHERE sales_order_item_id=?", String.class, lines.get(1))).isEqualTo("DEMO_SALES_ONLY");
    }

    @Test
    void 연동이_총5개라도_한계정이_빠지고_다른계정에_중복되면_전체적재를_거절한다() throws Exception {
        jdbc.update("DELETE FROM pos_menu_mapping WHERE integration_id=(SELECT integration_id FROM integration WHERE external_store_id='demo-office5')");
        jdbc.update("DELETE FROM integration WHERE external_store_id='demo-office5'");
        jdbc.update("""
                INSERT INTO integration(store_id,provider,status,external_store_id,auth_ref,connected_at)
                SELECT store_id,provider,status,'duplicate-office2',auth_ref,connected_at FROM integration WHERE external_store_id='demo-office2'
                """);
        var result = run();
        assertThat(result.getExitCode()).isNotZero();
        assertThat(result.getStderr()).contains("다섯 데모 계정의 POS 연동이 하나씩 준비되어야 합니다");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sales_order", Long.class)).isZero();
    }

    private org.testcontainers.containers.Container.ExecResult run() throws Exception {
        return POSTGRES.execInContainer("psql", "-X", "-U", POSTGRES.getUsername(), "-d", POSTGRES.getDatabaseName(),
                "-v", "ON_ERROR_STOP=1", "--single-transaction", "-f", "/tmp/sales-demo/optional/51_sales_demo_extension.sql");
    }

    private void assertSuccess(org.testcontainers.containers.Container.ExecResult result) {
        assertThat(result.getExitCode()).withFailMessage(result.getStderr()).isZero();
    }
}
