package com.nansogong;

import com.nansogong.common.AppProperties;
import com.nansogong.service.AgentForecastClient;
import com.nansogong.service.AgentForecastClient.CalendarDay;
import com.nansogong.service.AgentForecastClient.DailySales;
import com.nansogong.service.AgentForecastClient.DaySchedule;
import com.nansogong.service.AgentForecastClient.ForecastRequest;
import com.nansogong.service.AgentForecastClient.MenuSales;
import com.nansogong.service.AgentForecastClient.Result;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.AbstractHttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 수요예측 호출 (#93): Spring → 가짜 Python POST /forecast. 응답 상태별로 결과 · 재시도 여부를 확인한다.
 * 시간 초과를 보려고 응답 제한 시간을 1초로 줄인다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class AgentForecastClientTest {

    static final String TOKEN = "test-ai-service-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FakeAiService AI = new FakeAiService();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.ai-service.base-url", AI::baseUrl);
        registry.add("app.ai-service.token", () -> TOKEN);
        registry.add("app.ai-service.forecast-read-timeout", () -> "1s");
    }

    @AfterAll
    static void stop() {
        AI.stop();
    }

    @Autowired AgentForecastClient client;
    @Autowired AppProperties props;
    @Autowired JsonMapper jsonMapper;

    // 라떼: 11-01 3잔, 11-02 기록 없음(null) / 분석 11-01 ~ 11-02, 예측 11-03 (시험 일정)
    final ForecastRequest request = new ForecastRequest(1L, Instant.parse("2026-11-02T18:00:00Z"),
            LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 3),
            List.of(new MenuSales(10L, "커피", List.of(new DailySales(LocalDate.of(2026, 11, 1), 3), new DailySales(LocalDate.of(2026, 11, 2), null)))),
            List.of(new CalendarDay(LocalDate.of(2026, 11, 1), false, List.of()),
                    new CalendarDay(LocalDate.of(2026, 11, 2), false, List.of()),
                    new CalendarDay(LocalDate.of(2026, 11, 3), false, List.of(new DaySchedule(12L, "EXAM", null)))));

    @BeforeEach
    void setUp() {
        AI.reset();
    }

    @Test
    void 성공_응답을_읽고_토큰과_요청을_보낸다() throws Exception {
        AI.replies.add(new FakeAiService.Reply(200, Files.readString(Path.of("..", "contracts", "forecast", "forecast.response.json"))));

        Result result = client.forecast(request);

        assertThat(result.ok()).isTrue();
        assertThat(result.errorCode()).isNull();
        assertThat(result.response().menus()).extracting(m -> m.menuId() + ":" + m.status())
                .containsExactly("10:OK", "11:INSUFFICIENT_DATA");
        assertThat(result.response().menus().get(0).forecasts().get(0).predictedQty()).isEqualByComparingTo("37.46");

        assertThat(AI.paths).containsExactly("/forecast");
        assertThat(AI.tokens).containsExactly(TOKEN);
        JsonNode sent = JSON.readTree(AI.bodies.get(0));
        assertThat(sent.get("storeId").asLong()).isEqualTo(1L);
        assertThat(Instant.parse(sent.get("dataAsOf").asString())).isEqualTo(request.dataAsOf());
        assertThat(sent.get("historyFrom").asString()).isEqualTo("2026-11-01");
        JsonNode days = sent.get("menus").get(0).get("dailySales");
        assertThat(days.get(0).get("qty").asInt()).isEqualTo(3);
        assertThat(days.get(1).has("qty")).as("기록 없는 날도 qty 칸을 null 로 보낸다 (Python 은 칸이 꼭 있어야 한다)").isTrue();
        assertThat(days.get(1).get("qty").isNull()).isTrue();
    }

    @Test
    void 오류_응답은_코드와_재시도_여부로_돌려준다() {
        AI.reply(400, "HISTORY_TOO_SHORT");
        AI.reply(401, "INVALID_INTERNAL_TOKEN");
        AI.reply(500, "FORECAST_FAILED");
        AI.reply(503, "FORECAST_NOT_READY");
        AI.replies.add(new FakeAiService.Reply(502, "<html>Bad Gateway</html>"));   // JSON 이 아닌 본문
        AI.replies.add(new FakeAiService.Reply(200, "<html>ok</html>"));            // 200 인데 읽을 수 없음
        AI.replies.add(new FakeAiService.Reply(200, "null"));                       // 200 인데 본문이 null

        assertThat(List.of(client.forecast(request), client.forecast(request), client.forecast(request),
                client.forecast(request), client.forecast(request), client.forecast(request), client.forecast(request)))
                .allMatch(r -> !r.ok())
                .extracting(r -> r.errorCode() + ":" + r.retryable())
                // 401: AI 연결(ExternalApiConfig 의 HttpURLConnection)은 401 본문을 읽지 못해 code 대신 상태 코드로 남는다. 재시도 안 함은 같다
                .containsExactly("HISTORY_TOO_SHORT:false", "AI_HTTP_401:false", "FORECAST_FAILED:true",
                        "FORECAST_NOT_READY:true", "AI_SERVICE_UNAVAILABLE:true", "AI_FORECAST_INVALID_RESPONSE:false",
                        "AI_FORECAST_INVALID_RESPONSE:false");
    }

    @Test
    void 나노초_시각은_마이크로초로_잘라_보낸다() throws Exception {
        // Windows 의 Instant.now() 는 소수 7자리가 될 수 있다. 저장 · 응답 비교와 같은 마이크로초 값으로 보낸다
        ForecastRequest nanos = new ForecastRequest(1L, Instant.parse("2026-11-02T18:00:00.123456789Z"), request.historyFrom(),
                request.historyTo(), request.targetFrom(), request.targetTo(), request.menus(), request.calendar());
        AI.replies.add(new FakeAiService.Reply(200, Files.readString(Path.of("..", "contracts", "forecast", "forecast.response.json"))));

        client.forecast(nanos);

        assertThat(nanos.dataAsOf()).isEqualTo(Instant.parse("2026-11-02T18:00:00.123456Z"));
        assertThat(JSON.readTree(AI.bodies.get(0)).get("dataAsOf").asString()).isEqualTo("2026-11-02T18:00:00.123456Z");
    }

    @Test
    void 요청을_JSON으로_바꾸지_못하면_다시_보내지_않는_실패() {
        RestClient failing = RestClient.builder().baseUrl(AI.baseUrl())
                .configureMessageConverters(c -> c.addCustomConverter(new AbstractHttpMessageConverter<Object>(MediaType.APPLICATION_JSON) {
                    @Override protected boolean supports(Class<?> clazz) { return clazz == ForecastRequest.class; }
                    @Override protected Object readInternal(Class<?> clazz, HttpInputMessage input) { throw new UnsupportedOperationException(); }
                    @Override protected void writeInternal(Object o, HttpOutputMessage output) {
                        throw new HttpMessageNotWritableException("변환 실패");
                    }
                }))
                .build();

        Result result = new AgentForecastClient(failing, props, jsonMapper).forecast(request);

        assertThat(result.ok()).isFalse();
        assertThat(result.retryable()).isFalse();
        assertThat(result.errorCode()).isEqualTo("AI_FORECAST_REQUEST_NOT_WRITABLE");
    }

    @Test
    void 응답이_제한_시간을_넘으면_다시_보내도_되는_실패() throws InterruptedException {
        AI.beforeReply.set(() -> {
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        Result result = client.forecast(request);

        assertThat(result.ok()).isFalse();
        assertThat(result.retryable()).isTrue();
        assertThat(result.errorCode()).isEqualTo("AI_SERVICE_UNAVAILABLE");

        // 가짜 서버는 늦게라도 응답을 고른다. 다음 테스트가 넣어 둔 응답을 가져가지 않게 끝날 때까지 기다린다
        for (int i = 0; i < 100 && AI.picked.get() == 0; i++) {
            Thread.sleep(50);
        }
        assertThat(AI.picked.get()).isEqualTo(1);
    }
}
