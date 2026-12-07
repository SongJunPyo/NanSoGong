package com.nansogong.controller;

import com.nansogong.dto.MallSessionToken;
import com.nansogong.dto.PurchaseCommandTokenClaims;
import com.nansogong.dto.PurchaseMallSessionResponse;
import com.nansogong.exception.PurchaseCommandFinishedException;
import com.nansogong.service.IntegrationMallConnectService;
import com.nansogong.service.PurchaseCheckoutResultService;
import com.nansogong.service.PurchaseCommandTokenService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;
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
    private final PurchaseCommandTokenService commandTokens;
    private final PurchaseCheckoutResultService resultService;

    /**
     * 쇼핑몰 연결 토큰 + 명령 확인 칸. 결과를 받은 명령 409 COMMAND_FINISHED, 연결 없음 · 끊음 409 MALL_AUTH_REQUIRED,
     * 만료 409 MALL_SESSION_EXPIRED (실행기는 NEEDS_AUTH 로 보고)
     */
    @GetMapping("/mall-session")
    public PurchaseMallSessionResponse mallSession(@AuthenticationPrincipal PurchaseCommandTokenClaims claims) {
        if (commandTokens.isFinished(claims.commandId())) {
            throw new PurchaseCommandFinishedException();
        }
        MallSessionToken token = mallConnectService.sessionTokenFor(claims.storeId(), claims.mallKey());
        return new PurchaseMallSessionResponse(claims.commandId(), claims.storeId(), claims.commandType(), claims.commandExpiresAt(),
                claims.mallKey(), token.accessToken(), token.expiresAt());
    }

    /**
     * 실행기 결과 보고 (#408, contracts/executor 주고받기 "결과 보고"). 반영하면 200 (같은 결과 재전송도 200),
     * 모양 · 명령 불일치 400 VALIDATION_ERROR, 이미 다른 결과 409 RESULT_CONFLICT. 토큰 오류는 필터가 401
     */
    @PostMapping("/result")
    public ResponseEntity<Void> result(@AuthenticationPrincipal PurchaseCommandTokenClaims claims, @RequestBody Map<String, Object> body) {
        resultService.accept(claims, body);
        return ResponseEntity.ok().build();
    }
}
