package com.nansogong.controller;

import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.dto.IntegrationPluginKeyResponse;
import com.nansogong.dto.IntegrationTossPlaceConnectRequest;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.service.IntegrationService;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 매장 연동 목록 · 토스 POS 연결 · 해제 · 플러그인 키 발급. 토큰 필요, 내 매장만. 인증값 · 참조(auth_ref)는 주지 않는다 */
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

    /** 토스 POS 연결 (#351). 토스에서 가맹점을 확인한 뒤 저장하고, 커밋 뒤 POS 메뉴를 한 번 불러온다 */
    @PostMapping("/toss-place")
    @ResponseStatus(HttpStatus.CREATED)
    public IntegrationConnectionResponse connectTossPlace(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                          @Valid @RequestBody IntegrationTossPlaceConnectRequest request) {
        return integrationService.connectTossPlace(Long.valueOf(jwt.getSubject()), storeId, request.merchantId());
    }

    /** 연결 해제 (#351). 행 · 지난 판매는 남긴다 */
    @PostMapping("/{integrationId}/disconnect")
    public IntegrationConnectionResponse disconnect(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                    @PathVariable Long integrationId) {
        return integrationService.disconnect(Long.valueOf(jwt.getSubject()), storeId, integrationId);
    }

    /** 토스 POS 플러그인 키 발급 · 다시 발급 (#393). 키 원문은 이 응답에만 한 번 나온다. 전에 발급한 키는 바로 못 쓴다 */
    @PostMapping("/{integrationId}/plugin-key")
    @ResponseStatus(HttpStatus.CREATED)
    public IntegrationPluginKeyResponse issuePluginKey(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                       @PathVariable Long integrationId) {
        return integrationService.issuePluginKey(Long.valueOf(jwt.getSubject()), storeId, integrationId);
    }
}
