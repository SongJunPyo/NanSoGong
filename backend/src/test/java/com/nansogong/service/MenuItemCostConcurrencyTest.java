package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.model.ItemCost;
import com.nansogong.model.ItemCostSource;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * recordManualCost 동시 저장 (#72): 두 요청이 "같은 시각 단가 있나" 확인을 함께 통과해도 늦은 쪽은 500 이 아니라 409.
 * 트랜잭션을 실제로 나눠야 해서 @Transactional 없이 커밋한다 (MenuItemCostTest 와 따로 둔 이유).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class MenuItemCostConcurrencyTest {

    @Autowired MenuCostService menuCostService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired ItemCostRepository itemCostRepository;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;

    @Test
    void 같은_시각_단가를_동시에_저장하면_늦은_쪽은_409() throws Exception {
        Long memberId = memberRepository.save(
                Member.create("c" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        Long storeId = storeRepository.save(
                Store.create(memberId, "%09d1".formatted(memberId), "단가카페", "사장", LocalDate.of(2023, 1, 1))).getId();
        Long syrupId = jdbc.queryForObject(
                "INSERT INTO item (store_id, name, item_type, unit) VALUES (?, '바닐라 시럽', 'INGREDIENT', 'ML') RETURNING item_id",
                Long.class, storeId);
        Instant at = Instant.parse("2026-11-29T00:00:00Z");

        CountDownLatch inserted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // 먼저 온 요청: 확인을 통과해 행을 넣었지만 아직 커밋 전 (다른 트랜잭션의 exists 확인에는 안 보인다)
            Future<?> first = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
                itemCostRepository.saveAndFlush(ItemCost.create(storeId, syrupId, new BigDecimal("10"), at, ItemCostSource.MANUAL, null));
                inserted.countDown();
                awaitQuietly(release);
            }));
            assertThat(inserted.await(10, TimeUnit.SECONDS)).isTrue();

            // 늦은 요청: exists 확인은 통과하고, 넣을 때 UNIQUE 에서 먼저 온 요청의 커밋을 기다린다
            Future<?> second = pool.submit(() -> menuCostService.recordManualCost(storeId, syrupId, new BigDecimal("11"), at));
            waitUntilInsertBlocked();
            release.countDown();
            first.get(10, TimeUnit.SECONDS);

            assertThatThrownBy(() -> second.get(10, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .cause()
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(menuCostService.unitCostsAt(storeId, List.of(syrupId), Instant.now()).get(syrupId)).isEqualByComparingTo("10");
    }

    /** item_cost 에 넣으려는 다른 연결이 잠금을 기다릴 때까지 (최대 10초) */
    private void waitUntilInsertBlocked() throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            Integer waiting = jdbc.queryForObject("""
                    SELECT count(*) FROM pg_stat_activity
                    WHERE datname = current_database() AND wait_event_type = 'Lock' AND query ILIKE '%item_cost%'
                    """, Integer.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("늦은 요청이 item_cost 잠금을 기다리지 않았습니다");
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
