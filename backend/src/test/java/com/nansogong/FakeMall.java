package com.nansogong;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 발주 제안 테스트용 가짜 쇼핑몰(/shop/v1) · 거래처 서버(/supplier/v1) (#305). 실제 목업(WireMock) 없이 응답을 경로별로 정해 둔다.
 * 검색(/shop/v1/products?keyword=)은 쿼리 없이 경로로 찾는다. 정해 두지 않은 경로는 404 PRODUCT_NOT_FOUND.
 * 같은 경로라도 방식(POST · GET)마다 다른 응답을 정할 수 있고(on(method, …)), 응답을 늦출 수 있다(delay, 발주 보내기 시간 초과 #408).
 * calls 에 "방식 경로?쿼리", idempotencyKeys 에 받은 Idempotency-Key 헤더를 남긴다.
 */
final class FakeMall {

    record Reply(int status, String body) {}

    private final Map<String, Reply> replies = new ConcurrentHashMap<>();
    final List<String> requests = new CopyOnWriteArrayList<>();
    final List<String> calls = new CopyOnWriteArrayList<>();
    final List<String> idempotencyKeys = new CopyOnWriteArrayList<>();
    private final Map<String, Long> delays = new ConcurrentHashMap<>();
    private final HttpServer server;

    FakeMall() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getRawQuery();
            String method = exchange.getRequestMethod();
            requests.add(query == null ? path : path + "?" + query);
            calls.add(method + " " + (query == null ? path : path + "?" + query));
            String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
            if (key != null) {
                idempotencyKeys.add(key);
            }
            Reply reply = replies.getOrDefault(method + " " + path,
                    replies.getOrDefault(path, new Reply(404, "{\"code\":\"PRODUCT_NOT_FOUND\",\"message\":\"없음\"}")));
            Long delay = delays.get(method + " " + path);
            if (delay != null) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            if (!path.startsWith("/supplier/")) {   // 실제 목업(mock/mappings/supplier.json)처럼 거래처 응답에는 Content-Type 이 없다
                exchange.getResponseHeaders().add("Content-Type", "application/json");
            }
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void on(String path, int status, String body) {
        replies.put(path, new Reply(status, body));
    }

    /** 이 방식 · 경로에만 쓰는 응답 (경로만 정한 응답보다 먼저) */
    void on(String method, String path, int status, String body) {
        replies.put(method + " " + path, new Reply(status, body));
    }

    /** 이 방식 · 경로의 응답을 ms 만큼 늦춘다 */
    void delay(String method, String path, long ms) {
        delays.put(method + " " + path, ms);
    }

    long count(String methodAndPath) {
        return calls.stream().filter(c -> c.equals(methodAndPath) || c.startsWith(methodAndPath + "?")).count();
    }

    void reset() {
        replies.clear();
        requests.clear();
        calls.clear();
        idempotencyKeys.clear();
        delays.clear();
    }

    void stop() {
        server.stop(0);
    }
}
