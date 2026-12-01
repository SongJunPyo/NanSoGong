package com.nansogong.service;

import com.nansogong.dto.MenuSearchTrendRequest;
import com.nansogong.dto.MenuSearchTrendRequest.KeywordGroup;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 커밋한 WireMock 계약을 컨테이너에서 실행한다. 여러 묶음·따옴표·주간/월간 날짜 조정을 검증한다. */
@Testcontainers
class MenuSearchTrendMockContractTest {
    private static final ValidatorFactory VALIDATION = Validation.buildDefaultValidatorFactory();
    @Container static final GenericContainer<?> MOCK = new GenericContainer<>(DockerImageName.parse("wiremock/wiremock:3.13.2"))
            .withExposedPorts(8080)
            .waitingFor(Wait.forHttp("/__admin/mappings").forStatusCode(200))
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("..", "mock", "mappings", "naver-datalab.json").toAbsolutePath().normalize()),
                    "/home/wiremock/mappings/naver-datalab.json");

    @AfterAll static void closeValidation() { VALIDATION.close(); }

    @Test void mockSupportsAllRequestedGroupsAndDateUnits() {
        var rest = RestClient.builder().baseUrl(baseUrl()).requestFactory(new SimpleClientHttpRequestFactory()).defaultHeader("X-NCP-APIGW-API-KEY-ID", "mock-id")
                .defaultHeader("X-NCP-APIGW-API-KEY", "mock-secret").build();
        var client = new MenuSearchTrendClient(rest, true, false, JsonMapper.builder().build(), VALIDATION.getValidator(),
                Clock.fixed(Instant.parse("2026-11-30T01:00:00Z"), ZoneOffset.UTC));
        for (String unit : List.of("date", "week", "month")) {
            LocalDate start = LocalDate.of(2026, 11, 17);
            var request = new MenuSearchTrendRequest(start, LocalDate.of(2026, 11, 29), unit,
                    List.of(new KeywordGroup("말차 \"라떼\"", List.of("말차라떼", "말차 라떼")), new KeywordGroup("오트", List.of("오트라떼"))));
            var raw = rest.post().uri("/search").contentType(MediaType.APPLICATION_JSON).body(request).exchange((sent, result) ->
                    new org.springframework.http.ResponseEntity<>(new String(result.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), result.getStatusCode()));
            assertThat(raw.getStatusCode().value()).as("WireMock 템플릿 (%s): %s", unit, raw.getBody()).isEqualTo(200);
            var response = client.lookup(request);
            assertThat(response.mock()).isTrue();
            assertThat(response.results()).hasSize(2);
            assertThat(response.results().getFirst().title()).isEqualTo("말차 \"라떼\"");
            assertThat(response.results().getFirst().keywords()).containsExactly("말차라떼", "말차 라떼");
            assertThat(response.results().getFirst().data()).singleElement().satisfies(point -> {
                assertThat(point.ratio()).isEqualByComparingTo("100");
                assertThat(point.period()).isEqualTo(switch (unit) {
                    case "week" -> LocalDate.of(2026, 11, 16);
                    case "month" -> LocalDate.of(2026, 11, 1);
                    default -> start;
                });
            });
        }
    }

    @Test void mockRequiresBothApiHubHeaders() {
        for (String header : List.of("X-NCP-APIGW-API-KEY-ID", "X-NCP-APIGW-API-KEY")) {
            var rest = RestClient.builder().baseUrl(baseUrl()).requestFactory(new SimpleClientHttpRequestFactory()).defaultHeader(header, "mock-value").build();
            assertThatThrownBy(() -> rest.post().uri("/search").contentType(MediaType.APPLICATION_JSON).body("{}")
                    .retrieve().toBodilessEntity()).isInstanceOf(HttpClientErrorException.Unauthorized.class);
        }
    }

    private static String baseUrl() { return "http://" + MOCK.getHost() + ":" + MOCK.getMappedPort(8080) + "/naver/v1/datalab"; }
}
