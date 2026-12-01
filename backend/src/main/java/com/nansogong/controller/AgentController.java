package com.nansogong.controller;

import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentSuggestionResponse;
import com.nansogong.model.SuggestionStatus;
import com.nansogong.model.SuggestionType;
import com.nansogong.service.AgentJobService;
import com.nansogong.service.AgentSuggestionService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * AI 작업 진행 · 제안 조회 (#82, 화면용). 토큰 필요, 내 매장 것만.
 * 레시피 초안 · 쿠폰 · 발주 제안이 같이 쓰는 공통 주소다 (작업을 시작하는 주소는 각 도메인에 있다).
 */
@RestController
@RequestMapping("/api/stores/{storeId}/agent")
@RequiredArgsConstructor
public class AgentController {

    private final AgentJobService agentJobService;
    private final AgentSuggestionService agentSuggestionService;

    /** 작업 진행: 상태 · 현재 단계 · 오류 코드 · 결과 제안 번호 */
    @GetMapping("/jobs/{jobId}")
    public AgentJobResponse job(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long jobId) {
        return agentJobService.get(memberId(jwt), storeId, jobId);
    }

    /**
     * 제안 목록 (홈 알림 · 제안 전체보기). ?type=STOCK_ALERT&type=PURCHASE (유형별) · ?status=PENDING (상태별, 없으면 대체된 옛 버전만 빼고 모두).
     * 정렬은 긴급도(URGENT → WARNING → NORMAL) → 표시 순서(priority) → 최근 순으로 고정이다
     */
    @GetMapping("/suggestions")
    public Page<AgentSuggestionResponse> suggestions(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                     @RequestParam(name = "type", required = false) List<SuggestionType> types,
                                                     @RequestParam(name = "status", required = false) List<SuggestionStatus> statuses,
                                                     @PageableDefault(size = 20) Pageable pageable) {
        return agentSuggestionService.list(memberId(jwt), storeId, types, statuses, pageable);
    }

    /** 제안 한 버전: 내용(payload) · 근거(evidence) · 상태 · 버전 */
    @GetMapping("/suggestions/{suggestionId}")
    public AgentSuggestionResponse suggestion(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long suggestionId) {
        return agentSuggestionService.get(memberId(jwt), storeId, suggestionId);
    }

    private Long memberId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());   // 토큰의 subject = 회원 번호
    }
}
