package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.WeatherResponse.Forecast;
import com.nansogong.dto.WeatherWeeklyResponse;
import com.nansogong.exception.WeatherLookupException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

@Service
public class WeatherWeeklyService {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final StoreService stores;
    private final WeatherLocationService locations;
    private final WeatherForecastService shortTerm;
    private final WeatherMidtermService midTerm;
    private final AppProperties props;
    private final Clock clock;

    @Autowired
    public WeatherWeeklyService(StoreService stores, WeatherLocationService locations, WeatherForecastService shortTerm,
                                WeatherMidtermService midTerm, AppProperties props) {
        this(stores, locations, shortTerm, midTerm, props, Clock.systemUTC());
    }

    WeatherWeeklyService(StoreService stores, WeatherLocationService locations, WeatherForecastService shortTerm,
                         WeatherMidtermService midTerm, AppProperties props, Clock clock) {
        this.stores = stores;
        this.locations = locations;
        this.shortTerm = shortTerm;
        this.midTerm = midTerm;
        this.props = props;
        this.clock = clock;
    }

    public WeatherWeeklyResponse get(Long memberId, Long storeId) {
        stores.checkOwner(memberId, storeId);
        var store = stores.getMine(memberId, storeId);
        var external = props.external();
        if (external.kakaoMock() != external.kmaMock()
                || (!external.kmaMock() && (!ready(external.kakaoRestApiKey()) || !ready(external.kmaServiceKey())))) {
            throw new WeatherLookupException(HttpStatus.SERVICE_UNAVAILABLE, "WEATHER_CONFIGURATION_REQUIRED", "날씨 연동 설정을 확인해 주세요");
        }
        LocalDate today = LocalDate.now(clock.withZone(SEOUL));
        var grid = locations.locate(store.address());
        var forecasts = new HashMap<LocalDate, Forecast>();
        var notices = new ArrayList<String>();
        try {
            for (var forecast : shortTerm.daily(grid)) forecasts.put(forecast.forecastAt().toLocalDate(), forecast);
        } catch (WeatherLookupException error) {
            notices.add(error.getReason());
        }
        var region = WeatherMidtermRegion.of(store.address());
        if (region == null) notices.add("이 주소의 중기예보 구역을 확인하지 못했어요. 제공된 단기예보만 표시해요.");
        else if (!today.datesUntil(today.plusDays(7)).allMatch(forecasts::containsKey)) {
            try {
                midTerm.lookup(grid, region).forEach(forecasts::putIfAbsent);
            } catch (WeatherLookupException error) {
                notices.add(error.getReason());
            }
        }
        var days = new ArrayList<WeatherWeeklyResponse.Day>();
        for (int offset = 0; offset < 7; offset++) {
            var date = today.plusDays(offset);
            var forecast = forecasts.get(date);
            boolean mid = forecast != null && "MID_FORECAST_PM".equals(forecast.kind());
            days.add(new WeatherWeeklyResponse.Day(date, forecast == null ? "UNAVAILABLE" : "AVAILABLE",
                    forecast == null ? null : mid ? "KMA_MID_TERM" : "KMA_SHORT_TERM",
                    mid ? region.name() : null, forecast, forecast == null ? "해당 날짜의 예보를 아직 받지 못했어요" : null));
        }
        long available = days.stream().filter(day -> "AVAILABLE".equals(day.status())).count();
        return new WeatherWeeklyResponse(storeId, "KMA", external.kmaMock(), today, today.plusDays(6),
                available == 7 ? "COMPLETE" : available == 0 ? "UNAVAILABLE" : "PARTIAL", clock.instant(),
                List.copyOf(days), List.copyOf(notices));
    }

    private boolean ready(String key) { return key != null && !key.isBlank() && !"mock-key".equals(key); }
}
