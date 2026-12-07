package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.IntegrationMallConnectRequest;
import com.nansogong.dto.IntegrationMallConnectStartResponse;
import com.nansogong.dto.IntegrationMallConnectionResponse;
import com.nansogong.service.IntegrationMallConnectService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 제휴 쇼핑몰 연결 "난소공과 연결하기" (#465). 토큰 필요, 내 매장만. 연결 토큰 · 저장 위치는 주지 않는다.
 * 끊기는 기존 POST /api/stores/{storeId}/integrations/{integrationId}/disconnect 를 쓴다.
 */
@RestController
@RequestMapping("/api/stores/{storeId}/integrations/malls")
@RequiredArgsConstructor
public class IntegrationMallController {

    private final IntegrationMallConnectService mallConnectService;

    /** 제휴몰별 연결 상태 (설정 순서). 연결한 적 없으면 NOT_CONNECTED */
    @GetMapping
    public List<IntegrationMallConnectionResponse> list(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return mallConnectService.getMallConnections(LoginMember.id(jwt), storeId);
    }

    /** 연결 시작: 쇼핑몰 허락 화면 주소를 준다. 화면은 그 주소로 이동한다 */
    @PostMapping("/{mallKey}/connect-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public IntegrationMallConnectStartResponse start(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                     @PathVariable String mallKey) {
        return mallConnectService.startConnect(LoginMember.id(jwt), storeId, mallKey);
    }

    /** 연결 콜백: 쇼핑몰이 돌려준 state · code 로 연결 토큰을 받아 보관한다 */
    @PostMapping("/{mallKey}/connections")
    public IntegrationMallConnectionResponse complete(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                      @PathVariable String mallKey,
                                                      @Valid @RequestBody IntegrationMallConnectRequest request) {
        return mallConnectService.completeConnect(LoginMember.id(jwt), storeId, mallKey, request.state(), request.code());
    }
}
