package com.nansogong.service;

import com.nansogong.dto.MenuSearchTrendRequest;
import com.nansogong.dto.MenuSearchTrendRequest.KeywordGroup;
import com.nansogong.exception.MenuSearchTrendException;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MenuSearchTrendClientTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ValidatorFactory VALIDATION = Validation.buildDefaultValidatorFactory();
    private MockRestServiceServer server;
    private MenuSearchTrendClient client;
    private MutableClock clock;

    @AfterAll static void closeValidation() { VALIDATION.close(); }

    @BeforeEach void setup() {
        var builder = RestClient.builder().baseUrl("https://naver.test/search-trend/v1");
        server = MockRestServiceServer.bindTo(builder).build();
        clock = new MutableClock();
        client = new MenuSearchTrendClient(builder.build(), false, true, JSON, VALIDATION.getValidator(), clock);
    }

    @Test void observedWeeklyResponseKeepsItsMondayAndPrecisionAndReusesCache() {
        server.expect(requestTo("https://naver.test/search-trend/v1/search"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(content().json(JSON.writeValueAsString(request("week"))))
                .andRespond(withSuccess(response("week", "2026-10-26", List.of(point("2026-10-26", 82.89007), point("2026-11-02", 100))), MediaType.APPLICATION_JSON));
        var first = client.lookup(request("week"));
        assertThat(first.startDate()).isEqualTo(LocalDate.of(2026, 10, 26));
        assertThat(first.results().getFirst().data().getFirst().ratio()).isEqualByComparingTo("82.89007");
        assertThat(first.mock()).isFalse();
        assertThat(client.lookup(request("week"))).isSameAs(first);
        server.verify();
    }

    @Test void monthlyResponseMayStartAtFirstDayAndEmptyDataIsNotFilledWithZero() {
        var request = new MenuSearchTrendRequest(LocalDate.of(2026, 11, 17), LocalDate.of(2026, 11, 29), "month", request("month").keywordGroups());
        server.expect(requestTo("https://naver.test/search-trend/v1/search"))
                .andRespond(withSuccess(response("month", "2026-11-01", List.of()), MediaType.APPLICATION_JSON));
        var result = client.lookup(request);
        assertThat(result.startDate()).isEqualTo(LocalDate.of(2026, 11, 1));
        assertThat(result.results().getFirst().data()).isEmpty();
        assertThat(client.lookup(request)).isSameAs(result);
        server.verify();
    }

    @Test void cacheExpiresAfterOneHourAndDoesNotReuseAnotherKeywordGroup() {
        for (int i = 0; i < 3; i++) server.expect(requestTo("https://naver.test/search-trend/v1/search"))
                .andRespond(withSuccess(response("week", "2026-10-26", List.of()), MediaType.APPLICATION_JSON));
        var first = client.lookup(request("week"));
        clock.now = clock.now.plus(Duration.ofHours(1));
        assertThat(client.lookup(request("week")).fetchedAt()).isAfter(first.fetchedAt());
        var alternative = new MenuSearchTrendRequest(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 29), "week",
                List.of(new KeywordGroup("말차라떼", List.of("말차라떼", "말차 라떼"))));
        // 다른 검색어 묶음의 응답을 잘못 재사용하지 않는다: 이 응답은 keywords가 달라 거절돼야 한다.
        assertError(() -> client.lookup(alternative), "NAVER_TREND_INVALID_RESPONSE", HttpStatus.BAD_GATEWAY);
        server.verify();
    }

    @ParameterizedTest @ValueSource(ints = {401, 403, 429, 500, 503})
    void upstreamErrorsAreSanitizedAndNotCached(int status) {
        server.expect(requestTo("https://naver.test/search-trend/v1/search"))
                .andRespond(withStatus(HttpStatus.valueOf(status)).body("provider-secret-details"));
        server.expect(requestTo("https://naver.test/search-trend/v1/search"))
                .andRespond(withSuccess(response("week", "2026-10-26", List.of()), MediaType.APPLICATION_JSON));
        assertError(() -> client.lookup(request("week")), "NAVER_TREND_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(client.lookup(request("week")).results()).hasSize(1);
        server.verify();
    }

    @ParameterizedTest @ValueSource(strings = {"{}", "not-json", "{\"results\":[]}",
            "{\"startDate\":\"2026-10-26\",\"endDate\":\"2026-11-29\",\"timeUnit\":\"week\",\"results\":[]}"})
    void malformedOrMissingGroupsAreNotSuccessfulEmptyData(String body) {
        server.expect(requestTo("https://naver.test/search-trend/v1/search")).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        assertError(() -> client.lookup(request("week")), "NAVER_TREND_INVALID_RESPONSE", HttpStatus.BAD_GATEWAY);
    }

    @Test void providerErrorEnvelopeWithHttp200IsStillAnError() {
        server.expect(requestTo("https://naver.test/search-trend/v1/search")).andRespond(withSuccess(
                "{\"error\":{\"errorCode\":401,\"message\":\"provider-secret-details\"}}", MediaType.APPLICATION_JSON));
        assertError(() -> client.lookup(request("week")), "NAVER_TREND_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test void rejectsBadRatiosDatesDuplicatesAndUnrelatedGroups() {
        List<String> bodies = List.of(
                response("week", "2026-10-26", List.of(point("2026-11-02", 101))),
                response("week", "2026-10-26", List.of(point("2026-11-02", -1))),
                response("week", "2026-10-26", List.of(point("2026-11-02", "82.9"))),
                response("week", "2026-10-26", List.of(point("2026-10-19", 50))),
                response("week", "2026-10-26", List.of(point("2026-11-03", 50))),
                response("week", "2026-10-26", List.of(point("2026-12-07", 50))),
                response("week", "2026-10-26", List.of(point("2026-11-02", 50), point("2026-11-02", 50))),
                response("date", "2026-10-26", List.of()),
                response("week", "2026-10-26", List.of()).replace("말차라떼", "오트라떼"));
        for (String body : bodies) server.expect(requestTo("https://naver.test/search-trend/v1/search"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        for (int i = 0; i < bodies.size(); i++) assertError(() -> client.lookup(request("week")), "NAVER_TREND_INVALID_RESPONSE", HttpStatus.BAD_GATEWAY);
        server.verify();
    }

    @Test void rejectsInvalidRequestsBeforeCallingNaver() {
        var groups = request("week").keywordGroups();
        for (MenuSearchTrendRequest request : List.of(
                new MenuSearchTrendRequest(LocalDate.of(2015, 12, 31), LocalDate.of(2016, 1, 1), "date", groups),
                new MenuSearchTrendRequest(LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 2), "date", groups),
                new MenuSearchTrendRequest(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 10, 31), "week", groups),
                new MenuSearchTrendRequest(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 1), "week", groups),
                new MenuSearchTrendRequest(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 29), "hour", groups),
                new MenuSearchTrendRequest(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 29), "week", List.of()),
                new MenuSearchTrendRequest(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 29), "week", List.of(groups.getFirst(), groups.getFirst())))) {
            assertError(() -> client.lookup(request), "INVALID_REQUEST", HttpStatus.BAD_REQUEST);
        }
        server.verify();
    }

    @Test void unconfiguredRealClientDoesNotSendPlaceholders() {
        var missing = new MenuSearchTrendClient(RestClient.create("https://naver.test"), false, false, JSON, VALIDATION.getValidator(), clock);
        assertError(() -> missing.lookup(request("week")), "NAVER_TREND_NOT_CONFIGURED", HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test void boundsResponseSize() {
        server.expect(requestTo("https://naver.test/search-trend/v1/search"))
                .andRespond(withSuccess(" ".repeat(1_048_577), MediaType.APPLICATION_JSON));
        assertError(() -> client.lookup(request("week")), "NAVER_TREND_INVALID_RESPONSE", HttpStatus.BAD_GATEWAY);
    }

    private static MenuSearchTrendRequest request(String unit) {
        return new MenuSearchTrendRequest(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 29), unit,
                List.of(new KeywordGroup("말차라떼", List.of("말차라떼"))));
    }

    private static Map<String, Object> point(String date, Object ratio) { return Map.of("period", date, "ratio", ratio); }
    private static String response(String unit, String start, List<?> points) {
        return JSON.writeValueAsString(Map.of("startDate", start, "endDate", "2026-11-29", "timeUnit", unit,
                "results", List.of(Map.of("title", "말차라떼", "keywords", List.of("말차라떼"), "data", points))));
    }
    private static void assertError(Runnable action, String code, HttpStatus status) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(MenuSearchTrendException.class, error -> {
            assertThat(error.getCode()).isEqualTo(code);
            assertThat(error.getStatusCode()).isEqualTo(status);
            assertThat(error.getCause()).isNull();
            assertThat(error.toString()).doesNotContain("provider-secret", "naver.test");
        });
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-11-30T01:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}
