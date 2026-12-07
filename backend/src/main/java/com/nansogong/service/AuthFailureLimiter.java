package com.nansogong.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.List;

/**
 * 비밀번호를 틀린 횟수를 세어, 10분 안에 5번 틀리면 남은 시간 동안 막는다 (#533).
 * 계정을 영구히 잠그지 않는다: 남이 일부러 틀려 사장님이 못 들어오게 만들 수 있기 때문이다.
 * 접속 IP 별 제한은 하지 않는다. 서버는 프록시(nginx · ALB) 뒤에 있어 모든 요청이 같은 IP 로 보이고, IP 기준 제한은 WAF 가 맡는다.
 * 키에는 아이디 원문 대신 HMAC 값을 쓴다.
 */
@Service
@RequiredArgsConstructor
public class AuthFailureLimiter {

    static final int MAX_FAILURES = 5;
    static final Duration WINDOW = Duration.ofMinutes(10);
    private static final DefaultRedisScript<Long> COUNT = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            return count
            """, Long.class);

    private final StringRedisTemplate redis;
    private final AuthCredentialService credentials;

    /** 이미 다 틀렸으면 비밀번호를 비교하기 전에 막는다 */
    public void check(String scope, String subject) {
        String count = redis.opsForValue().get(key(scope, subject));
        if (count != null && Long.parseLong(count) >= MAX_FAILURES) throw tooMany();
    }

    /** 틀린 횟수를 하나 올린다. 이번이 마지막 허용 횟수였으면 429 로 알린다 */
    public void failed(String scope, String subject) {
        Long count = redis.execute(COUNT, List.of(key(scope, subject)), String.valueOf(WINDOW.toMillis()));
        if (count == null || count >= MAX_FAILURES) throw tooMany();
    }

    public void passed(String scope, String subject) { redis.delete(key(scope, subject)); }

    private String key(String scope, String subject) {
        return "auth:failures:" + scope + ":" + credentials.fingerprint("auth-failures-" + scope, subject);
    }

    private static ResponseStatusException tooMany() {
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "비밀번호를 여러 번 틀렸어요. 10분 뒤에 다시 시도해 주세요");
    }
}
