package com.nansogong.contract;

import com.nansogong.TestcontainersConfig;
import com.nansogong.service.AgentForecastClient.ForecastRequest;
import com.nansogong.service.AgentForecastService.DayForecast;
import com.nansogong.service.AgentForecastService.ForecastResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 수요예측 API 계약 (#93): contracts/forecast/*.json 예시와 Java 타입의 JSON 모양이 같은지 확인한다.
 * Python(ai/tests/test_forecast_models.py)도 같은 파일로 검증하므로, 칸 이름이 바뀌면 여기서 먼저 깨진다.
 * 실제 서버와 같은 JSON 설정을 쓰려고 Spring 이 만든 ObjectMapper 를 그대로 쓴다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class ForecastContractTest {

    /** gradle 테스트는 backend 폴더에서 실행된다 → 저장소 맨 위의 contracts/ */
    private static final Path DIR = Path.of("..", "contracts", "forecast");

    @Autowired ObjectMapper objectMapper;

    @Test
    void 요청_예시를_읽고_다시_내보내도_같은_모양이다() throws Exception {
        ForecastRequest request = objectMapper.readValue(read("forecast.request.json"), ForecastRequest.class);

        assertThat(request.dataAsOf()).isEqualTo(Instant.parse("2026-11-28T18:00:00Z"));   // +09:00 시각
        assertThat(request.menus()).hasSize(2);
        assertThat(request.menus().get(0).category()).isEqualTo("커피");
        assertThat(request.menus().get(0).dailySales()).hasSize(28);                 // 분석 기간 28일 (#201)
        assertThat(request.menus().get(0).dailySales().get(23).qty()).isNull();     // 11-24 기록 없음
        assertThat(request.menus().get(1).dailySales().get(23).qty()).isZero();     // 11-24 안 팔림 (null 과 다르다)
        assertThat(request.calendar()).hasSize(30);                                  // 분석 28일 + 예측 2일
        assertThat(request.calendar().get(29).schedules().get(0).type()).isEqualTo("EXAM");

        JsonNode sent = objectMapper.valueToTree(request);
        assertSameShape("request", objectMapper.readTree(read("forecast.request.json")), sent);
        // 배열은 첫 원소만 비교해서 null 인 날은 따로 본다: Python 은 qty 칸이 꼭 있어야 한다
        JsonNode noRecord = sent.get("menus").get(1).get("dailySales").get(0);
        assertThat(noRecord.has("qty")).isTrue();
        assertThat(noRecord.get("qty").isNull()).isTrue();
        // 첫날은 일정이 없어 일정 모양은 마지막 날로 본다. expectedImpact 도 null 칸으로 꼭 보낸다
        assertSameShape("request.calendar[29]", objectMapper.readTree(read("forecast.request.json")).get("calendar").get(29),
                sent.get("calendar").get(29));
    }

    @Test
    void 응답_예시를_읽는다() throws Exception {
        ForecastResponse response = objectMapper.readValue(read("forecast.response.json"), ForecastResponse.class);

        assertThat(response.modelVersion()).isEqualTo("lgbm-v2");
        assertThat(response.dataAsOf()).isEqualTo(Instant.parse("2026-11-28T18:00:00Z"));
        assertThat(response.menus()).hasSize(2);

        DayForecast first = response.menus().get(0).forecasts().get(0);
        assertThat(response.menus().get(0).status()).isEqualTo("OK");
        assertThat(first.targetDate()).isEqualTo(LocalDate.of(2026, 11, 29));
        // Python 은 Decimal 을 "39.50" 처럼 문자열로 보낸다 → BigDecimal 로 받아져야 한다
        assertThat(first.predictedQty()).isEqualByComparingTo("37.46");
        assertThat(first.lowerQty()).isEqualByComparingTo("22.57");
        assertThat(first.upperQty()).isEqualByComparingTo("55.62");
        // drivers 는 JSONB 로 그대로 저장한다. 안쪽 객체(factors) · 목록(scheduleIds)도 읽혀야 한다
        assertThat(first.drivers()).containsEntry("method", "MODEL").containsEntry("trainedUntil", "2026-11-23")
                .containsEntry("scheduleIds", List.of()).containsKey("factors");
        assertThat(response.menus().get(0).forecasts().get(1).drivers()).containsEntry("scheduleIds", List.of(12));

        assertThat(response.menus().get(1).status()).isEqualTo("INSUFFICIENT_DATA");
        assertThat(response.menus().get(1).forecasts()).isEmpty();
        // 응답은 Spring 이 받기만 해서 다시 내보낸 모양은 비교하지 않는다 (Java 는 수량을 숫자로 내보낸다)
    }

    private String read(String name) throws Exception {
        return Files.readString(DIR.resolve(name));
    }

    /**
     * 칸 이름과 값의 종류(숫자 · 글자 · 참거짓 · 객체 · 배열)가 같은지 본다. 값 자체는 비교하지 않는다.
     * null 인 칸은 키가 있는지만 본다. 배열은 첫 원소끼리 비교한다.
     */
    private void assertSameShape(String where, JsonNode expected, JsonNode actual) {
        if (expected.isObject()) {
            assertThat(actual.isObject()).as(where + " 는 객체").isTrue();
            assertThat(keys(actual)).as(where + " 의 칸 이름").isEqualTo(keys(expected));
            for (String key : keys(expected)) {
                JsonNode e = expected.get(key);
                JsonNode a = actual.get(key);
                if (!e.isNull() && !a.isNull()) {
                    assertSameShape(where + "." + key, e, a);
                }
            }
        } else if (expected.isArray()) {
            assertThat(actual.isArray()).as(where + " 는 배열").isTrue();
            if (!expected.isEmpty() && !actual.isEmpty()) {
                assertSameShape(where + "[0]", expected.get(0), actual.get(0));
            }
        } else {
            assertThat(actual.getNodeType()).as(where + " 의 값 종류").isEqualTo(expected.getNodeType());
        }
    }

    private Set<String> keys(JsonNode node) {
        return node.properties().stream().map(Map.Entry::getKey).collect(Collectors.toSet());
    }
}
