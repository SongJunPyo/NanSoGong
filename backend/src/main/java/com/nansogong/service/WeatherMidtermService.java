package com.nansogong.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.nansogong.common.AppProperties;
import com.nansogong.dto.WeatherGrid;
import com.nansogong.dto.WeatherResponse.Forecast;
import com.nansogong.exception.WeatherLookupException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 기존 KMA 클라이언트·키로 중기육상예보만 읽는다. 키·공급자 오류 원문은 보관하지 않는다. */
@Service
public class WeatherMidtermService {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter PUBLICATION = DateTimeFormatter.ofPattern("yyyyMMddHHmm");
    private final RestClient kma;
    private final String serviceKey;
    private final String path;
    private final Clock clock;
    private final WeatherCache<String, Data> cache = new WeatherCache<>(128);

    @Autowired
    public WeatherMidtermService(@Qualifier("kmaRestClient") RestClient kma, AppProperties props) {
        this(kma, props.external().kmaMock() ? "mock-key" : props.external().kmaServiceKey(),
                props.external().kmaBaseUrl(), props.external().kmaMock(), Clock.systemUTC());
    }

    WeatherMidtermService(RestClient kma, String key, String baseUrl, boolean mock, Clock clock) {
        this.kma = kma;
        this.serviceKey = key;
        this.clock = clock;
        String basePath = URI.create(baseUrl).getPath().replaceAll("/+$", "");
        this.path = (mock ? basePath : basePath.replaceFirst("/VilageFcstInfoService_2\\.0$", "/MidFcstInfoService")) + "/getMidLandFcst";
    }

    Map<LocalDate, Forecast> lookup(WeatherGrid grid, WeatherMidtermRegion.Region region) {
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), SEOUL);
        // 2026-11-26부터 중기예보는 매일 18시 발표. 제공 지연 30분을 고려한다.
        LocalDateTime available = now.minusMinutes(30);
        LocalDateTime base = available.toLocalDate().atTime(18, 0);
        if (available.isBefore(base)) base = base.minusDays(1);
        String key = region.id() + ":" + base.format(PUBLICATION);
        Data data = cache.get(key, clock.instant());
        if (data == null) {
            data = fetch(region.id(), base);
        }
        var forecasts = new HashMap<LocalDate, Forecast>();
        for (int offset = 3; offset <= 10; offset++) {
            Object rawText = data.values().get("wf" + offset + "Pm");
            Object rawProbability = data.values().get("rnSt" + offset + "Pm");
            if (!(rawText instanceof String text) || rawProbability == null || text.isBlank()) continue;
            LocalDate date = base.toLocalDate().plusDays(offset);
            int probability;
            try { probability = Integer.parseInt(rawProbability.toString()); }
            catch (NumberFormatException error) { throw invalid(); }
            if (probability < 0 || probability > 100) throw invalid();
            String precipitation = text.contains("비") && text.contains("눈") ? "RAIN_AND_SNOW"
                    : text.contains("눈") ? "SNOW" : text.contains("소나기") ? "SHOWERS" : text.contains("비") ? "RAIN" : "NONE";
            String sky = text.contains("흐") ? "CLOUDY" : text.contains("구름") ? "PARTLY_CLOUDY" : text.contains("맑") ? "CLEAR" : null;
            if (sky == null) continue;
            // MID_FORECAST_PM의 12:00은 오후 구간의 대표 시각이며 정오의 시간별 예보가 아니다.
            forecasts.put(date, new Forecast("MID_FORECAST_PM", base.atZone(SEOUL).toOffsetDateTime(),
                    date.atTime(12, 0).atZone(SEOUL).toOffsetDateTime(), data.fetchedAt(), grid.nx(), grid.ny(),
                    null, sky, precipitation, probability, null));
        }
        cache.put(key, data, data.fetchedAt().plusSeconds(1800));
        return Map.copyOf(forecasts);
    }

    private Data fetch(String region, LocalDateTime base) {
        Envelope envelope;
        try {
            envelope = kma.get().uri(uri -> uri.replacePath(path).queryParam("serviceKey", "{key}")
                            .queryParam("pageNo", 1).queryParam("numOfRows", 10).queryParam("dataType", "JSON")
                            .queryParam("regId", region).queryParam("tmFc", base.format(PUBLICATION)).build(serviceKey))
                    .accept(MediaType.APPLICATION_JSON).retrieve().body(Envelope.class);
        } catch (RestClientException error) {
            throw unavailable();
        }
        if (envelope == null || envelope.response() == null || envelope.response().header() == null) throw invalid();
        var response = envelope.response();
        if (!"00".equals(response.header().resultCode())) throw unavailable();
        var body = response.body();
        if (body == null || !Integer.valueOf(1).equals(body.pageNo()) || !Integer.valueOf(1).equals(body.totalCount())
                || body.items() == null || body.items().item() == null || body.items().item().size() != 1) throw invalid();
        var values = body.items().item().getFirst();
        if (values == null || !region.equals(values.getOrDefault("regId", values.get("regid")))) throw invalid();
        return new Data(base, clock.instant(), java.util.Collections.unmodifiableMap(new HashMap<>(values)));
    }

    private WeatherLookupException unavailable() {
        return new WeatherLookupException(HttpStatus.SERVICE_UNAVAILABLE, "WEATHER_MIDTERM_UNAVAILABLE",
                "중기예보를 받지 못했어요. 기상청 중기예보 이용 권한과 연동 상태를 확인해 주세요");
    }

    private WeatherLookupException invalid() {
        return new WeatherLookupException(HttpStatus.BAD_GATEWAY, "WEATHER_INVALID_MIDTERM", "중기예보 응답을 확인할 수 없어요");
    }

    private record Data(LocalDateTime base, java.time.Instant fetchedAt, Map<String, Object> values) {}
    @JsonIgnoreProperties(ignoreUnknown = true) private record Envelope(Response response) {}
    @JsonIgnoreProperties(ignoreUnknown = true) private record Response(Header header, Body body) {}
    @JsonIgnoreProperties(ignoreUnknown = true) private record Header(String resultCode) {}
    @JsonIgnoreProperties(ignoreUnknown = true) private record Body(Items items, Integer pageNo, Integer totalCount) {}
    @JsonIgnoreProperties(ignoreUnknown = true) private record Items(List<Map<String, Object>> item) {}
}
