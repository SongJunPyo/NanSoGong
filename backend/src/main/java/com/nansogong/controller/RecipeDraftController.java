package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentRunningJobResponse;
import com.nansogong.service.AgentJobStartService;
import com.nansogong.service.RecipeDraftService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** AI 레시피 초안 요청 (#82). 토큰 필요, 내 매장의 기본 메뉴만 */
@RestController
@RequestMapping("/api/stores/{storeId}/menus/{menuId}/recipe-drafts")
@RequiredArgsConstructor
public class RecipeDraftController {

    private final RecipeDraftService recipeDraftService;

    /**
     * 초안 요청: 새로 시작하면 202, 같은 메뉴의 초안이 이미 진행 중이면 그 작업을 200 으로.
     * 진행은 GET /api/stores/{storeId}/agent/jobs/{jobId}, 결과는 끝난 뒤 suggestionId 로 제안 조회.
     */
    @PostMapping
    public ResponseEntity<AgentJobResponse> request(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long menuId) {
        AgentJobStartService.Started started = recipeDraftService.requestDraft(LoginMember.id(jwt), storeId, menuId);
        return ResponseEntity.status(started.created() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(started.job());
    }

    /** 이 메뉴의 진행 중인 초안 작업 (#574): { runningJob }, 없으면 null. 진행 상태는 GET …/agent/jobs/{jobId} */
    @GetMapping("/running-job")
    public AgentRunningJobResponse running(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long menuId) {
        return recipeDraftService.runningDraft(LoginMember.id(jwt), storeId, menuId);
    }
}
