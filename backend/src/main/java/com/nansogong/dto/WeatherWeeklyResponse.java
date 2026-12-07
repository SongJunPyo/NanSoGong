package com.nansogong.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 오늘을 포함한 7일. 미제공 날짜는 예보를 만들어 채우지 않는다. */
public record WeatherWeeklyResponse(Long storeId, String source, boolean mock, LocalDate from, LocalDate to,
                                    String status, Instant fetchedAt, List<Day> days, List<String> notices) {
    public record Day(LocalDate date, String status, String source, String regionName,
                      WeatherResponse.Forecast forecast, String message) {}
}
