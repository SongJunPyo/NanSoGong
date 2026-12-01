package com.nansogong.service;

import com.nansogong.TestcontainersConfig;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.AgentForecastService.DailyForecast;
import org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AgentForecastService.dailyForecasts (#126, 재고 운영 기준 #118 용): 메뉴별 일 예측 조회.
 *
 * 라떼: 12-01 · 12-02 · 12-04 예측 (12-03 없음), 12-02 는 upper 없음, 11-30 · 12-05 는 범위 밖
 *       12-01 에는 다른 버전(other-v9) 예측도 있다
 * 아메리카노: 12-01 예측 / 요청하지 않은 메뉴(케이크): 12-01 예측 / 옆 가게 라떼: 12-01 예측
 * 모두 data_as_of = AS_OF. 설정 버전 = demo-seasonal-v1 (application.yml)
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class AgentForecastServiceTest {

    static final String VERSION = "demo-seasonal-v1";
    static final LocalDate FROM = LocalDate.of(2026, 12, 1);
    static final LocalDate TO = LocalDate.of(2026, 12, 4);
    static final Instant AS_OF = Instant.parse("2026-11-30T20:00:00Z");

    @Autowired AgentForecastService agentForecastService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired JdbcTemplate jdbc;

    Long storeId, latteId, americanoId, cakeId, otherMenuId;

    @BeforeEach
    void setUp() {
        storeId = newStore();
        Long otherStoreId = newStore();
        latteId = menu(storeId, "라떼");
        americanoId = menu(storeId, "아메리카노");
        cakeId = menu(storeId, "케이크");
        otherMenuId = menu(otherStoreId, "옆 가게 라떼");

        forecast(latteId, "2026-11-30", "30.00", "40.00", VERSION, AS_OF);
        forecast(latteId, "2026-12-01", "40.00", "50.00", VERSION, AS_OF);
        forecast(latteId, "2026-12-01", "99.00", "120.00", "other-v9", AS_OF);
        forecast(latteId, "2026-12-02", "35.50", null, VERSION, AS_OF);
        forecast(latteId, "2026-12-04", "0.00", "3.00", VERSION, AS_OF);
        forecast(latteId, "2026-12-05", "45.00", "55.00", VERSION, AS_OF);
        forecast(americanoId, "2026-12-01", "20.00", "25.00", VERSION, AS_OF);
        forecast(cakeId, "2026-12-01", "5.00", "8.00", VERSION, AS_OF);
        forecast(otherMenuId, "2026-12-01", "70.00", "80.00", VERSION, AS_OF);
    }

    @Test
    void 설정한_버전의_요청_메뉴_예측만_메뉴_날짜_순으로_준다() {
        List<DailyForecast> result = agentForecastService.dailyForecasts(storeId, List.of(americanoId, latteId, otherMenuId), FROM, TO);

        // 12-03 은 예측이 없어 빠진다 (0으로 채우지 않는다). 12-02 는 upper 가 비어 null
        assertSame(result,
                row(latteId, "2026-12-01", "40.00", "50.00", AS_OF),
                row(latteId, "2026-12-02", "35.50", null, AS_OF),
                row(latteId, "2026-12-04", "0.00", "3.00", AS_OF),
                row(americanoId, "2026-12-01", "20.00", "25.00", AS_OF));
        // 순서 보장 확인: 라떼가 아메리카노보다 먼저 만들어져 번호가 작다
        assertThat(latteId).isLessThan(americanoId);
    }

    @Test
    void 같은_날_예측이_여러_번_쌓이면_data_as_of_가_가장_늦은_것만_준다() {
        Instant later = AS_OF.plusSeconds(86_400);
        forecast(latteId, "2026-12-01", "42.00", "52.00", VERSION, later);
        forecast(latteId, "2026-12-01", "38.00", "48.00", VERSION, AS_OF.minusSeconds(86_400));
        forecast(latteId, "2026-12-01", "77.00", "88.00", "other-v9", later.plusSeconds(3_600));   // 다른 버전이 더 늦어도 영향 없음

        assertSame(agentForecastService.dailyForecasts(storeId, List.of(latteId), FROM, FROM),
                row(latteId, "2026-12-01", "42.00", "52.00", later));
    }

    @Test
    void 메뉴가_없거나_예측이_없으면_빈_목록() {
        assertThat(agentForecastService.dailyForecasts(storeId, List.of(), FROM, TO)).isEmpty();
        assertThat(agentForecastService.dailyForecasts(storeId, List.of(latteId), LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 7))).isEmpty();
    }

    // 수량은 equals 대신 compareTo 로 비교한다 (backend.md 돈 · 수량)
    private static void assertSame(List<DailyForecast> actual, DailyForecast... expected) {
        assertThat(actual).usingRecursiveFieldByFieldElementComparator(RecursiveComparisonConfiguration.builder()
                        .withComparatorForType(BigDecimal::compareTo, BigDecimal.class).build())
                .containsExactly(expected);
    }

    private DailyForecast row(Long menuId, String date, String predicted, String upper, Instant dataAsOf) {
        return new DailyForecast(menuId, LocalDate.parse(date), new BigDecimal(predicted),
                upper == null ? null : new BigDecimal(upper), VERSION, dataAsOf);
    }

    private void forecast(Long menuId, String date, String predicted, String upper, String version, Instant dataAsOf) {
        jdbc.update("INSERT INTO demand_forecast (store_id, menu_id, target_date, predicted_qty, upper_qty, model_version, data_as_of) "
                        + "SELECT store_id, ?, ?, ?, ?, ?, ? FROM menu WHERE menu_id = ?",
                menuId, LocalDate.parse(date), new BigDecimal(predicted), upper == null ? null : new BigDecimal(upper), version,
                Timestamp.from(dataAsOf), menuId);
    }

    private Long newStore() {
        Long memberId = memberRepository.save(Member.create("u" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        return storeRepository.save(Store.create(memberId, "%09d8".formatted(memberId), "예측카페", "사장", LocalDate.of(2024, 1, 1))).getId();
    }

    private Long menu(Long store, String name) {
        return menuRepository.save(Menu.create(store, name, "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
    }
}
