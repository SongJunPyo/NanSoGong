package com.nansogong;

import com.nansogong.AgentForecastAsOfFlowTest.ForecastTestData;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.AgentForecastBackfillService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 과거 기준일 수요 예측 백필 (#356). 오늘 = 2026-12-03 → 기준일 09-04 ~ 12-03 (91일).
 * 라떼를 2026-07-01 ~ 12-01 날마다 1잔 판다 (모든 기준일의 분석 28일에 판매가 있다). 판매 수집 완료일 12-01.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class AgentForecastBackfillFlowTest {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final FakeAiService AI = new FakeAiService();
    static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.ai-service.base-url", AI::baseUrl);
        registry.add("app.ai-service.token", () -> "test-ai-service-token");
    }

    @AfterAll
    static void stop() {
        AI.stop();
    }

    @Autowired AgentForecastBackfillService backfillService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired PosMenuMappingRepository mappingRepository;
    @Autowired JdbcTemplate jdbc;

    Long storeId, latteId;

    @BeforeEach
    void setUp() {
        AI.reset();
        AI.responder.set(ForecastTestData::okResponse);
        storeId = ForecastTestData.newStore(memberRepository, storeRepository);
        Long posId = ForecastTestData.newPos(jdbc, storeId, java.time.Instant.parse("2026-12-02T01:00:00Z"));
        latteId = menuRepository.save(Menu.create(storeId, "라떼", "커피", new BigDecimal("5000"), MenuSource.POS)).getId();
        PosMenuMapping m = PosMenuMapping.unmapped(storeId, posId, "L1", "", "L1");
        m.mapTo(latteId);
        mappingRepository.save(m);
        LocalDate.of(2026, 7, 1).datesUntil(LocalDate.of(2026, 12, 2))
                .forEach(d -> ForecastTestData.sale(jdbc, storeId, posId, "O" + d, d.atTime(10, 0).atZone(KST).toOffsetDateTime(), "L1", 1));
    }

    @Test
    void 저장된_실행이_없는_기준일만_채운다() {
        saveRun(LocalDate.of(2026, 11, 30));

        int saved = backfillService.backfill(storeId, TODAY, 200);

        assertThat(saved).isEqualTo(90);
        assertThat(AI.calls.get()).isEqualTo(90);
        assertThat(targetFroms()).doesNotContain("2026-11-30").contains("2026-09-04", "2026-12-03");
        assertThat(runs()).isEqualTo(91);
    }

    @Test
    void 두_번_돌려도_두_번째는_아무것도_하지_않는다() {
        backfillService.backfill(storeId, TODAY, 200);
        AI.reset();

        assertThat(backfillService.backfill(storeId, TODAY, 200)).isZero();
        assertThat(AI.calls.get()).isZero();
    }

    @Test
    void 한_번에_정한_날_수만큼만_오래된_날부터_채운다() {
        assertThat(backfillService.backfill(storeId, TODAY, 30)).isEqualTo(30);

        assertThat(AI.calls.get()).isEqualTo(30);
        assertThat(targetFroms().getFirst()).isEqualTo("2026-09-04");
        assertThat(targetFroms().getLast()).isEqualTo("2026-10-03");
    }

    @Test
    void AI_서비스가_멈추면_그_회차는_멈추고_다음_회차에_이어서_채운다() {
        AtomicInteger n = new AtomicInteger();
        AI.responder.set(body -> {
            int call = n.incrementAndGet();
            return call >= 3 && call <= 5 ? new FakeAiService.Reply(503, "{\"code\":\"MODEL_UNAVAILABLE\",\"message\":\"테스트\"}")
                    : ForecastTestData.okResponse(body);
        });

        assertThat(backfillService.backfill(storeId, TODAY, 5)).isEqualTo(2);   // 3번째 날: 3번 시도 모두 503 → 멈춤
        assertThat(runs()).isEqualTo(2);

        AI.reset();
        AI.responder.set(ForecastTestData::okResponse);
        assertThat(backfillService.backfill(storeId, TODAY, 5)).isEqualTo(5);
        assertThat(targetFroms().getFirst()).isEqualTo("2026-09-06");   // 저장된 09-04 · 09-05 다음부터
        assertThat(runs()).isEqualTo(7);
    }

    List<String> targetFroms() {
        return AI.bodies.stream().map(b -> JSON.readTree(b).get("targetFrom").asString()).toList();
    }

    int runs() {
        return jdbc.queryForObject("SELECT count(DISTINCT data_as_of) FROM demand_forecast WHERE store_id = ?", Integer.class, storeId);
    }

    /** 기준일 startDay 실행 하나 (dataAsOf = 그날 04:00) */
    void saveRun(LocalDate startDay) {
        jdbc.update("""
                INSERT INTO demand_forecast (store_id, menu_id, target_date, predicted_qty, lower_qty, upper_qty, model_version, data_as_of)
                VALUES (?, ?, ?, 3, 1, 5, 'lgbm-v2', ?)
                """, storeId, latteId, Date.valueOf(startDay), Timestamp.from(startDay.atTime(4, 0).atZone(KST).toInstant()));
    }
}
