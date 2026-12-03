package com.nansogong.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * 우리 토스 POS 플러그인 → /api/pos-plugin/** 인증 (#393). X-Plugin-Key 를 app.tossplace.plugin-key (환경변수 POS_PLUGIN_KEY) 와 비교한다.
 * 키 하나를 모든 매장의 플러그인이 같이 쓴다. 어느 매장인지는 요청의 merchantId 로, 연결된 토스 연동이 있는 매장만 찾는다 (InternalTokenFilter 와 같은 방식).
 * - 키가 설정되지 않은 서버는 플러그인 API 를 모두 401 (빈 값끼리 일치하는 일을 막는다)
 * - MessageDigest.isEqual: 상수 시간 비교. 키 값은 로그에 남기지 않는다
 */
public class PosPluginKeyFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Plugin-Key";

    private final byte[] expected;

    public PosPluginKeyFilter(String expectedKey) {
        this.expected = expectedKey == null ? new byte[0] : expectedKey.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = request.getHeader(HEADER);
        if (expected.length == 0 || key == null || !MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8), expected)) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":\"INVALID_PLUGIN_KEY\",\"message\":\"플러그인 키가 없거나 올바르지 않습니다\"}");
            return;
        }
        var auth = UsernamePasswordAuthenticationToken.authenticated("pos-plugin", null, List.of(new SimpleGrantedAuthority("ROLE_POS_PLUGIN")));
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
