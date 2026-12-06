package com.nansogong.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;

/** FORECAST는 시간별 예보, MID_FORECAST_PM은 날짜별 오후 구간 예보다. 관측 현재 날씨가 아니다. */
public record WeatherResponse(Long storeId, String source, boolean mock, Forecast forecast) {
    public record Forecast(
            @Schema(description = "FORECAST는 시간별 예보, MID_FORECAST_PM은 해당 날짜의 오후 구간 예보")
            String kind, OffsetDateTime issuedAt,
            @Schema(description = "FORECAST는 실제 예보 시각. MID_FORECAST_PM의 한국 시간 12:00은 오후 구간 대표 시각이며 정오의 시간별 예보가 아님")
            OffsetDateTime forecastAt, Instant fetchedAt,
            int nx, int ny, BigDecimal temperatureC, String sky, String precipitationType,
            int precipitationProbability, String precipitationAmount
    ) {}
}
