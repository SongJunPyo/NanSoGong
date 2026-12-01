package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.AgentForecastService.DayForecast;
import com.nansogong.service.AgentForecastService.ForecastResponse;
import com.nansogong.service.AgentForecastService.MenuForecast;
import com.nansogong.service.AgentForecastService.SaveOutcome;
import com.nansogong.service.AgentForecastService.SaveResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AgentForecastService.saveForecasts (#93): Python /forecast 응답 검증 · 저장.
 * 요청: 라떼 · 아메리카노, 예측 기간 12-01 ~ 12-02, dataAsOf = AS_OF
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class AgentForecastSaveTest {

    static final String VERSION = "placeholder-ma";
    static final LocalDate FROM = LocalDate.of(2026, 12, 1);
    static final LocalDate TO = LocalDate.of(2026, 12, 2);
    static final Instant AS_OF = Instant.parse("2026-11-30T18:00:00Z");

    @Autowired AgentForecastService agentForecastService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired JdbcTemplate jdbc;

    Long storeId, latteId, americanoId;

    @BeforeEach
    void setUp() {
        Long memberId = memberRepository.save(Member.create("u" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d8".formatted(memberId), "예측카페", "사장", LocalDate.of(2024, 1, 1))).getId();
        latteId = menu("라떼");
        americanoId = menu("아메리카노");
    }

    @Test
    void OK_메뉴만_새_행으로_저장하고_INSUFFICIENT_DATA_는_저장하지_않는다() {
        // 응답 버전(placeholder-ma)이 설정(demo-seasonal-v1)과 달라도 저장한다 (경고 로그만)
        // 12-02 의 "51.000" 은 끝의 0 을 빼면 소수 2자리라 받는다 (Python decimal_places=2 와 같은 기준)
        SaveResult saved = save(response(AS_OF,
                ok(latteId, day("2026-12-01", "39.50", "38.00", "41.00"), day("2026-12-02", "51.000", null, null)),
                insufficient(americanoId)));

        assertThat(saved).isEqualTo(new SaveResult(SaveOutcome.SAVED, 2));
        assertThat(jdbc.queryForList("SELECT menu_id, target_date, predicted_qty, lower_qty, upper_qty, model_version,"
                        + " drivers->>'weekday' AS weekday, data_as_of FROM demand_forecast WHERE store_id = ? ORDER BY target_date",
                storeId))
                .extracting(r -> List.of(r.get("menu_id"), r.get("target_date").toString(), r.get("predicted_qty").toString(),
                        String.valueOf(r.get("lower_qty")), String.valueOf(r.get("upper_qty")), r.get("model_version"),
                        r.get("weekday"), ((java.sql.Timestamp) r.get("data_as_of")).toInstant()))
                .containsExactly(
                        List.of(latteId, "2026-12-01", "39.50", "38.00", "41.00", VERSION, "MON", AS_OF),
                        List.of(latteId, "2026-12-02", "51.00", "null", "null", VERSION, "MON", AS_OF));
    }

    @Test
    void 같은_실행을_다시_저장하면_건너뛴다() {
        ForecastResponse r = response(AS_OF, ok(latteId, day("2026-12-01", "10.00", null, null), day("2026-12-02", "11.00", null, null)),
                insufficient(americanoId));
        assertThat(save(r)).isEqualTo(new SaveResult(SaveOutcome.SAVED, 2));

        assertThat(save(r)).isEqualTo(new SaveResult(SaveOutcome.ALREADY_SAVED, 0));
        assertThat(rowCount()).isEqualTo(2);
    }

    @Test
    void 모든_메뉴가_INSUFFICIENT_DATA_면_저장은_성공이고_0행() {
        assertThat(save(response(AS_OF, insufficient(latteId), insufficient(americanoId))))
                .isEqualTo(new SaveResult(SaveOutcome.SAVED, 0));
        assertThat(rowCount()).isZero();
    }

    @Test
    void dataAsOf_는_마이크로초까지_비교하고_저장한다() {
        // Java 시각은 나노초까지 있지만 Python 이 돌려줄 때 · DB 에 넣을 때 마이크로초까지만 남는다
        Instant nanos = Instant.parse("2026-11-30T18:00:00.123456789Z");
        Instant micros = Instant.parse("2026-11-30T18:00:00.123456Z");
        ForecastResponse r = response(micros, ok(latteId, day("2026-12-01", "1.00", null, null), day("2026-12-02", "2.00", null, null)),
                insufficient(americanoId));

        assertThat(agentForecastService.saveForecasts(storeId, List.of(latteId, americanoId), FROM, TO, nanos, r).savedRows()).isEqualTo(2);
        assertThat(agentForecastService.saveForecasts(storeId, List.of(latteId, americanoId), FROM, TO, nanos, r).outcome())
                .isEqualTo(SaveOutcome.ALREADY_SAVED);
        assertThat(jdbc.queryForList("SELECT DISTINCT data_as_of FROM demand_forecast WHERE store_id = ?", java.sql.Timestamp.class, storeId))
                .extracting(java.sql.Timestamp::toInstant).containsExactly(micros);
    }

    @Test
    void 계약에_어긋나면_아무것도_저장하지_않는다() {
        DayForecast d1 = day("2026-12-01", "10.00", null, null);
        DayForecast d2 = day("2026-12-02", "11.00", null, null);
        List<ForecastResponse> bad = List.of(
                response(AS_OF, ok(americanoId, d1, d2), ok(latteId, d1, d2)),                       // 메뉴 순서가 다름
                response(AS_OF, ok(latteId, d1, d2)),                                                  // 메뉴 개수가 다름
                response(AS_OF.plusSeconds(1), ok(latteId, d1, d2), insufficient(americanoId)),        // dataAsOf 가 다름
                response(AS_OF, ok(latteId, d1), insufficient(americanoId)),                           // 빠진 날
                response(AS_OF, ok(latteId, d1, d1), insufficient(americanoId)),                       // 겹친 날
                response(AS_OF, ok(latteId, d1, day("2026-12-03", "1.00", null, null)), insufficient(americanoId)),  // 기간 밖
                response(AS_OF, ok(latteId, d1, day("2026-12-02", "-1.00", null, null)), insufficient(americanoId)), // 음수
                response(AS_OF, ok(latteId, d1, day("2026-12-02", "10.00", "11.00", null)), insufficient(americanoId)), // 하한 > 예측
                response(AS_OF, ok(latteId, d1, day("2026-12-02", "10.00", null, "9.99")), insufficient(americanoId)),  // 상한 < 예측
                response(AS_OF, ok(latteId, d1, day("2026-12-02", "10.005", null, null)), insufficient(americanoId)),  // 소수 3자리
                response(AS_OF, ok(latteId, d1, day("2026-12-02", "100000000.00", null, null)), insufficient(americanoId)), // 정수부 9자리
                response(AS_OF, ok(latteId, d1, day("2026-12-02", "1E+2147483647", null, null)), insufficient(americanoId)), // 지수가 아주 큼
                response(AS_OF, ok(latteId, d1, d2), new MenuForecast(americanoId, "UNKNOWN", List.of())),  // 모르는 status
                response(AS_OF, ok(latteId, d1, d2), new MenuForecast(americanoId, "INSUFFICIENT_DATA", List.of(d1))),  // 부족하다면서 예측이 있음
                new ForecastResponse(VERSION, AS_OF, Arrays.asList(ok(latteId, d1, d2), null)),                 // 빈 메뉴
                response(AS_OF, ok(latteId, d1, new DayForecast(null, BigDecimal.ONE, null, null, null)), insufficient(americanoId)),  // 날짜 없음
                new ForecastResponse("x".repeat(31), AS_OF, List.of(ok(latteId, d1, d2), insufficient(americanoId))));  // 버전 30자 초과

        SaveResult rejected = new SaveResult(SaveOutcome.REJECTED, 0);
        for (ForecastResponse r : bad) {
            assertThat(save(r)).isEqualTo(rejected);
        }
        // 요청 쪽이 잘못돼도 예외 대신 거부: 날짜 순서가 거꾸로 · dataAsOf 없음 · 메뉴 목록 없음 · 겹친 메뉴
        ForecastResponse good = response(AS_OF, ok(latteId, d1, d2), insufficient(americanoId));
        assertThat(agentForecastService.saveForecasts(storeId, List.of(latteId, americanoId), TO, FROM, AS_OF, good)).isEqualTo(rejected);
        assertThat(agentForecastService.saveForecasts(storeId, List.of(latteId, americanoId), FROM, TO, null, good)).isEqualTo(rejected);
        assertThat(agentForecastService.saveForecasts(storeId, null, FROM, TO, AS_OF, good)).isEqualTo(rejected);
        assertThat(agentForecastService.saveForecasts(storeId, List.of(latteId, latteId), FROM, TO, AS_OF,
                response(AS_OF, ok(latteId, d1, d2), ok(latteId, d1, d2)))).isEqualTo(rejected);
        assertThat(rowCount()).isZero();
    }

    private SaveResult save(ForecastResponse r) {
        return agentForecastService.saveForecasts(storeId, List.of(latteId, americanoId), FROM, TO, AS_OF, r);
    }

    private int rowCount() {
        return jdbc.queryForObject("SELECT count(*) FROM demand_forecast WHERE store_id = ?", Integer.class, storeId);
    }

    private static ForecastResponse response(Instant dataAsOf, MenuForecast... menus) {
        return new ForecastResponse(VERSION, dataAsOf, List.of(menus));
    }

    private static MenuForecast ok(Long menuId, DayForecast... days) {
        return new MenuForecast(menuId, "OK", List.of(days));
    }

    private static MenuForecast insufficient(Long menuId) {
        return new MenuForecast(menuId, "INSUFFICIENT_DATA", List.of());
    }

    private static DayForecast day(String date, String predicted, String lower, String upper) {
        return new DayForecast(LocalDate.parse(date), new BigDecimal(predicted), lower == null ? null : new BigDecimal(lower),
                upper == null ? null : new BigDecimal(upper), Map.of("weekday", "MON"));
    }

    private Long menu(String name) {
        return menuRepository.save(Menu.create(storeId, name, "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
    }
}
