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
import com.nansogong.service.AgentForecastInputService.ForecastMenu;
import com.nansogong.service.AgentForecastJob;
import com.nansogong.service.AgentForecastRunService;
import com.nansogong.service.AgentForecastRunService.RunAllResult;
import com.nansogong.service.AgentForecastRunService.RunOutcome;
import com.nansogong.service.AgentForecastRunService.RunResult;
import net.javacrumbs.shedlock.core.LockProvider;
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
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 한 매장 수요 예측 실행 (#93 · #100) 흐름: 판매(SQL) → 입력 집계 → 가짜 Python /forecast → 검증 · 저장.
 *
 * 지금 = 한국 12-02 12:00, POS 마지막 동기화 = 한국 12-02 10:00, 판매 수집 완료일 = 12-01 → 분석 11-04 ~ 12-01, 예측 12-02 ~ 12-15
 * 라떼(L1): 11-01 1잔(기간 전), 11-20 3잔 / 케이크(C1): 11-25 2개가 첫 판매 / X: 연결 안 된 코드 5개
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class AgentForecastRunFlowTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FakeAiService AI = new FakeAiService();
    static final Instant NOW = Instant.parse("2026-12-02T03:00:00Z");
    static final LocalDate TARGET_FROM = LocalDate.of(2026, 12, 2), TARGET_TO = LocalDate.of(2026, 12, 15);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.ai-service.base-url", AI::baseUrl);
        registry.add("app.ai-service.token", () -> "test-ai-service-token");
    }

    @AfterAll
    static void stop() {
        AI.stop();
    }

    @Autowired AgentForecastRunService runService;
    @Autowired AppProperties props;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired PosMenuMappingRepository mappingRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired LockProvider lockProvider;

    Long storeId, posId, latteId, cakeId;
    List<ForecastMenu> menus;

    @BeforeEach
    void setUp() {
        AI.reset();
        storeId = newStore();
        posId = newPos(storeId, Instant.parse("2026-12-02T01:00:00Z"), "2026-12-01");
        latteId = menu("라떼", "커피");
        cakeId = menu("케이크", "디저트");
        map("L1", latteId);
        map("C1", cakeId);
        menus = List.of(new ForecastMenu(latteId, "커피"), new ForecastMenu(cakeId, "디저트"));

        sale("O1", "2026-11-01T10:00:00+09:00", "L1", 1);
        sale("O2", "2026-11-20T10:00:00+09:00", "L1", 3);
        sale("O3", "2026-11-25T10:00:00+09:00", "C1", 2);
        sale("O4", "2026-11-20T11:00:00+09:00", "X", 5);
    }

    @Test
    void 판매를_집계해_보내고_OK_메뉴만_저장한다() {
        AI.replies.add(new FakeAiService.Reply(200, response(NOW, true)));

        RunResult result = runService.run(storeId, menus, List.of("mon"), NOW);

        assertThat(result).isEqualTo(new RunResult(RunOutcome.SAVED, 14, null));
        assertThat(AI.calls.get()).isEqualTo(1);
        JsonNode sent = JSON.readTree(AI.bodies.getFirst());
        assertThat(sent.get("historyFrom").asString()).isEqualTo("2026-11-04");
        assertThat(sent.get("historyTo").asString()).isEqualTo("2026-12-01");
        assertThat(sent.get("targetFrom").asString()).isEqualTo("2026-12-02");
        assertThat(sent.get("targetTo").asString()).isEqualTo("2026-12-15");
        JsonNode latte = sent.get("menus").get(0);
        assertThat(qty(latte, "2026-11-04")).isEqualTo("0");    // 기간 전에 팔림 → 첫날부터 0
        assertThat(qty(latte, "2026-11-20")).isEqualTo("3");    // 연결 안 된 X 는 세지 않음
        JsonNode cake = sent.get("menus").get(1);
        assertThat(cake.get("category").asString()).isEqualTo("디저트");
        assertThat(qty(cake, "2026-11-24")).isEqualTo("null");  // 첫 판매 전
        assertThat(qty(cake, "2026-11-25")).isEqualTo("2");
        assertThat(sent.get("calendar").get(5).get("closed").asBoolean()).isTrue();   // 11-09 월요일
        assertThat(rows(latteId)).isEqualTo(14);
        assertThat(rows(cakeId)).isZero();   // INSUFFICIENT_DATA
    }

    @Test
    void 모든_메뉴가_INSUFFICIENT_DATA_면_저장하지_않는다() {
        AI.replies.add(new FakeAiService.Reply(200, response(NOW, false)));

        assertThat(runService.run(storeId, menus, List.of(), NOW)).isEqualTo(new RunResult(RunOutcome.SAVED, 0, null));
        assertThat(rows(latteId) + rows(cakeId)).isZero();
    }

    @Test
    void 서버_오류는_다시_시도해서_저장한다() {
        AI.reply(500, "FORECAST_FAILED");
        AI.replies.add(new FakeAiService.Reply(200, response(NOW, true)));

        assertThat(runService.run(storeId, menus, List.of(), NOW).outcome()).isEqualTo(RunOutcome.SAVED);
        assertThat(AI.calls.get()).isEqualTo(2);
        assertThat(rows(latteId)).isEqualTo(14);
    }

    @Test
    void 요청_오류는_다시_시도하지_않고_마지막_예측을_유지한다() {
        AI.replies.add(new FakeAiService.Reply(200, response(NOW, true)));
        runService.run(storeId, menus, List.of(), NOW);
        AI.reset();
        AI.reply(400, "INVALID_REQUEST");

        RunResult result = runService.run(storeId, menus, List.of(), NOW.plusSeconds(3600));

        assertThat(result).isEqualTo(new RunResult(RunOutcome.CALL_FAILED, 0, "INVALID_REQUEST"));
        assertThat(AI.calls.get()).isEqualTo(1);
        assertThat(rows(latteId)).isEqualTo(14);
    }

    @Test
    void 계약에_어긋난_응답은_저장하지_않고_마지막_예측을_유지한다() {
        AI.replies.add(new FakeAiService.Reply(200, response(NOW, true)));
        runService.run(storeId, menus, List.of(), NOW);
        Instant later = NOW.plusSeconds(3600);
        AI.replies.add(new FakeAiService.Reply(200, response(NOW, true)));   // dataAsOf 가 요청(later)과 다름

        assertThat(runService.run(storeId, menus, List.of(), later)).isEqualTo(new RunResult(RunOutcome.REJECTED, 0, null));
        assertThat(rows(latteId)).isEqualTo(14);
    }

    @Test
    void 계속_실패하면_정해진_횟수만_부르고_저장하지_않는다() {
        AI.reply(503, "FORECAST_NOT_READY");
        AI.reply(503, "FORECAST_NOT_READY");
        AI.reply(503, "FORECAST_NOT_READY");

        RunResult result = runService.run(storeId, menus, List.of(), NOW);

        assertThat(result).isEqualTo(new RunResult(RunOutcome.CALL_FAILED, 0, "FORECAST_NOT_READY"));
        assertThat(AI.calls.get()).isEqualTo(3);
        assertThat(rows(latteId)).isZero();
    }

    @Test
    void 같은_실행을_다시_하면_건너뛴다() {
        AI.replies.add(new FakeAiService.Reply(200, response(NOW, true)));
        AI.replies.add(new FakeAiService.Reply(200, response(NOW, true)));
        runService.run(storeId, menus, List.of(), NOW);

        assertThat(runService.run(storeId, menus, List.of(), NOW).outcome()).isEqualTo(RunOutcome.ALREADY_SAVED);
        assertThat(rows(latteId)).isEqualTo(14);
    }

    @Test
    void 판매를_받은_적_없는_매장은_부르지_않는다() {
        Long newStoreId = newStore();
        newPos(newStoreId, null, "2026-12-01");

        assertThat(runService.run(newStoreId, menus, List.of(), NOW).outcome()).isEqualTo(RunOutcome.NO_REQUEST);
        assertThat(AI.calls.get()).isZero();
    }

    @Test
    void 완료일이_동기화_전날보다_이르면_완료일까지만_보낸다() {
        jdbc.update("""
                UPDATE integration SET sync_state = '{"order":{"completeThrough":"2026-11-30"}}'::jsonb WHERE integration_id = ?
                """, posId);
        AI.reply(400, "INVALID_REQUEST");   // 보낸 요청만 본다

        runService.run(storeId, menus, List.of(), NOW);

        JsonNode sent = JSON.readTree(AI.bodies.getFirst());
        assertThat(sent.get("historyFrom").asString()).isEqualTo("2026-11-03");
        assertThat(sent.get("historyTo").asString()).isEqualTo("2026-11-30");
        assertThat(sent.get("targetTo").asString()).isEqualTo("2026-12-14");
    }

    @Test
    void 판매_수집_완료일을_모르는_매장은_부르지_않는다() {
        Long newStoreId = newStore();
        newPos(newStoreId, Instant.parse("2026-12-02T01:00:00Z"), null);

        assertThat(runService.run(newStoreId, menus, List.of(), NOW).outcome()).isEqualTo(RunOutcome.NO_REQUEST);
        assertThat(AI.calls.get()).isZero();
    }

    @Test
    void 같은_회차를_다시_돌려도_잠금이_남아_있어_한_번만_돈다() {
        // 실제 runAll 은 같은 DB 의 다른 테스트 매장까지 돌아서, 여기서는 잠금만 본다 (runAll 은 AgentForecastRunServiceTest)
        AgentForecastRunService fake = mock(AgentForecastRunService.class);
        when(fake.runAll(any())).thenReturn(new RunAllResult(1, 1, 0));
        String lock = "agentForecastTest-" + UUID.randomUUID();

        assertThat(new AgentForecastJob(fake, lockProvider, lock).runLocked()).contains(new RunAllResult(1, 1, 0));
        assertThat(new AgentForecastJob(fake, lockProvider, lock).runLocked()).isEmpty();   // 일이 일찍 끝나도 잠금 유지
        verify(fake, times(1)).runAll(any());
    }

    /** 라떼 = latteOk 면 예측 기간 14일 OK, 아니면 INSUFFICIENT_DATA. 케이크는 늘 INSUFFICIENT_DATA */
    String response(Instant dataAsOf, boolean latteOk) {
        String days = TARGET_FROM.datesUntil(TARGET_TO.plusDays(1))
                .map(d -> """
                        {"targetDate":"%s","predictedQty":"3.00","lowerQty":"1.00","upperQty":"5.00","drivers":{"method":"MODEL"}}"""
                        .formatted(d))
                .collect(Collectors.joining(","));
        String latte = latteOk
                ? """
                  {"menuId":%d,"status":"OK","forecasts":[%s]}""".formatted(latteId, days)
                : """
                  {"menuId":%d,"status":"INSUFFICIENT_DATA","forecasts":[]}""".formatted(latteId);
        return """
                {"modelVersion":"%s","dataAsOf":"%s","menus":[%s,{"menuId":%d,"status":"INSUFFICIENT_DATA","forecasts":[]}]}"""
                .formatted(props.forecast().modelVersion(), dataAsOf, latte, cakeId);
    }

    static String qty(JsonNode menu, String date) {
        for (JsonNode day : menu.get("dailySales")) {
            if (day.get("date").asString().equals(date)) {
                return day.get("qty").toString();
            }
        }
        throw new AssertionError("날짜 없음: " + date);
    }

    int rows(Long menuId) {
        return jdbc.queryForObject("SELECT count(*) FROM demand_forecast WHERE menu_id = ?", Integer.class, menuId);
    }

    Long newStore() {
        Long memberId = memberRepository.save(Member.create("f" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        return storeRepository.save(Store.create(memberId, "%09d7".formatted(memberId), "예측카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    /**
     * completeThrough = 판매 수집 완료일 (sync_state.order.completeThrough). null 이면 넣지 않는다 (완료일 모름).
     * IntegrationService 가 실제 시계로 오늘 · 미래 완료일을 걸러서, 실제 오늘보다 앞선 날짜만 읽힌다
     */
    Long newPos(Long store, Instant lastSyncedAt, String completeThrough) {
        return jdbc.queryForObject("""
                INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at, last_synced_at, sync_state)
                VALUES (?, 'TOSS_PLACE', 'CONNECTED', ?, 'test/ref', ?, ?, ?::jsonb) RETURNING integration_id
                """, Long.class, store, "TP-" + UUID.randomUUID(), Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")),
                lastSyncedAt == null ? null : Timestamp.from(lastSyncedAt),
                completeThrough == null ? "{}" : "{\"order\":{\"completeThrough\":\"%s\"}}".formatted(completeThrough));
    }

    Long menu(String name, String category) {
        return menuRepository.save(Menu.create(storeId, name, category, new BigDecimal("5000"), MenuSource.POS)).getId();
    }

    void map(String code, Long menuId) {
        PosMenuMapping m = PosMenuMapping.unmapped(storeId, posId, code, "", code);
        m.mapTo(menuId);
        mappingRepository.save(m);
    }

    /** 주문 1건 · 줄 1개, 단가 5000. 영업일은 주문 시각의 한국 날짜 */
    void sale(String externalId, String orderedAt, String code, int quantity) {
        OffsetDateTime ordered = OffsetDateTime.parse(orderedAt);
        BigDecimal amount = BigDecimal.valueOf(5000L * quantity);
        Long orderId = jdbc.queryForObject("""
                INSERT INTO sales_order (store_id, integration_id, external_order_id, ordered_at, business_date, total_amount,
                                         discount_amount, status, received_at, raw_payload)
                VALUES (?, ?, ?, ?, ?, ?, 0, 'COMPLETED', ?, '{}'::jsonb) RETURNING sales_order_id
                """, Long.class, storeId, posId, externalId, Timestamp.from(ordered.toInstant()),
                Date.valueOf(ordered.atZoneSameInstant(KST).toLocalDate()), amount, Timestamp.from(ordered.toInstant()));
        jdbc.update("""
                INSERT INTO sales_order_item (store_id, sales_order_id, line_no, pos_menu_code, menu_name, quantity, canceled_quantity,
                                              unit_price, discount_amount, amount)
                VALUES (?, ?, 1, ?, ?, ?, 0, 5000, 0, ?)
                """, storeId, orderId, code, code, quantity, amount);
    }
}
