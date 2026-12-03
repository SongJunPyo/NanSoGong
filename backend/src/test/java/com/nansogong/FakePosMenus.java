package com.nansogong;

import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * POS 메뉴 연결 테스트용 가짜 POS (GET /pos/v1/menus).
 * 기본 응답은 커밋된 목업(mock/mappings/pos.json)의 GET /pos/v1/menus 본문 그대로다 (메뉴 5개 · 옵션 3개).
 * 테스트마다 응답 본문 · 상태 코드를 바꿀 수 있고, 받은 요청 수를 센다.
 */
final class FakePosMenus {

    static final String MOCK_MENUS = mockMenusBody();

    final AtomicReference<String> body = new AtomicReference<>(MOCK_MENUS);
    final AtomicInteger status = new AtomicInteger(200);
    final AtomicInteger calls = new AtomicInteger();
    /** 이 수만큼 다음 요청은 503 으로 답한다 (한 연동만 실패시킬 때) */
    final AtomicInteger failNext = new AtomicInteger();
    private final HttpServer server;

    FakePosMenus() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/pos/v1/menus", exchange -> {
            calls.incrementAndGet();
            boolean fail = failNext.getAndUpdate(n -> Math.max(0, n - 1)) > 0;
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(fail ? 503 : status.get(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    /** app.external.pos-base-url 에 넣을 주소 */
    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/pos/v1";
    }

    /** 커밋된 목업 응답으로 되돌린다 */
    void reset() {
        body.set(MOCK_MENUS);
        status.set(200);
        calls.set(0);
        failNext.set(0);
    }

    void stop() {
        server.stop(0);
    }

    private static String mockMenusBody() {
        try {
            JsonNode mappings = JsonMapper.builder().build()
                    .readTree(Files.readString(Path.of("..", "mock", "mappings", "pos.json"), StandardCharsets.UTF_8)).get("mappings");
            for (JsonNode mapping : mappings) {
                if ("/pos/v1/menus".equals(mapping.at("/request/urlPath").asString()) && "GET".equals(mapping.at("/request/method").asString())) {
                    return mapping.at("/response/jsonBody").toString();
                }
            }
            throw new IllegalStateException("목업에 GET /pos/v1/menus 가 없습니다");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
