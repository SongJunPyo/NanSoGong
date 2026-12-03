package com.nansogong;

import com.nansogong.dto.PosIntegrationConnectedEvent;
import com.nansogong.dto.PosIntegrationRef;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.IntegrationService;
import com.nansogong.service.PosMenuMappingService;
import com.nansogong.service.PosMenuSyncJob;
import net.javacrumbs.shedlock.core.LockProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * POS 메뉴 자동 불러오기 (#312): 연동 연결 이벤트로 직후 한 번, 정기 작업으로 매일 해제하지 않은 모든 POS 연동.
 * 연결 이벤트는 커밋된 뒤에 돌아서 @Transactional 없이 커밋한다.
 * POS 는 가짜 HTTP 서버(FakePosMenus)가 커밋된 목업 응답(메뉴 5개 · 옵션 3개 = 8행)을 돌려준다.
 * 정기 작업은 DB 의 모든 POS 연동을 돌아서, 결과 수가 아니라 이 테스트가 만든 연동의 행으로 확인한다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PosMenuAutoSyncFlowTest {

    private static final FakePosMenus POS = new FakePosMenus();
    private static final int MOCK_ROWS = 8;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.external.pos-base-url", POS::baseUrl);
    }

    @AfterAll
    static void stop() {
        POS.stop();
    }

    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired IntegrationRepository integrationRepository;
    @Autowired IntegrationService integrationService;
    @Autowired PosMenuMappingService posMenuMappingService;
    @Autowired ApplicationEventPublisher events;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired LockProvider lockProvider;
    @Autowired JdbcTemplate jdbc;

    Long storeId;

    @BeforeEach
    void setUp() {
        POS.reset();
        Long memberId = memberRepository.save(
                Member.create("a" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d1".formatted(memberId), "자동카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    // ---- 연동 직후 ----

    @Test
    void 연동을_연결하고_커밋하면_메뉴를_한_번_불러온다() {
        Long posId = new TransactionTemplate(transactionManager).execute(status -> {
            Long id = posIntegration();
            events.publishEvent(new PosIntegrationConnectedEvent(storeId, id));
            assertThat(rows(id)).isZero();   // 커밋 전에는 아직 불러오지 않는다
            return id;
        });

        assertThat(rows(posId)).isEqualTo(MOCK_ROWS);
        assertThat(POS.calls.get()).isEqualTo(1);
    }

    @Test
    void 연동_직후_불러오기가_실패해도_연결은_그대로_남는다() {
        POS.status.set(503);
        Long posId = new TransactionTemplate(transactionManager).execute(status -> {
            Long id = posIntegration();
            events.publishEvent(new PosIntegrationConnectedEvent(storeId, id));
            return id;
        });

        assertThat(integrationRepository.findById(posId)).isPresent();
        assertThat(rows(posId)).isZero();
    }

    @Test
    void 연결을_롤백하면_불러오지_않는다() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            Long id = posIntegration();
            events.publishEvent(new PosIntegrationConnectedEvent(storeId, id));
            status.setRollbackOnly();
        });

        assertThat(POS.calls.get()).isZero();
    }

    // ---- 정기 작업 ----

    @Test
    void 정기_작업은_새_코드만_추가하고_기존_연결은_그대로_둔다() {
        Long posId = commit(this::posIntegration);
        posMenuMappingService.syncWithoutOwnerCheck(storeId, posId);
        jdbc.update("UPDATE pos_menu_mapping SET status = 'EXCLUDED' WHERE integration_id = ? AND pos_menu_code = 'M005'", posId);

        POS.body.set(FakePosMenus.MOCK_MENUS.replace(
                "{\"posMenuId\":\"M005\"", "{\"posMenuId\":\"M006\",\"name\":\"새 메뉴\",\"options\":[]},{\"posMenuId\":\"M005\""));
        assertThat(POS.body.get()).contains("M006");   // 목업 모양이 바뀌면 여기서 알 수 있게

        posMenuMappingService.syncAll();

        assertThat(rows(posId)).isEqualTo(MOCK_ROWS + 1);
        assertThat(jdbc.queryForObject("SELECT status FROM pos_menu_mapping WHERE integration_id = ? AND pos_menu_code = 'M005'", String.class, posId))
                .isEqualTo("EXCLUDED");
        assertThat(jdbc.queryForObject("SELECT status FROM pos_menu_mapping WHERE integration_id = ? AND pos_menu_code = 'M006'", String.class, posId))
                .isEqualTo("UNMAPPED");
    }

    @Test
    void 한_연동이_실패해도_다음_연동은_불러온다() {
        Long first = commit(this::posIntegration);
        Long second = commit(this::posIntegration);
        POS.failNext.set(1);

        PosMenuMappingService.SyncAllResult result = posMenuMappingService.syncEach(
                List.of(new PosIntegrationRef(storeId, first), new PosIntegrationRef(storeId, second)));

        assertThat(result).isEqualTo(new PosMenuMappingService.SyncAllResult(2, 1, 1));
        assertThat(rows(first)).isZero();
        assertThat(rows(second)).isEqualTo(MOCK_ROWS);
    }

    @Test
    void 해제한_연동은_정기_작업에서_건너뛴다() {
        Long connected = commit(this::posIntegration);
        Long disconnected = commit(this::posIntegration);
        jdbc.update("UPDATE integration SET status = 'DISCONNECTED', disconnected_at = now() WHERE integration_id = ?", disconnected);
        Long bank = commit(() -> integrationRepository.save(
                Integration.connect(storeId, IntegrationProvider.OPEN_BANKING, "OB-AUTO-" + UUID.randomUUID(), "test/bank")).getId());

        assertThat(integrationService.getPosIntegrationsToSync())
                .contains(new PosIntegrationRef(storeId, connected))
                .doesNotContain(new PosIntegrationRef(storeId, disconnected), new PosIntegrationRef(storeId, bank));

        posMenuMappingService.syncAll();

        assertThat(rows(connected)).isEqualTo(MOCK_ROWS);
        assertThat(rows(disconnected)).isZero();
    }

    @Test
    void 작업은_같은_회차를_한_번만_돈다() {
        Long posId = commit(this::posIntegration);
        String lock = "posMenuSyncTest-" + UUID.randomUUID();

        assertThat(new PosMenuSyncJob(posMenuMappingService, lockProvider, lock).runLocked()).isPresent();
        assertThat(new PosMenuSyncJob(posMenuMappingService, lockProvider, lock).runLocked()).isEmpty();   // 일찍 끝나도 잠금 유지
        assertThat(rows(posId)).isEqualTo(MOCK_ROWS);
    }

    private Long posIntegration() {
        return integrationRepository.save(
                Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-AUTO-" + UUID.randomUUID(), "test/ref")).getId();
    }

    private Long commit(Supplier<Long> work) {
        return new TransactionTemplate(transactionManager).execute(status -> work.get());
    }

    private int rows(Long integrationId) {
        return jdbc.queryForObject("SELECT count(*) FROM pos_menu_mapping WHERE integration_id = ?", Integer.class, integrationId);
    }
}
