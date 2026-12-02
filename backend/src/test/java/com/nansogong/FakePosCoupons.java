package com.nansogong;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 쿠폰 POS 등록 테스트용 가짜 POS (POST · GET /pos/v1/coupons, 목업 mock/mappings/pos.json 과 같은 모양).
 * 같은 Idempotency-Key 는 한 번만 등록한다 (실제 POS · 목업과 같은 약속). 테스트마다 등록 응답 방식을 바꿀 수 있다.
 */
final class FakePosCoupons {

    enum Mode {
        /** 201 등록 */
        OK,
        /** 422 지원 안 함 */
        UNSUPPORTED,
        /** 400 우리 요청 오류 */
        BAD_REQUEST,
        /** 등록은 하지만 응답을 늦게 준다 (클라이언트 시간 초과 → 결과 모름) */
        SLOW_BUT_REGISTERED,
        /** 503 (등록 안 함, 결과 모름) */
        DOWN
    }

    final AtomicReference<Mode> mode = new AtomicReference<>(Mode.OK);
    /** 조회(GET)도 503 으로 답한다 (결과를 계속 모름) */
    final AtomicReference<Boolean> lookupDown = new AtomicReference<>(false);
    final AtomicInteger posts = new AtomicInteger();
    final AtomicInteger gets = new AtomicInteger();
    final List<String> postedKeys = new CopyOnWriteArrayList<>();
    final List<String> postedBodies = new CopyOnWriteArrayList<>();
    /** Idempotency-Key → POS 쿠폰 번호 (등록된 것) */
    final Map<String, String> registered = new ConcurrentHashMap<>();
    private final AtomicInteger seq = new AtomicInteger(100);
    private final HttpServer server;

    FakePosCoupons() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.createContext("/pos/v1/coupons", exchange -> {
            try {
                if ("POST".equals(exchange.getRequestMethod())) {
                    post(exchange);
                } else {
                    get(exchange);
                }
            } finally {
                exchange.close();
            }
        });
        server.start();
    }

    private void post(HttpExchange exchange) throws IOException {
        posts.incrementAndGet();
        String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
        postedKeys.add(key);
        postedBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        switch (mode.get()) {
            case UNSUPPORTED -> send(exchange, 422, "{\"code\":\"UNSUPPORTED_COUPON_CONDITION\",\"message\":\"이 POS 는 시간대 제한 쿠폰을 지원하지 않습니다.\"}");
            case BAD_REQUEST -> send(exchange, 400, "{\"code\":\"INVALID\",\"message\":\"쿠폰 요청이 올바르지 않습니다.\"}");
            case DOWN -> send(exchange, 503, "{}");
            case SLOW_BUT_REGISTERED -> {
                String code = register(key);
                sleep(3000);
                send(exchange, 201, "{\"posCouponId\":\"" + code + "\",\"status\":\"REGISTERED\"}");
            }
            case OK -> send(exchange, 201, "{\"posCouponId\":\"" + register(key) + "\",\"status\":\"REGISTERED\",\"idempotencyKey\":\"" + key + "\"}");
        }
    }

    private void get(HttpExchange exchange) throws IOException {
        gets.incrementAndGet();
        if (lookupDown.get()) {
            send(exchange, 503, "{}");
            return;
        }
        String query = exchange.getRequestURI().getRawQuery();
        String key = query == null ? null : URLDecoder.decode(query.replaceFirst("^idempotencyKey=", ""), StandardCharsets.UTF_8);
        String code = key == null ? null : registered.get(key);
        send(exchange, 200, code == null ? "{\"coupons\":[]}"
                : "{\"coupons\":[{\"posCouponId\":\"" + code + "\",\"idempotencyKey\":\"" + key + "\",\"status\":\"REGISTERED\"}]}");
    }

    /** 같은 키는 한 번만 등록한다 */
    private String register(String key) {
        return registered.computeIfAbsent(key, k -> "C-" + seq.incrementAndGet());
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/pos/v1";
    }

    void reset() {
        mode.set(Mode.OK);
        lookupDown.set(false);
        posts.set(0);
        gets.set(0);
        postedKeys.clear();
        postedBodies.clear();
        registered.clear();
    }

    void stop() {
        server.stop(0);
    }
}
