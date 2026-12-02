package com.nansogong;

import com.nansogong.exception.IntegrationSalesSyncException;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.IntegrationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #296: 완료일 기록 → 실제 JSONB 저장 → 매장 단위 조회. 외부 POS를 호출하지 않는다.
 * 기록은 판매 저장 커밋 후 별도 트랜잭션이므로 테스트도 바깥 트랜잭션 없이 실행한다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class IntegrationSalesCompleteThroughFlowTest {

    @Autowired IntegrationService service;
    @Autowired IntegrationRepository integrations;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    Long storeId, posId;
    LocalDate today, yesterday;

    @BeforeEach
    void setUp() {
        today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        yesterday = today.minusDays(1);
        storeId = newStore();
        posId = connect(storeId, IntegrationProvider.TOSS_PLACE);
    }

    @Test
    void 완료일을_기록해_다음_조회에서_읽고_다른_수집_상태는_보존한다() {
        seed(posId, """
                {"order":{"cursor":"keep","status":"FAILED"},
                 "payment":{"completeThrough":"2020-01-01"}}
                """);
        Instant syncedAt = Instant.parse("2026-01-01T00:00:00Z");
        jdbc.update("UPDATE integration SET last_synced_at = ?, status = 'ERROR' WHERE integration_id = ?",
                Timestamp.from(syncedAt), posId);

        service.recordSalesCompleteThrough(storeId, posId, yesterday);

        assertThat(service.salesCompleteThrough(storeId)).contains(yesterday);
        Integration saved = integrations.findById(posId).orElseThrow();
        assertThat(saved.getSyncState()).containsEntry("payment", Map.of("completeThrough", "2020-01-01"));
        assertThat(saved.getSyncState().get("order"))
                .isEqualTo(Map.of("cursor", "keep", "status", "FAILED", "completeThrough", yesterday.toString()));
        assertThat(saved.getLastSyncedAt()).isEqualTo(syncedAt);
        assertThat(saved.getStatus()).isEqualTo(IntegrationStatus.ERROR);
    }

    @Test
    void 같은_완료일과_오래된_완료일을_다시_기록해도_변경하지_않는다() {
        service.recordSalesCompleteThrough(storeId, posId, yesterday);
        Instant changedAt = integrations.findById(posId).orElseThrow().getUpdatedAt();

        service.recordSalesCompleteThrough(storeId, posId, yesterday);
        service.recordSalesCompleteThrough(storeId, posId, yesterday.minusDays(2));

        assertThat(service.salesCompleteThrough(storeId)).contains(yesterday);
        assertThat(integrations.findById(posId).orElseThrow().getUpdatedAt()).isEqualTo(changedAt);
    }

    @Test
    void 먼저_읽은_연동의_다른_칸을_저장해도_새로_커밋된_완료일을_덮어쓰지_않는다() {
        service.recordSalesCompleteThrough(storeId, posId, yesterday.minusDays(2));
        Instant syncedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);

        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            Integration stale = integrations.findById(posId).orElseThrow();
            service.recordSalesCompleteThrough(storeId, posId, yesterday);   // 안쪽 트랜잭션은 새 완료일을 커밋한다
            // 수집기가 먼저 읽어 둔 엔티티의 동기화 시각을 바꾸는 상황을 재현한다
            ReflectionTestUtils.setField(stale, "lastSyncedAt", syncedAt);
        });

        assertThat(service.salesCompleteThrough(storeId)).contains(yesterday);
        assertThat(integrations.findById(posId).orElseThrow().getLastSyncedAt()).isEqualTo(syncedAt);
    }

    @Test
    void 연동_행이_잠겨_있으면_대기를_끝내고_완료일을_유지하며_잠금_해제_후_재시도할_수_있다() throws Exception {
        service.recordSalesCompleteThrough(storeId, posId, yesterday.minusDays(2));
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var worker = Executors.newSingleThreadExecutor();
        try {
            var holder = worker.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                // 수집기가 동기화 시각을 고쳤지만 아직 커밋하지 않은 행 잠금을 재현한다
                jdbc.update("UPDATE integration SET last_synced_at = now() WHERE integration_id = ?", posId);
                locked.countDown();
                await(release);   // 대기 제한이 빠져도 10초 뒤 풀려 테스트가 무한히 멈추지 않게 한다
            }));
            try {
                await(locked);
                assertThatThrownBy(() -> service.recordSalesCompleteThrough(storeId, posId, yesterday))
                        .isInstanceOf(PessimisticLockingFailureException.class);
                assertThat(service.salesCompleteThrough(storeId)).contains(yesterday.minusDays(2));
            } finally {
                release.countDown();
                holder.get(10, TimeUnit.SECONDS);
            }
        } finally {
            release.countDown();
            worker.shutdownNow();
        }

        service.recordSalesCompleteThrough(storeId, posId, yesterday);
        assertThat(service.salesCompleteThrough(storeId)).contains(yesterday);
    }

    @ParameterizedTest
    @EnumSource(value = IntegrationStatus.class, names = {"CONNECTED", "ERROR", "EXPIRED"})
    void 해제하지_않은_POS는_모두_포함하고_가장_이른_완료일을_쓴다(IntegrationStatus status) {
        service.recordSalesCompleteThrough(storeId, posId, yesterday);
        Long slow = connect(storeId, IntegrationProvider.TOSS_PLACE);
        service.recordSalesCompleteThrough(storeId, slow, yesterday.minusDays(3));
        jdbc.update("UPDATE integration SET status = ? WHERE integration_id = ?", status.name(), slow);

        assertThat(service.salesCompleteThrough(storeId)).contains(yesterday.minusDays(3));
    }

    @Test
    void POS_하나라도_완료일을_모르면_다른_POS가_완료돼도_empty다() {
        service.recordSalesCompleteThrough(storeId, posId, yesterday);
        Long unknown = connect(storeId, IntegrationProvider.TOSS_PLACE);
        jdbc.update("UPDATE integration SET status = 'EXPIRED' WHERE integration_id = ?", unknown);

        assertThat(service.salesCompleteThrough(storeId)).isEmpty();
    }

    @Test
    void 해제한_POS와_금융_공급처_연동은_집계에서_제외한다() {
        service.recordSalesCompleteThrough(storeId, posId, yesterday);
        Long disconnected = connect(storeId, IntegrationProvider.TOSS_PLACE);
        jdbc.update("UPDATE integration SET status = 'DISCONNECTED' WHERE integration_id = ?", disconnected);
        connect(storeId, IntegrationProvider.OPEN_BANKING);
        connect(storeId, IntegrationProvider.SUPPLIER);

        assertThat(service.salesCompleteThrough(storeId)).contains(yesterday);
    }

    @Test
    void POS가_없거나_모두_해제됐으면_지난_완료일이_있어도_empty다() {
        service.recordSalesCompleteThrough(storeId, posId, yesterday);
        jdbc.update("UPDATE integration SET status = 'DISCONNECTED' WHERE integration_id = ?", posId);
        assertThat(service.salesCompleteThrough(storeId)).isEmpty();

        Long bankOnly = newStore();
        connect(bankOnly, IntegrationProvider.OPEN_BANKING);
        assertThat(service.salesCompleteThrough(bankOnly)).isEmpty();
        assertThat(service.salesCompleteThrough(newStore())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"order\":null}", "{\"order\":\"unknown\"}", "{\"order\":{}}",
            "{\"order\":{\"completeThrough\":null}}", "{\"order\":{\"completeThrough\":20261201}}",
            "{\"order\":{\"completeThrough\":\"not-a-date\"}}", "{\"order\":{\"completeThrough\":\"2026-02-30\"}}"})
    void 완료일이_없거나_잘못됐으면_마지막_동기화가_있어도_empty다(String state) {
        seed(posId, state);
        jdbc.update("UPDATE integration SET last_synced_at = now() WHERE integration_id = ?", posId);

        assertThat(service.salesCompleteThrough(storeId)).isEmpty();
    }

    @Test
    void 오늘과_미래_완료일은_읽지_않으며_확인된_과거_완료일로_고칠_수_있다() {
        for (LocalDate date : new LocalDate[]{today, today.plusDays(1)}) {
            seed(posId, "{\"order\":{\"completeThrough\":\"" + date + "\"}}");
            assertThat(service.salesCompleteThrough(storeId)).isEmpty();
            service.recordSalesCompleteThrough(storeId, posId, yesterday);
            assertThat(service.salesCompleteThrough(storeId)).contains(yesterday);
        }
    }

    @Test
    void 다른_매장의_완료일은_읽거나_기록하지_않는다() {
        Long otherStore = newStore();
        Long otherPos = connect(otherStore, IntegrationProvider.TOSS_PLACE);
        service.recordSalesCompleteThrough(otherStore, otherPos, yesterday);

        assertThat(service.salesCompleteThrough(storeId)).isEmpty();
        assertInvalid(() -> service.recordSalesCompleteThrough(storeId, otherPos, yesterday), "INTEGRATION_INVALID_POS");
        assertThat(service.salesCompleteThrough(otherStore)).contains(yesterday);
    }

    @Test
    void 없는_연동과_POS가_아닌_연동은_기록을_거절한다() {
        Long bank = connect(storeId, IntegrationProvider.OPEN_BANKING);
        Long supplier = connect(storeId, IntegrationProvider.SUPPLIER);
        for (Long id : new Long[]{Long.MAX_VALUE, bank, supplier}) {
            assertInvalid(() -> service.recordSalesCompleteThrough(storeId, id, yesterday), "INTEGRATION_INVALID_POS");
        }
    }

    @Test
    void 완료일_null_오늘_미래는_거절하고_기존_완료일을_유지한다() {
        service.recordSalesCompleteThrough(storeId, posId, yesterday);
        for (LocalDate date : new LocalDate[]{null, today, today.plusDays(1)}) {
            assertInvalid(() -> service.recordSalesCompleteThrough(storeId, posId, date), "INTEGRATION_INVALID_COMPLETE_THROUGH");
        }
        assertThat(service.salesCompleteThrough(storeId)).contains(yesterday);
    }

    @Test
    void 동시에_늦게_끝난_수집이_더_오래된_완료일로_덮어쓰지_않는다() throws Exception {
        service.recordSalesCompleteThrough(storeId, posId, yesterday.minusDays(5));
        CountDownLatch firstLocked = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                Integration locked = integrations.findByIdAndStoreIdForUpdate(posId, storeId).orElseThrow();
                locked.recordSalesCompleteThrough(yesterday);
                firstLocked.countDown();
                await(releaseFirst);
            }));
            await(firstLocked);
            var second = workers.submit(() -> {
                secondStarted.countDown();
                service.recordSalesCompleteThrough(storeId, posId, yesterday.minusDays(2));
            });
            await(secondStarted);
            assertThatThrownBy(() -> second.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            releaseFirst.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);

            assertThat(service.salesCompleteThrough(storeId)).contains(yesterday);
        } finally {
            releaseFirst.countDown();
            workers.shutdownNow();
        }
    }

    private Long newStore() {
        Long member = members.save(Member.create("sync-" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
        return stores.save(Store.create(member, "%09d3".formatted(member), "수집카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    private Long connect(Long store, IntegrationProvider provider) {
        return integrations.save(Integration.connect(store, provider, "TEST-" + UUID.randomUUID(), "test/ref")).getId();
    }

    private void seed(Long integration, String state) {
        jdbc.update("UPDATE integration SET sync_state = CAST(? AS jsonb) WHERE integration_id = ?", state, integration);
    }

    private void assertInvalid(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOf(IntegrationSalesSyncException.class)
                .satisfies(e -> {
                    var error = (IntegrationSalesSyncException) e;
                    assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(error.getCode()).isEqualTo(code);
                });
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
