package com.nansogong;

import com.sun.net.httpserver.HttpServer;
import org.springframework.test.context.DynamicPropertyRegistry;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 쇼핑몰 연결 테스트용 가짜 데모 쇼핑몰 (#465). POST /api/connect/token 만 둔다.
 * 응답은 reply 로 정하고, 마지막으로 받은 본문을 lastBody 에 남긴다. HTTP/2 업그레이드 요청은 실제 쇼핑몰처럼 끊는다.
 * register 는 제휴몰 0번(새벽곳간)을 이 서버로 돌린다: base-url 은 브라우저용 가짜 주소, server-base-url 이 이 서버.
 */
final class FakeMallConnect {

    static final String BROWSER_BASE_URL = "http://mall.test";

    private final HttpServer server;
    private final AtomicReference<Integer> status = new AtomicReference<>(200);
    private final AtomicReference<String> body = new AtomicReference<>("{}");
    final AtomicReference<String> lastBody = new AtomicReference<>();
    /** 정하면 받은 code 로 응답을 만든다 (동시 연결 테스트: code 마다 다른 계정 · 토큰) */
    private final AtomicReference<java.util.function.Function<String, String>> byCode = new AtomicReference<>();

    FakeMallConnect() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/api/connect/token", exchange -> {
            // 실제 데모 쇼핑몰(Next.js)처럼 HTTP/2 업그레이드(h2c) 요청은 응답 없이 끊는다
            if (exchange.getRequestHeaders().containsKey("Upgrade")) {
                exchange.close();
                return;
            }
            String received = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastBody.set(received);
            var function = byCode.get();
            java.util.regex.Matcher code = java.util.regex.Pattern.compile("\"code\":\"([^\"]*)\"").matcher(received);
            String reply = function != null && code.find() ? function.apply(code.group(1)) : body.get();
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    void reply(int status, String body) {
        this.status.set(status);
        this.body.set(body);
        this.byCode.set(null);
    }

    void replyByCode(java.util.function.Function<String, String> bodyOfCode) {
        this.status.set(200);
        this.byCode.set(bodyOfCode);
    }

    void register(DynamicPropertyRegistry registry) {
        registry.add("app.purchase.partner-malls[0].key", () -> "saebyeok");
        registry.add("app.purchase.partner-malls[0].name", () -> "새벽곳간");
        registry.add("app.purchase.partner-malls[0].base-url", () -> BROWSER_BASE_URL);
        registry.add("app.purchase.partner-malls[0].server-base-url", () -> "http://127.0.0.1:" + server.getAddress().getPort());
    }

    void stop() {
        server.stop(0);
    }
}
