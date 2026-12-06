package com.nansogong.controller;

import com.nansogong.dto.MallSessionToken;
import com.nansogong.dto.PurchaseCommandTokenClaims;
import com.nansogong.dto.PurchaseMallSessionResponse;
import com.nansogong.service.IntegrationMallConnectService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 실행기 전용 API (#465). 명령 전용 토큰(X-Command-Token, CommandTokenFilter)으로만 들어온다. 사용자 JWT · 내부 토큰으로는 못 들어온다.
 * 매장 · 쇼핑몰은 경로가 아니라 토큰이 정한다 (다른 매장 · 쇼핑몰의 연결 토큰을 받을 수 없다).
 */
@RestController
@RequestMapping("/executor/commands/{commandId}")
@RequiredArgsConstructor
public class PurchaseExecutorController {

    private final IntegrationMallConnectService mallConnectService;

    /** 쇼핑몰 연결 토큰. 연결 없음 · 끊음 409 MALL_AUTH_REQUIRED, 만료 409 MALL_SESSION_EXPIRED (실행기는 NEEDS_AUTH 로 보고) */
    @GetMapping("/mall-session")
    public PurchaseMallSessionResponse mallSession(@AuthenticationPrincipal PurchaseCommandTokenClaims claims) {
        MallSessionToken token = mallConnectService.sessionTokenFor(claims.storeId(), claims.mallKey());
        return new PurchaseMallSessionResponse(claims.commandId(), claims.mallKey(), token.accessToken(), token.expiresAt());
    }
}
