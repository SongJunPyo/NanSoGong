package com.nansogong;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 토스 POS 연결 테스트용 가짜 토스플레이스 Open API (GET …/merchants/{merchantId}).
 * 목업(mock/mappings/tossplace.json)과 같이 merchantId 403 · 404 · 500 은 그 상태로 실패하고, 나머지 숫자는 그 번호의 매장을 돌려준다.
 * 받은 요청 수와 마지막 인증 헤더를 기억한다.
 */
final class FakeTossPlace {

    static final String PATH = "/api-public/openapi/v1";   // 실제 토스 경로. 목업 경로(/tossplace/…)가 아니라 실제 키를 보낸다
    static final String ACCESS_KEY = "test-access-key";
    static final String SECRET_KEY = "test-secret-key";

    final AtomicInteger calls = new AtomicInteger();
    final AtomicReference<String> lastAccessKey = new AtomicReference<>();
    final AtomicReference<String> lastSecretKey = new AtomicReference<>();
    /** merchantId → 본문을 바꿔 돌려줄 때 (응답 모양이 틀린 경우) */
    final Map<String, String> bodies = new ConcurrentHashMap<>();
    private final HttpServer server;

    FakeTossPlace() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext(PATH + "/merchants/", exchange -> {
            calls.incrementAndGet();
            lastAccessKey.set(exchange.getRequestHeaders().getFirst("x-access-key"));
            lastSecretKey.set(exchange.getRequestHeaders().getFirst("x-secret-key"));
            String id = exchange.getRequestURI().getPath().substring((PATH + "/merchants/").length());
            int status = switch (id) {
                case "403" -> 403;
                case "404" -> 404;
                case "500" -> 500;
                default -> 200;
            };
            String body = status == 200
                    ? bodies.getOrDefault(id, "{\"resultType\":\"SUCCESS\",\"success\":{\"id\":" + id
                    + ",\"name\":\"테스트 카페\",\"businessNumber\":\"0000000000\",\"ownerName\":\"대표\",\"displayName\":\"테스트 카페\",\"phoneNumber\":\"0200000000\"}}")
                    : "{\"resultType\":\"FAIL\",\"error\":{\"errorCode\":\"" + status + "0\",\"reason\":\"실패\"}}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    /** app.external.tossplace-base-url 에 넣을 주소 */
    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + PATH;
    }

    void reset() {
        calls.set(0);
        lastAccessKey.set(null);
        lastSecretKey.set(null);
        bodies.clear();
    }

    void stop() {
        server.stop(0);
    }
}
