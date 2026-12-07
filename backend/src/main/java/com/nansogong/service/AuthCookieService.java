package com.nansogong.service;

import com.nansogong.common.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

@Service
@RequiredArgsConstructor
public class AuthCookieService {
    public static final String NAME = "nansogong-refresh";
    private final AppProperties props;
    public String read(HttpServletRequest request) {
        if (request.getCookies() == null) return null;
        String token = null;
        for (var cookie : request.getCookies()) if (NAME.equals(cookie.getName())) {
            if (token != null) return null; // 같은 이름의 쿠키가 둘이면 모호한 인증을 거절한다.
            token = cookie.getValue();
        }
        return token;
    }
    public void write(HttpServletResponse response, AuthSessionService.IssuedSession session) {
        expireOther(response);   // 새 쿠키보다 먼저: Partitioned 를 모르는 브라우저는 둘을 같은 쿠키로 보므로 순서가 바뀌면 새 쿠키가 지워진다
        var cookie = base(session.refreshToken());
        if (session.remember()) cookie.maxAge(Duration.between(Instant.now(), session.expiresAt()));
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.build().toString());
        noStore(response);
    }
    public void clear(HttpServletResponse response) {
        expireOther(response);
        response.addHeader(HttpHeaders.SET_COOKIE, base("").maxAge(Duration.ZERO).build().toString());
        noStore(response);
    }
    public void noStore(HttpServletResponse response) { response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store"); }
    private ResponseCookie.ResponseCookieBuilder base(String value) {
        return ResponseCookie.from(NAME, value).httpOnly(true).secure(props.session().cookieSecure())
                .sameSite(props.session().cookieSameSite()).partitioned(partitioned())
                .path("/api/auth"); // Domain 없이 호스트 범위만 사용
    }
    /**
     * SameSite=None 은 다른 사이트 안(토스 POS 탭 iframe)에서 쓰려는 설정이다 (#562).
     * 서드파티 쿠키를 막는 브라우저도 받도록 Partitioned(CHIPS)를 붙인다 → 띄운 사이트마다 따로 저장된다
     */
    private boolean partitioned() { return "None".equals(props.session().cookieSameSite()); }
    /**
     * Partitioned 쿠키와 파티션 없는 쿠키는 이름이 같아도 따로 저장되어 둘 다 전송된다 → read() 가 모호하다고 거절한다.
     * 그래서 쓸 때마다 반대쪽 쿠키를 지운다.
     * - None: 파티션 없는 쿠키를 지운다. Lax 로 발급된 기존 로그인도 다음 갱신 한 번으로 옮겨 간다
     * - Lax · Strict: None 으로 운영하다 되돌린 경우(또는 배포 중 옛 인스턴스)에 남은 Partitioned 쿠키를 지운다.
     *   Partitioned 는 Secure 에서만 생기므로 Secure=false(로컬 HTTP)면 보내지 않는다
     */
    private void expireOther(HttpServletResponse response) {
        boolean otherPartitioned = !partitioned();
        if (otherPartitioned && !props.session().cookieSecure()) return;
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(NAME, "").httpOnly(true).secure(true)
                .sameSite("None").partitioned(otherPartitioned).path("/api/auth").maxAge(Duration.ZERO).build().toString());
    }
}
