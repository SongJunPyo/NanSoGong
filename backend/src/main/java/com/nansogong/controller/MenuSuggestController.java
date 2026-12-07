package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentRunningJobResponse;
import com.nansogong.dto.MenuResponse;
import com.nansogong.dto.MenuGroupCostRatesRequest;
import com.nansogong.dto.MenuSettingRequest;
import com.nansogong.dto.MenuSettingResponse;
import com.nansogong.dto.MenuSuggestionAddRequest;
import com.nansogong.dto.MenuSuggestStartRequest;
import com.nansogong.dto.MenuSuggestionResponse;
import com.nansogong.dto.MenuSuggestionSummaryResponse;
import com.nansogong.service.AgentJobStartService;
import com.nansogong.service.MenuSettingService;
import com.nansogong.service.MenuSuggestService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** AI 신메뉴 추천 (#133, UF-16 2~5단계) · 메뉴 설정(목표 원가율). 토큰 필요, 내 매장만 */
@RestController
@RequestMapping("/api/stores/{storeId}/menus")
@RequiredArgsConstructor
public class MenuSuggestController {

    private final MenuSuggestService menuSuggestService;
    private final MenuSettingService menuSettingService;

    /**
     * 추천 시작: 새로 시작하면 202, 같은 매장의 추천이 진행 중이면 그 작업을 200 으로. 방향별 조건을 어기면 400.
     * 진행은 GET /api/stores/{storeId}/agent/jobs/{jobId}, 끝나면 아래 목록 · 상세로 본다.
     */
    @PostMapping("/new-menu-suggestions")
    public ResponseEntity<AgentJobResponse> start(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                  @Valid @RequestBody(required = false) MenuSuggestStartRequest request) {
        AgentJobStartService.Started started = menuSuggestService.start(LoginMember.id(jwt), storeId, request);
        return ResponseEntity.status(started.created() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(started.job());
    }

    /** 진행 중인 추천 작업 (#574): { runningJob }, 없으면 null. 진행 상태는 GET …/agent/jobs/{jobId} */
    @GetMapping("/new-menu-suggestions/running-job")
    public AgentRunningJobResponse running(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return menuSuggestService.running(LoginMember.id(jwt), storeId);
    }

    /** 추천 목록 (최근 것부터) */
    @GetMapping("/new-menu-suggestions")
    public List<MenuSuggestionSummaryResponse> list(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return menuSuggestService.list(LoginMember.id(jwt), storeId);
    }

    /** 추천 상세: 근거 · 레시피 초안 · 지금 단가로 계산한 원가 · 추천 판매가 */
    @GetMapping("/new-menu-suggestions/{suggestionId}")
    public MenuSuggestionResponse detail(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long suggestionId) {
        return menuSuggestService.detail(LoginMember.id(jwt), storeId, suggestionId);
    }

    /** 메뉴 추가하기: 처음 추가하면 201, 같은 추천으로 이미 추가했으면 그 메뉴를 200 으로 */
    @PostMapping("/new-menu-suggestions/{suggestionId}/menus")
    public ResponseEntity<MenuResponse> addMenu(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long suggestionId,
                                                @Valid @RequestBody MenuSuggestionAddRequest request) {
        MenuSuggestService.Added added = menuSuggestService.addMenu(LoginMember.id(jwt), storeId, suggestionId, request);
        return ResponseEntity.status(added.created() ? HttpStatus.CREATED : HttpStatus.OK).body(added.menu());
    }

    /** 메뉴 설정 (목표 원가율). 기본값을 정하지 않았으면 서버 기본값과 isDefault = true, 그룹 값을 정하지 않았으면 null */
    @GetMapping("/settings")
    public MenuSettingResponse setting(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return menuSettingService.get(LoginMember.id(jwt), storeId);
    }

    /** 기본 목표 원가율 저장 (그룹별 값은 그대로) */
    @PutMapping("/settings")
    public MenuSettingResponse updateSetting(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                             @Valid @RequestBody MenuSettingRequest request) {
        return menuSettingService.updateTargetCostRate(LoginMember.id(jwt), storeId, request.targetCostRate());
    }

    /** 그룹별 목표 원가율 저장 (#185, 우유 없는 음료 · 우유 든 음료 · 디저트). 세 칸을 한 번에, null 은 비운다 */
    @PutMapping("/settings/group-cost-rates")
    public MenuSettingResponse updateGroupCostRates(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                    @Valid @RequestBody MenuGroupCostRatesRequest request) {
        return menuSettingService.updateGroupRates(LoginMember.id(jwt), storeId, request);
    }
}
