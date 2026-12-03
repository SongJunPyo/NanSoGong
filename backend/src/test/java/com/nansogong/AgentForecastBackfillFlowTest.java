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
import java.time.Clock;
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

    @Test
    void 매일_작업이_만든_실행도_그날_실행으로_보고_데모_예측은_세지_않는다() {
        // 매일 04시 작업은 dataAsOf 를 실제 실행 시각(04:00 이후)으로 저장한다
        saveRun(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 11, 30).atTime(4, 0, 7).atZone(KST).toInstant(), "lgbm-v2");
        // 데모 데이터(90_forecast.sql)의 예측은 Python 실행이 아니다: 백필이 채워야 한다
        saveRun(LocalDate.of(2026, 11, 29), LocalDate.of(2026, 11, 29).atTime(5, 0).atZone(KST).toInstant(), "demo-seasonal-v1");

        backfillService.backfill(storeId, TODAY, 200);

        assertThat(AI.calls.get()).isEqualTo(90);
        assertThat(targetFroms()).doesNotContain("2026-11-30").contains("2026-11-29");
    }

    @Test
    void 오늘_04시_전에는_오늘_기준일을_만들지_않는다() {
        backfillService.backfillAll(Clock.fixed(TODAY.atTime(3, 0).atZone(KST).toInstant(), KST));

        List<String> mine = targetFromsOf(storeId);
        assertThat(mine).doesNotContain("2026-12-03").contains("2026-12-02", "2026-09-03");
        assertThat(mine).hasSize(91);   // 12-02 기준 91일 (09-03 ~ 12-02)
    }

    @Test
    void AI_서비스에_닿지_않으면_회차_전체를_멈춘다() {
        // 두 번째 매장도 판매가 있다. 첫 매장에서 Python 이 응답하지 않으면(5xx 본문 없음 = AI_SERVICE_UNAVAILABLE) 다음 매장은 부르지 않는다
        Long other = ForecastTestData.newStore(memberRepository, storeRepository);
        Long otherPos = ForecastTestData.newPos(jdbc, other, java.time.Instant.parse("2026-12-02T01:00:00Z"));
        Long otherLatte = menuRepository.save(Menu.create(other, "라떼", "커피", new BigDecimal("5000"), MenuSource.POS)).getId();
        PosMenuMapping m = PosMenuMapping.unmapped(other, otherPos, "L1", "", "L1");
        m.mapTo(otherLatte);
        mappingRepository.save(m);
        LocalDate.of(2026, 7, 1).datesUntil(LocalDate.of(2026, 12, 2))
                .forEach(d -> ForecastTestData.sale(jdbc, other, otherPos, "P" + d, d.atTime(10, 0).atZone(KST).toOffsetDateTime(), "L1", 1));
        AI.responder.set(body -> new FakeAiService.Reply(502, "bad gateway"));

        backfillService.backfillAll(Clock.fixed(TODAY.atTime(12, 0).atZone(KST).toInstant(), KST));

        assertThat(AI.calls.get()).isEqualTo(3);   // 첫 매장 첫 기준일 3번 시도 뒤 멈춤
    }

    List<String> targetFromsOf(Long store) {
        return AI.bodies.stream().map(JSON::readTree).filter(b -> b.get("storeId").asLong() == store)
                .map(b -> b.get("targetFrom").asString()).toList();
    }

    List<String> targetFroms() {
        return AI.bodies.stream().map(b -> JSON.readTree(b).get("targetFrom").asString()).toList();
    }

    int runs() {
        return jdbc.queryForObject("SELECT count(DISTINCT data_as_of) FROM demand_forecast WHERE store_id = ?", Integer.class, storeId);
    }

    /** 기준일 startDay 실행 하나 (dataAsOf = 그날 04:00) */
    void saveRun(LocalDate startDay) {
        saveRun(startDay, startDay.atTime(4, 0).atZone(KST).toInstant(), "lgbm-v2");
    }

    void saveRun(LocalDate startDay, java.time.Instant dataAsOf, String version) {
        jdbc.update("""
                INSERT INTO demand_forecast (store_id, menu_id, target_date, predicted_qty, lower_qty, upper_qty, model_version, data_as_of)
                VALUES (?, ?, ?, 3, 1, 5, ?, ?)
                """, storeId, latteId, Date.valueOf(startDay), version, Timestamp.from(dataAsOf));
    }
}
