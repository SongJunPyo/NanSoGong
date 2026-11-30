package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.dto.PosMenuMappingUpdateRequest;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.PosMappingStatus;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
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
import java.time.LocalDate;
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
 * POS 메뉴 연결 동시 요청 (#94). 트랜잭션을 실제로 나눠야 해서 @Transactional 없이 커밋한다 (PosMenuMappingFlowTest 와 따로 둔 이유).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PosMenuMappingConcurrencyTest {

    @Autowired PosMenuMappingService posMenuMappingService;
    @Autowired PosMenuMappingRepository mappingRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired IntegrationRepository integrationRepository;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;

    Long memberId, storeId, posId, americanoId, shotId, latteId, baseRowId, shotRowId;

    @BeforeEach
    void setUp() {
        memberId = memberRepository.save(
                Member.create("c" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d1".formatted(memberId), "동시카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        posId = integrationRepository.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-CON-" + storeId, "test/ref")).getId();
        americanoId = menuRepository.save(Menu.create(storeId, "아메리카노", "커피", new BigDecimal("4000"), MenuSource.MANUAL)).getId();
        shotId = menuRepository.save(Menu.createOption(storeId, americanoId, "샷 추가", new BigDecimal("500"), MenuSource.MANUAL)).getId();
        latteId = menuRepository.save(Menu.create(storeId, "카페라떼", "커피", new BigDecimal("5000"), MenuSource.MANUAL)).getId();
        baseRowId = mappingRow("M001", "", "아메리카노", PosMappingStatus.MAPPED, americanoId);
        shotRowId = mappingRow("M001", "O001", "샷 추가", PosMappingStatus.UNMAPPED, null);
    }

    @Test
    void 기본_메뉴_연결을_바꾸는_중에_옵션을_옛_메뉴의_옵션에_연결하면_기다렸다가_400() throws Exception {
        CountDownLatch changed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // 먼저 온 요청: POS 메뉴 M001 을 라떼로 바꿨지만 아직 커밋 전 (기본 메뉴 행을 잠그고 있다)
            Future<?> first = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
                posMenuMappingService.update(memberId, storeId, posId, baseRowId, new PosMenuMappingUpdateRequest(PosMappingStatus.MAPPED, latteId));
                changed.countDown();
                awaitQuietly(release);
            }));
            assertThat(changed.await(10, TimeUnit.SECONDS)).isTrue();

            // 늦은 요청: 커밋된 값(아메리카노)만 보면 아메리카노의 샷에 연결할 수 있어 보인다. 기본 메뉴 행 잠금을 기다려야 한다
            Future<?> second = pool.submit(() -> posMenuMappingService.update(memberId, storeId, posId, shotRowId,
                    new PosMenuMappingUpdateRequest(PosMappingStatus.MAPPED, shotId)));
            waitUntilBlocked();
            release.countDown();
            first.get(10, TimeUnit.SECONDS);

            assertThatThrownBy(() -> second.get(10, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .cause()
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT status FROM pos_menu_mapping WHERE pos_menu_mapping_id = ?", String.class, shotRowId))
                .isEqualTo("UNMAPPED");   // 라떼에 연결된 POS 메뉴의 옵션이 아메리카노의 샷을 가리키지 않는다
    }

    @Test
    void 불러오기가_이름을_바꾸는_사이에_연결하면_연결이_그대로_남는다() throws Exception {
        // PR #95 리뷰: 불러오기가 행을 읽은 뒤 → 사장님이 옵션을 연결 · 커밋 → 불러오기가 커밋하면 연결이 UNMAPPED 로 되돌아갔다
        // (이름만 바꿔도 모든 칸을 다시 써서). 바뀐 칸(이름)만 써야 한다
        CountDownLatch loaded = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            Future<?> sync = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
                PosMenuMapping shot = mappingRepository.findById(shotRowId).orElseThrow();   // 아직 UNMAPPED 로 읽음
                shot.rename("샷 추가 (+500)");
                loaded.countDown();
                awaitQuietly(release);
            }));
            assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();

            posMenuMappingService.update(memberId, storeId, posId, shotRowId, new PosMenuMappingUpdateRequest(PosMappingStatus.MAPPED, shotId));
            release.countDown();
            sync.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForMap("SELECT status, menu_id, pos_name FROM pos_menu_mapping WHERE pos_menu_mapping_id = ?", shotRowId))
                .containsEntry("status", "MAPPED")
                .containsEntry("menu_id", shotId)
                .containsEntry("pos_name", "샷 추가 (+500)");
    }

    @Test
    void 같은_코드를_동시에_불러오면_행은_한_번만_생긴다() throws Exception {
        CountDownLatch inserted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = pool.submit(() -> new TransactionTemplate(transactionManager).execute(s -> {
                int added = mappingRepository.insertIfAbsent(storeId, posId, "M009", "", "아인슈페너");
                inserted.countDown();
                awaitQuietly(release);
                return added;
            }));
            assertThat(inserted.await(10, TimeUnit.SECONDS)).isTrue();

            Future<Integer> second = pool.submit(() -> new TransactionTemplate(transactionManager).execute(s ->
                    mappingRepository.insertIfAbsent(storeId, posId, "M009", "", "아인슈페너")));
            waitUntilBlocked();
            release.countDown();

            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(second.get(10, TimeUnit.SECONDS)).isZero();   // 500 이 아니라 '이미 있음'
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pos_menu_mapping WHERE integration_id = ? AND pos_menu_code = 'M009'",
                Integer.class, posId)).isEqualTo(1);
    }

    // ---- 도우미 ----

    private Long mappingRow(String menuCode, String optionCode, String name, PosMappingStatus status, Long menuId) {
        return jdbc.queryForObject("""
                INSERT INTO pos_menu_mapping (store_id, integration_id, pos_menu_code, pos_option_code, pos_name, menu_id, status)
                VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING pos_menu_mapping_id
                """, Long.class, storeId, posId, menuCode, optionCode, name, menuId, status.name());
    }

    /** pos_menu_mapping 을 쓰려는 다른 연결이 잠금을 기다릴 때까지 (최대 10초) */
    private void waitUntilBlocked() throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            Integer waiting = jdbc.queryForObject("""
                    SELECT count(*) FROM pg_stat_activity
                    WHERE datname = current_database() AND wait_event_type = 'Lock' AND query ILIKE '%pos_menu_mapping%'
                    """, Integer.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("늦은 요청이 pos_menu_mapping 잠금을 기다리지 않았습니다");
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
