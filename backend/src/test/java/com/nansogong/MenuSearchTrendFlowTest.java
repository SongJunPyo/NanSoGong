package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** JWT → 내 매장 확인(Testcontainers DB) → 가짜 네이버 HTTP 서버 → 검색 추이 응답. 실제 키·실제 네이버를 사용하지 않는다. */
@SpringBootTest(properties = {"app.external.naver-client-id=never-forward-real-id", "app.external.naver-client-secret=never-forward-real-secret"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
@Transactional
class MenuSearchTrendFlowTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final AtomicReference<String> MODE = new AtomicReference<>("ok");
    private static final AtomicReference<List<String>> HEADERS = new AtomicReference<>();
    private static final HttpServer NAVER = external();
    @Autowired MockMvc mvc;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    private Long memberId, storeId;
    private String body;

    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.external.naver-datalab-base-url", () -> "http://127.0.0.1:" + NAVER.getAddress().getPort() + "/naver/v1/datalab");
    }

    @BeforeEach void setup() {
        memberId = members.saveAndFlush(Member.create("trend" + UUID.randomUUID().toString().substring(0, 12), "hash", "테스트", "01000000000")).getId();
        storeId = stores.saveAndFlush(Store.createVerified(memberId, "%09d6".formatted(memberId), "테스트매장", "테스트", LocalDate.of(2020, 1, 1))).getId();
        body = JSON.writeValueAsString(Map.of("startDate", "2026-11-01", "endDate", "2026-11-29", "timeUnit", "week",
                "keywordGroups", List.of(Map.of("groupName", "말차" + memberId, "keywords", List.of("말차라떼", "말차 라떼")))));
        CALLS.set(0); MODE.set("ok"); HEADERS.set(null);
    }

    @AfterAll static void stop() { NAVER.stop(0); }

    @Test void readsAndCachesTrendsAndNeverForwardsRealKeysToMock() throws Exception {
        String first = mvc.perform(post(path()).with(jwt().jwt(j -> j.subject(memberId.toString()))).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.storeId").value(storeId)).andExpect(jsonPath("$.mock").value(true))
                .andExpect(jsonPath("$.source").value("NAVER_DATALAB")).andExpect(jsonPath("$.startDate").value("2026-10-26"))
                .andExpect(jsonPath("$.results[0].data[0].ratio").value(82.89007)).andReturn().getResponse().getContentAsString();
        String second = mvc.perform(post(path()).with(jwt().jwt(j -> j.subject(memberId.toString()))).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(JSON.readTree(first).path("fetchedAt")).isEqualTo(JSON.readTree(second).path("fetchedAt"));
        assertThat(CALLS.get()).isEqualTo(1);
        assertThat(HEADERS.get()).containsExactly("mock-id", "mock-secret", "absent", "absent");
        assertThat(first).doesNotContain("never-forward", "Client-Secret");
    }

    @Test void rejectsOtherOwnersBeforeUsingCacheAndRejectsAnonymous() throws Exception {
        mvc.perform(post(path()).with(jwt().jwt(j -> j.subject(memberId.toString()))).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        CALLS.set(0);
        mvc.perform(post(path()).with(jwt().jwt(j -> j.subject("99999999"))).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(post(path()).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        assertThat(CALLS.get()).isZero();
    }

    @Test void invalidInputDoesNotReachNaver() throws Exception {
        for (String invalid : List.of(body.replace("week", "hour"), body.replace("2026-11-01", "2026-11-30"),
                body.replace("2026-11-01", "2015-01-01"), body.replace("2026-11-01", "not-date"), "{\"keywordGroups\":[]}")) {
            mvc.perform(post(path()).with(jwt().jwt(j -> j.subject(memberId.toString()))).contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        assertThat(CALLS.get()).isZero();
    }

    @Test void failureIsNotZeroAndDoesNotPoisonCache() throws Exception {
        MODE.set("error");
        String failed = mvc.perform(post(path()).with(jwt().jwt(j -> j.subject(memberId.toString()))).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("NAVER_TREND_UNAVAILABLE"))
                .andExpect(jsonPath("$.results").doesNotExist()).andReturn().getResponse().getContentAsString();
        assertThat(failed).doesNotContain("provider-secret", "never-forward");
        MODE.set("ok");
        mvc.perform(post(path()).with(jwt().jwt(j -> j.subject(memberId.toString()))).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        assertThat(CALLS.get()).isEqualTo(2);
    }

    @Test void malformedResponseIsAnErrorAndExplicitEmptyDataIsPreserved() throws Exception {
        MODE.set("broken");
        mvc.perform(post(path()).with(jwt().jwt(j -> j.subject(memberId.toString()))).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("NAVER_TREND_INVALID_RESPONSE"));
        MODE.set("empty");
        mvc.perform(post(path()).with(jwt().jwt(j -> j.subject(memberId.toString()))).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.results[0].data").isEmpty());
    }

    @Test void swaggerExposesTheRequestContract() throws Exception {
        String docs = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(JSON.readTree(docs).path("paths").path("/api/stores/{storeId}/menus/search-trends").has("post")).isTrue();
    }

    private String path() { return "/api/stores/" + storeId + "/menus/search-trends"; }

    private static HttpServer external() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/naver/v1/datalab/search", exchange -> {
                CALLS.incrementAndGet();
                var h = exchange.getRequestHeaders();
                HEADERS.set(List.of(h.getFirst("X-NCP-APIGW-API-KEY-ID"), h.getFirst("X-NCP-APIGW-API-KEY"),
                        h.getFirst("X-Naver-Client-Id") == null ? "absent" : "present", h.getFirst("X-Naver-Client-Secret") == null ? "absent" : "present"));
                JsonNode input = JSON.readTree(exchange.getRequestBody().readAllBytes());
                LocalDate start = LocalDate.parse(input.path("startDate").asString()).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                List<Map<String, Object>> results = new ArrayList<>();
                for (JsonNode group : input.path("keywordGroups")) {
                    List<String> keywords = new ArrayList<>();
                    group.path("keywords").forEach(k -> keywords.add(k.asString()));
                    results.add(Map.of("title", group.path("groupName").asString(), "keywords", keywords,
                            "data", MODE.get().equals("empty") ? List.of() : List.of(Map.of("period", start.toString(), "ratio", 82.89007))));
                }
                int status = MODE.get().equals("error") ? 401 : 200;
                String response = switch (MODE.get()) {
                    case "error" -> "provider-secret-details";
                    case "broken" -> "{\"results\":[]}";
                    default -> JSON.writeValueAsString(Map.of("startDate", start.toString(), "endDate", input.path("endDate").asString(),
                            "timeUnit", input.path("timeUnit").asString(), "results", results));
                };
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException error) { throw new IllegalStateException("테스트 HTTP 서버를 시작할 수 없습니다"); }
    }
}
