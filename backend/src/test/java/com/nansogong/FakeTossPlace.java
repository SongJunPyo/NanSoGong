package com.nansogong;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.test.context.DynamicPropertyRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 테스트용 가짜 토스플레이스 Open API (실제 경로 /api-public/openapi/v1, 실제 키를 보낸다).
 * <ul>
 *   <li>매장 조회 GET …/merchants/{merchantId} (#351): 목업처럼 merchantId 403 · 404 · 500 은 그 상태로 실패, 나머지는 그 번호의 매장</li>
 *   <li>카탈로그 상품 GET …/merchants/{merchantId}/catalog/items?page=&size= (#344): {@link #items} 를 page · size 로 잘라 준다.
 *       기본은 커밋된 목업(mock/mappings/tossplace.json)의 1페이지 상품 그대로 (메뉴 5개 · 옵션 선택지 3개)</li>
 * </ul>
 * 받은 요청 수와 마지막 인증 헤더를 기억한다.
 */
final class FakeTossPlace {

    static final String PATH = "/api-public/openapi/v1";   // 실제 토스 경로. 목업 경로(/tossplace/…)가 아니라 실제 키를 보낸다
    static final String ACCESS_KEY = "test-access-key";
    static final String SECRET_KEY = "test-secret-key";
    static final String MOCK_ITEMS = mockItems();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    // ---- 매장 조회 ----
    final AtomicInteger merchantCalls = new AtomicInteger();
    /** merchantId → 본문을 바꿔 돌려줄 때 (응답 모양이 틀린 경우) */
    final Map<String, String> merchantBodies = new ConcurrentHashMap<>();
    /** merchantId → 사업자번호 (#353 주인 확인). 없으면 0000000000 */
    final Map<String, String> businessNumbers = new ConcurrentHashMap<>();
    /** 앱을 지운 가맹점: 403 (#353 앱 삭제 웹훅) */
    final java.util.Set<String> uninstalled = ConcurrentHashMap.newKeySet();

    // ---- 카탈로그 ----
    /** 전체 상품 JSON 배열. 요청의 page · size 로 잘라 SUCCESS 본문에 넣는다 */
    final AtomicReference<String> items = new AtomicReference<>(MOCK_ITEMS);
    /** 있으면 page 와 상관없이 이 본문을 그대로 준다 (모양이 틀린 응답) */
    final AtomicReference<String> rawCatalog = new AtomicReference<>();
    final AtomicInteger catalogStatus = new AtomicInteger(200);
    /** 요청의 size 보다 작으면 한 페이지에 이만큼만 준다 (토스가 size 를 줄여 주는 경우) */
    final AtomicInteger maxPageSize = new AtomicInteger(Integer.MAX_VALUE);
    /** 카탈로그 요청 수 (페이지마다 하나) */
    final AtomicInteger calls = new AtomicInteger();
    /** 이 수만큼 다음 카탈로그 요청은 503 으로 답한다 (한 연동만 실패시킬 때) */
    final AtomicInteger failNext = new AtomicInteger();

    final AtomicReference<String> lastAccessKey = new AtomicReference<>();
    final AtomicReference<String> lastSecretKey = new AtomicReference<>();
    private final HttpServer server;

    FakeTossPlace() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext(PATH + "/merchants/", exchange -> {
            lastAccessKey.set(exchange.getRequestHeaders().getFirst("x-access-key"));
            lastSecretKey.set(exchange.getRequestHeaders().getFirst("x-secret-key"));
            String rest = exchange.getRequestURI().getPath().substring((PATH + "/merchants/").length());
            if (rest.endsWith("/catalog/items")) {
                catalog(exchange);
            } else {
                merchant(exchange, rest);
            }
        });
        server.start();
    }

    /** app.external.tossplace-* 를 이 서버 주소 · 테스트 키로 */
    void register(DynamicPropertyRegistry registry) {
        registry.add("app.external.tossplace-base-url", this::baseUrl);
        registry.add("app.external.tossplace-access-key", () -> ACCESS_KEY);
        registry.add("app.external.tossplace-access-secret", () -> SECRET_KEY);
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + PATH;
    }

    void reset() {
        merchantCalls.set(0);
        merchantBodies.clear();
        businessNumbers.clear();
        uninstalled.clear();
        items.set(MOCK_ITEMS);
        rawCatalog.set(null);
        catalogStatus.set(200);
        maxPageSize.set(Integer.MAX_VALUE);
        calls.set(0);
        failNext.set(0);
        lastAccessKey.set(null);
        lastSecretKey.set(null);
    }

    void stop() {
        server.stop(0);
    }

    // ---- 상품 JSON 만들기 (테스트가 items 를 바꿀 때) ----

    static String items(String... items) {
        return "[" + String.join(",", items) + "]";
    }

    /** 상품 하나. choices 는 옵션 그룹 하나("추가")의 선택지들 */
    static String item(String id, String title, String... choices) {
        String options = choices.length == 0 ? "[]"
                : "[{\"id\":\"G-" + id + "\",\"title\":\"추가\",\"choices\":[" + String.join(",", choices) + "]}]";
        return "{\"id\":\"" + id + "\",\"title\":\"" + title + "\",\"state\":\"ON_SALE\",\"enabled\":true,\"options\":" + options + "}";
    }

    static String choice(String id, String title) {
        return "{\"id\":\"" + id + "\",\"title\":\"" + title + "\",\"state\":\"ON_SALE\",\"enabled\":true}";
    }

    // ---- 응답 ----

    private void merchant(HttpExchange exchange, String id) throws IOException {
        merchantCalls.incrementAndGet();
        int status = uninstalled.contains(id) ? 403 : switch (id) {
            case "403" -> 403;
            case "404" -> 404;
            case "500" -> 500;
            default -> 200;
        };
        String body = status == 200
                ? merchantBodies.getOrDefault(id, "{\"resultType\":\"SUCCESS\",\"success\":{\"id\":" + id
                + ",\"name\":\"테스트 카페\",\"businessNumber\":\"" + businessNumbers.getOrDefault(id, "0000000000") + "\",\"ownerName\":\"대표\",\"displayName\":\"테스트 카페\",\"phoneNumber\":\"0200000000\"}}")
                : fail(status);
        send(exchange, status, body);
    }

    private void catalog(HttpExchange exchange) throws IOException {
        calls.incrementAndGet();
        if (failNext.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            send(exchange, 503, fail(503));
            return;
        }
        int status = catalogStatus.get();
        if (status != 200) {
            send(exchange, status, fail(status));
            return;
        }
        if (rawCatalog.get() != null) {
            send(exchange, 200, rawCatalog.get());
            return;
        }
        Map<String, String> query = query(exchange.getRequestURI().getRawQuery());
        int page = Integer.parseInt(query.getOrDefault("page", "1"));
        int size = Math.min(maxPageSize.get(), Integer.parseInt(query.getOrDefault("size", "100")));
        JsonNode all = JSON.readTree(items.get());
        ArrayNode slice = JSON.createArrayNode();
        for (int i = (page - 1) * size; i < Math.min(all.size(), page * size); i++) {
            slice.add(all.get(i));
        }
        send(exchange, 200, "{\"resultType\":\"SUCCESS\",\"success\":" + slice + "}");
    }

    private static String fail(int status) {
        return "{\"resultType\":\"FAIL\",\"error\":{\"errorCode\":\"" + status + "0\",\"reason\":\"실패\"}}";
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> result = new ConcurrentHashMap<>();
        if (raw != null) {
            for (String pair : raw.split("&")) {
                String[] kv = pair.split("=", 2);
                result.put(kv[0], kv.length > 1 ? kv[1] : "");
            }
        }
        return result;
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    /** 목업의 카탈로그 1페이지 상품 배열 */
    private static String mockItems() {
        try {
            JsonNode mappings = JsonMapper.builder().build()
                    .readTree(Files.readString(Path.of("..", "mock", "mappings", "tossplace.json"), StandardCharsets.UTF_8)).get("mappings");
            for (JsonNode mapping : mappings) {
                if (mapping.at("/request/urlPathPattern").asString("").endsWith("/catalog/items")
                        && "1".equals(mapping.at("/request/queryParameters/page/equalTo").asString(""))) {
                    return mapping.at("/response/jsonBody/success").toString();
                }
            }
            throw new IllegalStateException("목업에 카탈로그 1페이지가 없습니다");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
