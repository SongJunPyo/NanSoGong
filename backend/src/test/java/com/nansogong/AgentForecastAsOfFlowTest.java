package com.nansogong;

import com.nansogong.common.AppProperties;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.AgentForecastInputService;
import com.nansogong.service.AgentForecastInputService.ForecastMenu;
import com.nansogong.service.AgentForecastRunService;
import com.nansogong.service.AgentForecastRunService.RunOutcome;
import com.nansogong.service.AgentForecastService;
import com.nansogong.service.AgentForecastService.DailyForecast;
import com.nansogong.service.AgentForecastClient.ForecastRequest;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 기준일을 정한 수요 예측 실행 · 조회 (#356, #327 오차 표본용).
 * 라떼를 2026-10-20 ~ 12-01 날마다 1잔 판다. POS 마지막 동기화 12-02, 판매 수집 완료일 12-01.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class AgentForecastAsOfFlowTest {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final FakeAiService AI = new FakeAiService();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.ai-service.base-url", AI::baseUrl);
        registry.add("app.ai-service.token", () -> "test-ai-service-token");
    }

    @AfterAll
    static void stop() {
        AI.stop();
    }

    @Autowired AgentForecastInputService inputService;
    @Autowired AgentForecastRunService runService;
    @Autowired AgentForecastService forecastService;
    @Autowired AppProperties props;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired PosMenuMappingRepository mappingRepository;
    @Autowired JdbcTemplate jdbc;

    Long storeId, posId, latteId;
    List<ForecastMenu> menus;

    @BeforeEach
    void setUp() {
        AI.reset();
        storeId = ForecastTestData.newStore(memberRepository, storeRepository);
        posId = ForecastTestData.newPos(jdbc, storeId, Instant.parse("2026-12-02T01:00:00Z"));
        latteId = menuRepository.save(Menu.create(storeId, "라떼", "커피", new BigDecimal("5000"), MenuSource.POS)).getId();
        PosMenuMapping m = PosMenuMapping.unmapped(storeId, posId, "L1", "", "L1");
        m.mapTo(latteId);
        mappingRepository.save(m);
        menus = List.of(new ForecastMenu(latteId, "커피"));
        LocalDate.of(2026, 10, 20).datesUntil(LocalDate.of(2026, 12, 2))
                .forEach(d -> ForecastTestData.sale(jdbc, storeId, posId, "O" + d, d.atTime(10, 0).atZone(KST).toOffsetDateTime(), "L1", 1));
    }

    @Test
    void 기준일_요청은_전날까지_28일을_보내고_그날부터_14일을_예측한다() {
        ForecastRequest request = inputService.buildAsOf(storeId, menus, List.of(), LocalDate.of(2026, 11, 20)).orElseThrow();

        assertThat(request.historyFrom()).isEqualTo(LocalDate.of(2026, 10, 23));
        assertThat(request.historyTo()).isEqualTo(LocalDate.of(2026, 11, 19));
        assertThat(request.targetFrom()).isEqualTo(LocalDate.of(2026, 11, 20));
        assertThat(request.targetTo()).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(request.dataAsOf()).isEqualTo(OffsetDateTime.parse("2026-11-20T04:00:00+09:00").toInstant());
        assertThat(request.menus().getFirst().dailySales()).hasSize(28)
                .allSatisfy(day -> assertThat(day.qty()).isEqualTo(1));
    }

    @Test
    void 판매_기록이_시작되기_전_기준일은_요청을_만들지_않는다() {
        assertThat(inputService.buildAsOf(storeId, menus, List.of(), LocalDate.of(2026, 10, 1))).isEmpty();
    }

    @Test
    void 받은_날이_14일이_안_되는_기준일은_요청을_만들지_않는다() {
        // 첫 판매 10-20 → 11-02 기준이면 받은 날 13일 (Python 이 INSUFFICIENT_DATA 로 답해 저장되지 않고, 백필이 매시간 다시 부르게 된다)
        assertThat(inputService.buildAsOf(storeId, menus, List.of(), LocalDate.of(2026, 11, 2))).isEmpty();
        assertThat(inputService.buildAsOf(storeId, menus, List.of(), LocalDate.of(2026, 11, 3))).isPresent();
        // 수집 완료일(12-01) 뒤라 받은 날이 14일이 안 된다: 12-16 기준 → 분석 11-18 ~ 12-15 중 완료 11-18 ~ 12-01 = 14일
        assertThat(inputService.buildAsOf(storeId, menus, List.of(), LocalDate.of(2026, 12, 16))).isPresent();
        assertThat(inputService.buildAsOf(storeId, menus, List.of(), LocalDate.of(2026, 12, 17))).isEmpty();
    }

    @Test
    void 판매는_있지만_기록_14일인_메뉴가_없으면_요청을_만들지_않는다() {
        // 매장은 POS 판매를 오래 받았지만 기본 메뉴에 연결되지 않은 코드뿐이다: Python 이 모든 메뉴를 INSUFFICIENT_DATA 로 답해
        // 0행 저장 → 빈 기준일로 남아 백필이 매시간 다시 부르게 된다 (#383 리뷰)
        Long store = ForecastTestData.newStore(memberRepository, storeRepository);
        Long pos = ForecastTestData.newPos(jdbc, store, Instant.parse("2026-12-02T01:00:00Z"));
        Long americano = menuRepository.save(Menu.create(store, "아메리카노", "커피", new BigDecimal("4000"), MenuSource.POS)).getId();
        LocalDate.of(2026, 10, 1).datesUntil(LocalDate.of(2026, 12, 2))
                .forEach(d -> ForecastTestData.sale(jdbc, store, pos, "X" + d, d.atTime(10, 0).atZone(KST).toOffsetDateTime(), "X1", 1));

        assertThat(inputService.buildAsOf(store, List.of(new ForecastMenu(americano, "커피")), List.of(), LocalDate.of(2026, 11, 20))).isEmpty();

        // 연결하면 그 코드의 지난 판매가 메뉴 기록이 된다 → 요청을 만든다
        PosMenuMapping m = PosMenuMapping.unmapped(store, pos, "X1", "", "X1");
        m.mapTo(americano);
        mappingRepository.save(m);
        assertThat(inputService.buildAsOf(store, List.of(new ForecastMenu(americano, "커피")), List.of(), LocalDate.of(2026, 11, 20))).isPresent();
    }

    @Test
    void 기준일_실행은_그날_04시를_dataAsOf_로_저장한다() {
        AI.responder.set(ForecastTestData::okResponse);

        AgentForecastRunService.RunResult result = runService.runAsOf(storeId, menus, List.of(), LocalDate.of(2026, 11, 20));

        assertThat(result.outcome()).isEqualTo(RunOutcome.SAVED);
        assertThat(result.savedRows()).isEqualTo(14);
        Timestamp asOf = jdbc.queryForObject("SELECT DISTINCT data_as_of FROM demand_forecast WHERE menu_id = ?", Timestamp.class, latteId);
        assertThat(asOf.toInstant()).isEqualTo(OffsetDateTime.parse("2026-11-20T04:00:00+09:00").toInstant());
    }

    @Test
    void 시작일마다_그날_이전_가장_늦은_실행의_14일_예측을_준다() {
        run(LocalDate.of(2026, 11, 19), "1.00");
        run(LocalDate.of(2026, 11, 20), "2.00");
        run(LocalDate.of(2026, 11, 21), "3.00");

        Map<LocalDate, List<DailyForecast>> byStart =
                forecastService.forecastsByStartDay(storeId, List.of(latteId), LocalDate.of(2026, 11, 18), LocalDate.of(2026, 11, 21));

        assertThat(byStart).doesNotContainKey(LocalDate.of(2026, 11, 18));
        assertThat(byStart.get(LocalDate.of(2026, 11, 19))).hasSize(14)
                .allSatisfy(f -> assertThat(f.predictedQty()).isEqualByComparingTo("1"));
        assertThat(byStart.get(LocalDate.of(2026, 11, 20))).hasSize(14)
                .allSatisfy(f -> assertThat(f.predictedQty()).isEqualByComparingTo("2"));
        List<DailyForecast> from21 = byStart.get(LocalDate.of(2026, 11, 21));
        assertThat(from21).hasSize(14).allSatisfy(f -> assertThat(f.predictedQty()).isEqualByComparingTo("3"));
        assertThat(from21.getFirst().targetDate()).isEqualTo(LocalDate.of(2026, 11, 21));
        assertThat(from21.getLast().targetDate()).isEqualTo(LocalDate.of(2026, 12, 4));
    }

    /** 기준일 startDay 실행 하나를 직접 저장한다 (dataAsOf = 그날 04:00, 14일 모두 qty) */
    @Test
    void 메뉴별_최근_판매는_첫_판매일과_하루_최대_판매량을_준다() {
        // 밤라떼: 11월 29일 3잔, 12월 1일 2잔 + 3잔 (주문 두 건) → 하루 최대 5잔. 라떼는 기간 전부터 하루 1잔
        Long bam = menuRepository.save(Menu.create(storeId, "밤라떼", "커피", new BigDecimal("5500"), MenuSource.MANUAL)).getId();
        PosMenuMapping m = PosMenuMapping.unmapped(storeId, posId, "B1", "", "B1");
        m.mapTo(bam);
        mappingRepository.save(m);
        ForecastTestData.sale(jdbc, storeId, posId, "B-1129", LocalDate.of(2026, 11, 29).atTime(10, 0).atZone(KST).toOffsetDateTime(), "B1", 3);
        ForecastTestData.sale(jdbc, storeId, posId, "B-1201a", LocalDate.of(2026, 12, 1).atTime(10, 0).atZone(KST).toOffsetDateTime(), "B1", 2);
        ForecastTestData.sale(jdbc, storeId, posId, "B-1201b", LocalDate.of(2026, 12, 1).atTime(15, 0).atZone(KST).toOffsetDateTime(), "B1", 3);
        Long unsold = menuRepository.save(Menu.create(storeId, "새메뉴", "커피", new BigDecimal("5000"), MenuSource.MANUAL)).getId();

        Map<Long, AgentForecastInputService.MenuRecentSales> recent = inputService.recentSales(storeId, List.of(latteId, bam, unsold),
                LocalDate.of(2026, 11, 18), LocalDate.of(2026, 12, 1));

        assertThat(recent.get(bam)).isEqualTo(new AgentForecastInputService.MenuRecentSales(LocalDate.of(2026, 11, 29), false, 5));
        assertThat(recent.get(latteId)).isEqualTo(new AgentForecastInputService.MenuRecentSales(null, true, 1));   // 기간 전부터 팔렸다
        assertThat(recent).doesNotContainKey(unsold);   // 팔린 적 없는 메뉴는 빠진다
    }

    void run(LocalDate startDay, String qty) {
        Instant asOf = startDay.atTime(4, 0).atZone(KST).toInstant();
        startDay.datesUntil(startDay.plusDays(14)).forEach(d -> jdbc.update("""
                INSERT INTO demand_forecast (store_id, menu_id, target_date, predicted_qty, lower_qty, upper_qty, model_version, data_as_of)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, storeId, latteId, Date.valueOf(d), new BigDecimal(qty), new BigDecimal(qty), new BigDecimal(qty),
                props.forecast().modelVersion(), Timestamp.from(asOf)));
    }

    /** 수요 예측 흐름 테스트가 같이 쓰는 준비 · 가짜 응답 */
    static final class ForecastTestData {

        static Long newStore(MemberRepository members, StoreRepository stores) {
            Long memberId = members.save(Member.create("f" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
            return stores.save(Store.create(memberId, "%09d7".formatted(memberId), "예측카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        }

        static Long newPos(JdbcTemplate jdbc, Long store, Instant lastSyncedAt) {
            return jdbc.queryForObject("""
                    INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at, last_synced_at, sync_state)
                    VALUES (?, 'TOSS_PLACE', 'CONNECTED', ?, 'test/ref', ?, ?, '{"order":{"completeThrough":"2026-12-01"}}'::jsonb)
                    RETURNING integration_id
                    """, Long.class, store, "TP-" + UUID.randomUUID(), Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")),
                    Timestamp.from(lastSyncedAt));
        }

        /** 주문 1건 · 줄 1개, 단가 5000. 영업일은 주문 시각의 한국 날짜 */
        static void sale(JdbcTemplate jdbc, Long store, Long pos, String externalId, OffsetDateTime ordered, String code, int quantity) {
            BigDecimal amount = BigDecimal.valueOf(5000L * quantity);
            Long orderId = jdbc.queryForObject("""
                    INSERT INTO sales_order (store_id, integration_id, external_order_id, ordered_at, business_date, total_amount,
                                             discount_amount, status, received_at, raw_payload)
                    VALUES (?, ?, ?, ?, ?, ?, 0, 'COMPLETED', ?, '{}'::jsonb) RETURNING sales_order_id
                    """, Long.class, store, pos, externalId, Timestamp.from(ordered.toInstant()),
                    Date.valueOf(ordered.atZoneSameInstant(KST).toLocalDate()), amount, Timestamp.from(ordered.toInstant()));
            jdbc.update("""
                    INSERT INTO sales_order_item (store_id, sales_order_id, line_no, pos_menu_code, menu_name, quantity, canceled_quantity,
                                                  unit_price, discount_amount, amount)
                    VALUES (?, ?, 1, ?, ?, ?, 0, 5000, 0, ?)
                    """, store, orderId, code, code, quantity, amount);
        }

        /** 요청을 그대로 받아 모든 메뉴 · 모든 예측일을 OK 3.00 으로 답한다 (버전 lgbm-v2: 실제 예측기와 같다) */
        static FakeAiService.Reply okResponse(String body) {
            JsonNode req = JSON.readTree(body);
            LocalDate from = LocalDate.parse(req.get("targetFrom").asString());
            LocalDate to = LocalDate.parse(req.get("targetTo").asString());
            String days = from.datesUntil(to.plusDays(1))
                    .map(d -> """
                            {"targetDate":"%s","predictedQty":"3.00","lowerQty":"1.00","upperQty":"5.00","drivers":{"method":"MODEL"}}"""
                            .formatted(d))
                    .collect(Collectors.joining(","));
            String menus = StreamSupport.stream(req.get("menus").spliterator(), false)
                    .map(m -> """
                            {"menuId":%d,"status":"OK","forecasts":[%s]}""".formatted(m.get("menuId").asLong(), days))
                    .collect(Collectors.joining(","));
            return new FakeAiService.Reply(200, """
                    {"modelVersion":"lgbm-v2","dataAsOf":"%s","menus":[%s]}""".formatted(req.get("dataAsOf").asString(), menus));
        }
    }
}
