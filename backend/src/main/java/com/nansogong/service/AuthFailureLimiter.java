package com.nansogong.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.List;

/**
 * 비밀번호를 틀린 횟수를 세어, 10분 안에 5번 틀리면 남은 시간 동안 막는다 (#533).
 * <ul>
 *   <li>비밀번호를 비교하기 <b>전에</b> 횟수를 먼저 올린다 ({@link #begin}). 동시에 요청을 많이 보내도 6번째부터는 비교 없이 429 가 된다.
 *       맞으면 {@link Attempt#passed()} 가 센 횟수를 지운다.</li>
 *   <li>계정을 영구히 잠그지 않는다: 남이 일부러 틀려 사장님이 못 들어오게 만들 수 있기 때문이다.
 *       그래도 아이디만 알면 10분마다 5번씩 틀려 계속 막을 수는 있다 (고정 창이라 첫 실패부터 10분).</li>
 *   <li>접속 IP 별 제한은 하지 않는다. 서버는 프록시(nginx · ALB) 뒤에 있어 모든 요청이 같은 IP 로 보이고, IP 기준 제한은 WAF 가 맡는다.</li>
 *   <li>Redis 에 닿지 못하면 제한을 건너뛰고 로그인은 허용한다 (fail-open). 로그인 자체가 막히는 것보다 낫다고 보고, 경고 로그만 남긴다.</li>
 *   <li>키에는 아이디 원문 대신 HMAC 값을 쓴다.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthFailureLimiter {

    static final int MAX_FAILURES = 5;
    static final Duration WINDOW = Duration.ofMinutes(10);
    /** 횟수를 올리고, 처음이면 만료를 건다. {올린 횟수, 남은 ms} */
    private static final DefaultRedisScript<List> RESERVE = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            return {count, redis.call('PTTL', KEYS[1])}
            """, List.class);

    private final StringRedisTemplate redis;
    private final AuthCredentialService credentials;

    /** 비밀번호를 비교하기 전에 시도 한 번을 예약한다. 이미 다 썼으면 429 */
    public Attempt begin(String scope, String subject) {
        String key = key(scope, subject);
        List<?> result;
        try {
            result = redis.execute(RESERVE, List.of(key), String.valueOf(WINDOW.toMillis()));
        } catch (DataAccessException e) {
            log.warn("비밀번호 실패 횟수를 셀 수 없어 제한 없이 진행합니다 (scope={})", scope, e);
            return new Attempt(null, 0, 0);
        }
        long count = ((Number) result.get(0)).longValue();
        long remainingMillis = ((Number) result.get(1)).longValue();
        Attempt attempt = new Attempt(key, count, remainingMillis);
        if (count > MAX_FAILURES) throw attempt.tooMany();
        return attempt;
    }

    private String key(String scope, String subject) {
        return "auth:failures:" + scope + ":" + credentials.fingerprint("auth-failures-" + scope, subject);
    }

    /** 예약한 시도 한 번. 비밀번호를 비교한 뒤 둘 중 하나를 부른다 */
    public final class Attempt {
        private final String key;
        private final long count;
        private final long remainingMillis;

        private Attempt(String key, long count, long remainingMillis) {
            this.key = key;
            this.count = count;
            this.remainingMillis = remainingMillis;
        }

        /** 틀렸다. 횟수는 이미 올렸으니, 이번이 마지막 허용 횟수였으면 429 로 알린다 */
        public void failed() {
            if (count >= MAX_FAILURES) throw tooMany();
        }

        /** 맞혔다. 센 횟수를 지운다 */
        public void passed() {
            if (key == null) return;
            try {
                redis.delete(key);
            } catch (DataAccessException e) {
                log.warn("비밀번호 실패 횟수를 지우지 못했습니다", e);
            }
        }

        private ResponseStatusException tooMany() {
            long seconds = Math.max(1, (remainingMillis + 999) / 1000);
            long minutes = Math.max(1, (seconds + 59) / 60);
            return new TooManyFailures(minutes, seconds);
        }
    }

    /** 429 와 함께 Retry-After(초) 헤더를 보낸다 */
    static final class TooManyFailures extends ResponseStatusException {
        private final long retryAfterSeconds;

        TooManyFailures(long minutes, long retryAfterSeconds) {
            super(HttpStatus.TOO_MANY_REQUESTS, "비밀번호를 여러 번 틀렸어요. " + minutes + "분 뒤에 다시 시도해 주세요");
            this.retryAfterSeconds = retryAfterSeconds;
        }

        @Override
        public HttpHeaders getHeaders() {
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
            return headers;
        }
    }
}
