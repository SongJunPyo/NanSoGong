package com.nansogong.controller;

import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.service.IntegrationService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 매장 연동 목록 (읽기 전용). 토큰 필요, 내 매장만. 인증값 · 참조(auth_ref)는 주지 않는다 */
@RestController
@RequestMapping("/api/stores/{storeId}/integrations")
@RequiredArgsConstructor
public class IntegrationController {

    private final IntegrationService integrationService;

    /** ?provider=TOSS_PLACE 로 한 종류만 (POS 메뉴 연결 화면이 POS 연동을 고를 때) */
    @GetMapping
    public List<IntegrationConnectionResponse> list(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                    @RequestParam(required = false) IntegrationProvider provider) {
        return integrationService.getMyConnections(Long.valueOf(jwt.getSubject()), storeId, provider);
    }
}
