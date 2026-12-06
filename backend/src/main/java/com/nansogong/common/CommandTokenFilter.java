package com.nansogong.common;

import com.nansogong.dto.PurchaseCommandTokenClaims;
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
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 실행기 → /executor/** 인증 (#465). 경로의 명령 번호와 X-Command-Token 을 PurchaseCommandTokenService.verify 로 확인하고,
 * 그 토큰이 허락한 범위(PurchaseCommandTokenClaims)를 호출자로 둔다.
 * - 토큰이 없거나 틀리거나 만료 · 폐기 · 다른 명령의 토큰이면 401
 * - 토큰 값은 로그에 남기지 않는다
 */
public class CommandTokenFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Command-Token";
    private static final Pattern PATH = Pattern.compile("^/executor/commands/([^/]+)(/.*)?$");

    private final BiFunction<UUID, String, Optional<PurchaseCommandTokenClaims>> verifier;

    public CommandTokenFilter(BiFunction<UUID, String, Optional<PurchaseCommandTokenClaims>> verifier) {
        this.verifier = verifier;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<PurchaseCommandTokenClaims> claims = commandId(request.getRequestURI())
                .flatMap(id -> verifier.apply(id, request.getHeader(HEADER)));
        if (claims.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":\"INVALID_COMMAND_TOKEN\",\"message\":\"명령 토큰을 확인할 수 없습니다\"}");
            return;
        }
        var auth = UsernamePasswordAuthenticationToken.authenticated(claims.get(), null, List.of(new SimpleGrantedAuthority("ROLE_EXECUTOR")));
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static Optional<UUID> commandId(String uri) {
        Matcher m = PATH.matcher(uri == null ? "" : uri);
        if (!m.matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(m.group(1)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
