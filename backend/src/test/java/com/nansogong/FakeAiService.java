package com.nansogong;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * AI 작업 테스트용 가짜 Python AI 서비스 (POST /jobs, #82 · POST /forecast, #93 · POST /trend-keywords, #441).
 * 기본은 202. 테스트마다 다음 응답(상태 코드 · 본문)을 차례로 넣어 둘 수 있고, 받은 요청 본문 · 토큰 헤더를 모은다.
 */
final class FakeAiService {

    record Reply(int status, String body) {}

    final ConcurrentLinkedQueue<Reply> replies = new ConcurrentLinkedQueue<>();
    final List<String> paths = new CopyOnWriteArrayList<>();
    final List<String> bodies = new CopyOnWriteArrayList<>();
    final List<String> tokens = new CopyOnWriteArrayList<>();
    final AtomicInteger calls = new AtomicInteger();
    /** 응답을 골라 간 요청 수. 늦게 답하는 요청이 다음 테스트의 응답을 가져가지 않게 기다릴 때 쓴다 */
    final AtomicInteger picked = new AtomicInteger();
    /** 넣어 둔 응답이 없을 때 요청 본문으로 응답을 만든다 (예: 백필처럼 요청마다 dataAsOf · 기간이 다를 때). null 이면 기본 202 */
    final AtomicReference<Function<String, Reply>> responder = new AtomicReference<>();
    /** 응답을 보내기 직전에 돌린다 (예: 워커 보고가 먼저 도착한 상황) */
    final AtomicReference<Runnable> beforeReply = new AtomicReference<>(() -> {});
    private final HttpServer server;

    FakeAiService() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        HttpHandler handler = exchange -> {
            calls.incrementAndGet();
            paths.add(exchange.getRequestURI().getPath());
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            bodies.add(body);
            tokens.add(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            beforeReply.get().run();
            Reply reply = replies.poll();
            picked.incrementAndGet();
            if (reply == null && responder.get() != null) {
                reply = responder.get().apply(body);
            }
            if (reply == null) {
                reply = new Reply(202, "{\"status\":\"PENDING\"}");
            }
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        };
        server.createContext("/jobs", handler);
        server.createContext("/forecast", handler);   // 수요예측 (#93). 테스트가 응답을 넣어 둔다
        server.createContext("/trend-keywords", handler);   // 트렌드 키워드 (#441). 테스트가 응답을 넣어 둔다
        server.start();
    }

    /** app.ai-service.base-url 에 넣을 주소 */
    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void reply(int status, String code) {
        replies.add(new Reply(status, "{\"code\":\"" + code + "\",\"message\":\"테스트\"}"));
    }

    void reset() {
        replies.clear();
        paths.clear();
        bodies.clear();
        tokens.clear();
        calls.set(0);
        picked.set(0);
        beforeReply.set(() -> {});
        responder.set(null);
    }

    void stop() {
        server.stop(0);
    }
}
