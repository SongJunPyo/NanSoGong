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
 */
final class FakeMall {

    record Reply(int status, String body) {}

    private final Map<String, Reply> replies = new ConcurrentHashMap<>();
    final List<String> requests = new CopyOnWriteArrayList<>();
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
            requests.add(query == null ? path : path + "?" + query);
            Reply reply = replies.getOrDefault(path, new Reply(404, "{\"code\":\"PRODUCT_NOT_FOUND\",\"message\":\"없음\"}"));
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

    void reset() {
        replies.clear();
        requests.clear();
    }

    void stop() {
        server.stop(0);
    }
}
