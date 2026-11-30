package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.MenuSearchTrendRequest;
import com.nansogong.dto.MenuSearchTrendRequest.KeywordGroup;
import com.nansogong.dto.MenuSearchTrendResponse.Group;
import com.nansogong.dto.MenuSearchTrendResponse.Point;
import com.nansogong.exception.MenuSearchTrendException;
import jakarta.validation.Validator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** NAVER API HUB 검색어 트렌드. 성공한 조회만 캐시하며, 외부 오류 원문·인증 정보는 보관하지 않는다. */
@Service
public class MenuSearchTrendClient {
    private static final LocalDate FIRST_DATE = LocalDate.of(2016, 1, 1);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final int MAX_DAYS = 366;
    private static final int MAX_RESPONSE_BYTES = 1_048_576;
    private static final int CACHE_SIZE = 128;
    private static final Duration CACHE_TTL = Duration.ofHours(1);
    private final RestClient naver;
    private final boolean mock;
    private final boolean configured;
    private final JsonMapper json;
    private final Validator validator;
    private final Clock clock;
    private final Map<MenuSearchTrendRequest, Cached> cache = new LinkedHashMap<>(16, 0.75f, true);

    @Autowired
    public MenuSearchTrendClient(@Qualifier("naverDatalabRestClient") RestClient naver, AppProperties props,
                                 JsonMapper json, Validator validator) {
        this(naver, props.external().naverMock(),
                realKey(props.external().naverClientId(), "mock-id") && realKey(props.external().naverClientSecret(), "mock-secret"),
                json, validator, Clock.systemUTC());
    }

    MenuSearchTrendClient(RestClient naver, boolean mock, boolean configured, JsonMapper json, Validator validator, Clock clock) {
        this.naver = naver;
        this.mock = mock;
        this.configured = configured;
        this.json = json;
        this.validator = validator;
        this.clock = clock;
    }

    public TrendData lookup(MenuSearchTrendRequest input) {
        MenuSearchTrendRequest request = normalize(input);
        if (!mock && !configured) {
            throw new MenuSearchTrendException(HttpStatus.SERVICE_UNAVAILABLE, "NAVER_TREND_NOT_CONFIGURED",
                    "네이버 검색 관심도 조회 인증 설정을 확인해 주세요");
        }
        TrendData cached = cached(request);
        if (cached != null) return cached;
        TrendData data = fetch(request);
        synchronized (cache) {
            cache.put(request, new Cached(data, clock.instant().plus(CACHE_TTL)));
            while (cache.size() > CACHE_SIZE) cache.remove(cache.keySet().iterator().next());
        }
        return data;
    }

    private MenuSearchTrendRequest normalize(MenuSearchTrendRequest request) {
        if (request == null || !validator.validate(request).isEmpty()) throw invalidRequest();
        // 366일은 이 조회 API의 응답 크기·호출량 제한이다. 네이버의 전체 이력 조회 한도라는 뜻은 아니다.
        if (request.startDate().isBefore(FIRST_DATE) || request.endDate().isBefore(request.startDate())
                || request.endDate().isAfter(LocalDate.now(clock.withZone(KST)))
                || ChronoUnit.DAYS.between(request.startDate(), request.endDate()) >= MAX_DAYS) throw invalidRequest();
        List<KeywordGroup> groups = request.keywordGroups().stream()
                .map(g -> new KeywordGroup(g.groupName().strip(), g.keywords().stream().map(String::strip).distinct().toList()))
                .toList();
        if (groups.stream().map(KeywordGroup::groupName).distinct().count() != groups.size()) throw invalidRequest();
        return new MenuSearchTrendRequest(request.startDate(), request.endDate(), request.timeUnit(), groups);
    }

    private TrendData cached(MenuSearchTrendRequest request) {
        synchronized (cache) {
            Cached hit = cache.get(request);
            if (hit == null) return null;
            if (!clock.instant().isBefore(hit.expiresAt())) {
                cache.remove(request);
                return null;
            }
            return hit.data();
        }
    }

    private TrendData fetch(MenuSearchTrendRequest request) {
        try {
            byte[] body = naver.post().uri("/search").contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                    .body(request).exchange((sent, response) -> {
                        if (!response.getStatusCode().is2xxSuccessful()) throw unavailable();
                        byte[] bytes = response.getBody().readNBytes(MAX_RESPONSE_BYTES + 1);
                        if (bytes.length > MAX_RESPONSE_BYTES) throw invalidResponse();
                        return bytes;
                    });
            return parse(body, request);
        } catch (RestClientException error) {
            // cause에는 주소·응답·인증 정보가 있을 수 있으므로 연결하지 않는다.
            throw unavailable();
        }
    }

