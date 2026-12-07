package com.nansogong.service;

import com.nansogong.dto.WeatherGrid;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class WeatherMidtermServiceTest {
    @ParameterizedTest
    @ValueSource(strings = {"강원특별자치도 태백시 황지로 1", "강원도 태백시 황지로 1", "강원 태백시 황지로 1"})
    void taebaekUsesYeongdongAndKeepsAfternoonForecastDistinctFromHourlyWeather(String address) {
        var region = WeatherMidtermRegion.of(address);
        assertThat(region).isEqualTo(new WeatherMidtermRegion.Region("11D20000", "강원 영동"));
        String baseUrl = "https://apis.data.go.kr/1360000/VilageFcstInfoService_2.0";
        var builder = RestClient.builder().baseUrl(baseUrl);
        var server = MockRestServiceServer.bindTo(builder).build();
        var service = new WeatherMidtermService(builder.build(), "mock-key", baseUrl, false,
                Clock.fixed(Instant.parse("2026-12-05T10:00:00Z"), ZoneOffset.UTC));
        server.expect(requestTo(startsWith("https://apis.data.go.kr/1360000/MidFcstInfoService/getMidLandFcst?")))
                .andExpect(queryParam("regId", "11D20000"))
                .andExpect(queryParam("tmFc", "202612051800"))
                .andRespond(withSuccess("""
                        {"response":{"header":{"resultCode":"00"},"body":{"pageNo":1,"totalCount":1,
                          "items":{"item":[{"regId":"11D20000","wf3Am":"맑음","rnSt3Am":0,
                            "wf3Pm":"흐리고 비","rnSt3Pm":70}]}}}}
                        """, MediaType.APPLICATION_JSON));

        var forecast = service.lookup(new WeatherGrid(60, 127), region).get(LocalDate.of(2026, 12, 8));
        assertThat(forecast).isNotNull();
        assertThat(forecast.kind()).isEqualTo("MID_FORECAST_PM");
        assertThat(forecast.issuedAt()).hasToString("2026-12-05T18:00+09:00");
        assertThat(forecast.forecastAt()).hasToString("2026-12-08T12:00+09:00");
        assertThat(forecast.sky()).isEqualTo("CLOUDY");
        assertThat(forecast.precipitationType()).isEqualTo("RAIN");
        assertThat(forecast.precipitationProbability()).isEqualTo(70);
        assertThat(forecast.temperatureC()).isNull();
        server.verify();
    }
}
