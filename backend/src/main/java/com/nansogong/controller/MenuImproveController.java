package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentRunningJobResponse;
import com.nansogong.dto.MenuImproveCandidatesResponse;
import com.nansogong.dto.MenuImproveSuggestionResponse;
import com.nansogong.dto.MenuImproveSuggestionSummaryResponse;
import com.nansogong.service.AgentJobStartService;
import com.nansogong.service.MenuImproveService;
import com.nansogong.service.MenuImproveTargetService;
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

import java.util.List;

/** AI 메뉴 개선 추천 (#185, UF-16 2단계). 원가 · 이익이 나빠진 메뉴의 개선 방향 · 새 이름 · 참고 판매가. 토큰 필요, 내 매장만 */
@RestController
@RequestMapping("/api/stores/{storeId}/menus")
@RequiredArgsConstructor
public class MenuImproveController {

    private final MenuImproveService menuImproveService;
    private final MenuImproveTargetService menuImproveTargetService;

    /** 개선 후보: 원가율이 목표보다 높거나 1개당 이익이 28일 전보다 10% 이상 줄어든 판매 중 메뉴 (원가를 계산할 수 없는 메뉴는 excluded) */
    @GetMapping("/improve-candidates")
    public MenuImproveCandidatesResponse candidates(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return menuImproveTargetService.candidates(LoginMember.id(jwt), storeId);
    }

    /**
     * 추천 시작: 새로 시작하면 202, 같은 메뉴의 추천이 진행 중이면 그 작업을 200 으로. 후보가 아닌 메뉴는 400.
     * 진행은 GET /api/stores/{storeId}/agent/jobs/{jobId}, 끝나면 아래 목록 · 상세로 본다.
     */
    @PostMapping("/{menuId}/improve-suggestions")
    public ResponseEntity<AgentJobResponse> start(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long menuId) {
        AgentJobStartService.Started started = menuImproveService.start(LoginMember.id(jwt), storeId, menuId);
        return ResponseEntity.status(started.created() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(started.job());
    }

    /** 이 메뉴의 진행 중인 추천 작업 (#574, 05:00 자동 시작 포함): { runningJob }, 없으면 null. 진행 상태는 GET …/agent/jobs/{jobId} */
    @GetMapping("/{menuId}/improve-suggestions/running-job")
    public AgentRunningJobResponse running(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long menuId) {
        return menuImproveService.running(LoginMember.id(jwt), storeId, menuId);
    }

    /** 한 메뉴의 추천 목록 (최근 것부터) */
    @GetMapping("/{menuId}/improve-suggestions")
    public List<MenuImproveSuggestionSummaryResponse> list(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long menuId) {
        return menuImproveService.list(LoginMember.id(jwt), storeId, menuId);
    }

    /** 추천 상세: 개선 방향 · 새 이름과 지금 단가로 다시 계산한 원가 · 이익 · 참고 판매가 */
    @GetMapping("/{menuId}/improve-suggestions/{suggestionId}")
    public MenuImproveSuggestionResponse detail(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long menuId,
                                                @PathVariable Long suggestionId) {
        return menuImproveService.detail(LoginMember.id(jwt), storeId, menuId, suggestionId);
    }
}