    private TrendData parse(byte[] body, MenuSearchTrendRequest request) {
        try {
            if (body == null || body.length == 0) throw invalidResponse();
            JsonNode root = json.readTree(body);
            if (root == null || !root.isObject()) throw invalidResponse();
            if (root.has("error") || root.has("errorCode") || root.has("errorMessage")) throw unavailable();
            LocalDate first = periodStart(request.startDate(), request.timeUnit());
            LocalDate start = date(root.path("startDate"));
            LocalDate end = date(root.path("endDate"));
            // 실제 주간 응답은 11/1 요청에 10/26(월)을 반환한다. 월간도 해당 월의 시작을 허용한다.
            if (!(start.equals(request.startDate()) || start.equals(first)) || !end.equals(request.endDate())
                    || !request.timeUnit().equals(text(root.path("timeUnit")))) throw invalidResponse();
            JsonNode results = root.path("results");
            if (!results.isArray() || results.size() != request.keywordGroups().size()) throw invalidResponse();
            Map<String, KeywordGroup> expected = new HashMap<>();
            request.keywordGroups().forEach(group -> expected.put(group.groupName(), group));
            Map<String, Group> found = new HashMap<>();
            for (JsonNode result : results) {
                String title = text(result.path("title"));
                KeywordGroup group = expected.get(title);
                if (group == null || found.containsKey(title)) throw invalidResponse();
                JsonNode keywords = result.path("keywords");
                if (!keywords.isArray() || keywords.size() != group.keywords().size()) throw invalidResponse();
                List<String> returned = new ArrayList<>();
                for (JsonNode keyword : keywords) returned.add(text(keyword));
                if (!Set.copyOf(returned).equals(Set.copyOf(group.keywords()))) throw invalidResponse();
                JsonNode rows = result.path("data");
                if (!rows.isArray() || rows.size() > MAX_DAYS + 1) throw invalidResponse();
                List<Point> points = new ArrayList<>();
                Set<LocalDate> seen = new HashSet<>();
                for (JsonNode row : rows) {
                    LocalDate period = date(row.path("period"));
                    JsonNode value = row.path("ratio");
                    if (period.isBefore(first) || period.isAfter(request.endDate()) || !seen.add(period)
                            || !period.equals(periodStart(period, request.timeUnit())) || !value.isNumber()) throw invalidResponse();
                    BigDecimal ratio = new BigDecimal(value.toString());
                    if (ratio.signum() < 0 || ratio.compareTo(BigDecimal.valueOf(100)) > 0) throw invalidResponse();
                    points.add(new Point(period, ratio));
                }
                // 누락 날짜에 0을 채우지 않는다. data=[]만 공급자가 명시한 자료 없음으로 보존한다.
                points.sort(Comparator.comparing(Point::period));
                found.put(title, new Group(title, group.keywords(), List.copyOf(points)));
            }
            return new TrendData(mock, clock.instant(), start, end, request.timeUnit(),
                    request.keywordGroups().stream().map(g -> found.get(g.groupName())).toList());
        } catch (JacksonException | DateTimeException | NumberFormatException error) {
            throw invalidResponse();
        }
    }

    private static LocalDate periodStart(LocalDate date, String unit) {
        return switch (unit) {
            case "week" -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case "month" -> date.withDayOfMonth(1);
            default -> date;
        };
    }

    private static LocalDate date(JsonNode value) {
        String text = text(value);
        LocalDate date = LocalDate.parse(text);
        if (!date.toString().equals(text)) throw invalidResponse();
        return date;
    }

    private static String text(JsonNode value) {
        if (!value.isString() || value.asString().isBlank()) throw invalidResponse();
        return value.asString();
    }

    private static boolean realKey(String key, String placeholder) { return key != null && !key.isBlank() && !key.equals(placeholder); }
    private static MenuSearchTrendException invalidRequest() {
        return new MenuSearchTrendException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                "2016년 이후부터 오늘까지 최대 366일, 검색어 묶음(1~5개)과 조회 단위를 확인해 주세요");
    }
    private static MenuSearchTrendException invalidResponse() {
        return new MenuSearchTrendException(HttpStatus.BAD_GATEWAY, "NAVER_TREND_INVALID_RESPONSE", "네이버 검색 관심도 응답을 확인할 수 없어요");
    }
    private static MenuSearchTrendException unavailable() {
        return new MenuSearchTrendException(HttpStatus.SERVICE_UNAVAILABLE, "NAVER_TREND_UNAVAILABLE", "네이버 검색 관심도를 조회할 수 없어요. 잠시 후 다시 시도해 주세요");
    }

    public record TrendData(boolean mock, Instant fetchedAt, LocalDate startDate, LocalDate endDate, String timeUnit, List<Group> results) {}
    private record Cached(TrendData data, Instant expiresAt) {}
}
