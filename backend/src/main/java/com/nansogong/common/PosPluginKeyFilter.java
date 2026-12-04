package com.nansogong.common;

import com.nansogong.dto.PosPluginCaller;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * 우리 토스 POS 플러그인 → /api/pos-plugin/** 인증 (#393). X-Plugin-Key 는 사장님이 앱에서 연동마다 발급한 키다
 * (IntegrationService.issuePluginKey). 키의 SHA-256 으로 연결된 토스 연동을 찾아 그 연동을 호출자(PosPluginCaller)로 둔다.
 * - 키가 없거나 모르는 키 · 해제한 연동의 키면 401
 * - 키 값은 로그에 남기지 않는다
 */
public class PosPluginKeyFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Plugin-Key";

    private final Function<String, Optional<PosPluginCaller>> callerOfKey;

    public PosPluginKeyFilter(Function<String, Optional<PosPluginCaller>> callerOfKey) {
        this.callerOfKey = callerOfKey;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<PosPluginCaller> caller = callerOfKey.apply(request.getHeader(HEADER));
        if (caller.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":\"INVALID_PLUGIN_KEY\",\"message\":\"플러그인 키가 없거나 올바르지 않습니다. 난소공 앱에서 발급한 키를 플러그인 설정에 넣어 주세요\"}");
            return;
        }
        var auth = UsernamePasswordAuthenticationToken.authenticated(caller.get(), null, List.of(new SimpleGrantedAuthority("ROLE_POS_PLUGIN")));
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
