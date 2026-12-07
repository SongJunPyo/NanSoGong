package com.nansogong;

import com.sun.net.httpserver.HttpServer;
import org.springframework.test.context.DynamicPropertyRegistry;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 주문서 테스트용 가짜 실행기 (#408). POST /commands 만 둔다 (contracts/executor 주고받기 "명령 받기").
 * 받은 명령 본문 · X-Command-Token 을 기록하고, 응답 코드는 respond 로 차례대로 정한다 (비면 202).
 */
final class FakeExecutor {

    record Received(String token, String body) {}

    private final HttpServer server;
    final List<Received> received = new CopyOnWriteArrayList<>();
    private final ConcurrentLinkedDeque<Integer> statuses = new ConcurrentLinkedDeque<>();

    FakeExecutor() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/commands", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            received.add(new Received(exchange.getRequestHeaders().getFirst("X-Command-Token"), body));
            Integer status = statuses.poll();
            int code = status == null ? 202 : status;
            byte[] reply = code == 202 ? new byte[0] : "{\"code\":\"ERROR\",\"message\":\"fake\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, reply.length == 0 ? -1 : reply.length);
            if (reply.length > 0) {
                exchange.getResponseBody().write(reply);
            }
            exchange.close();
        });
        server.start();
    }

    /** 다음 요청들의 응답 코드 (차례대로, 다 쓰면 202) */
    void respond(int... codes) {
        for (int code : codes) {
            statuses.add(code);
        }
    }

    void reset() {
        received.clear();
        statuses.clear();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void register(DynamicPropertyRegistry registry) {
        registry.add("app.purchase.executor-base-url", this::baseUrl);
    }
}
