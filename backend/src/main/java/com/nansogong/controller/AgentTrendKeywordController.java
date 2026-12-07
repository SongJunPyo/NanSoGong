package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.AgentTrendKeywordsResponse;
import com.nansogong.service.AgentTrendKeywordService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 카페 트렌드 키워드 조회 (#441). 신메뉴 추천 화면의 키워드 버튼(#442)이 읽는다.
 * 오류는 { code, message } (AgentAnalysisException → GlobalExceptionHandler): 남의 매장 403 FORBIDDEN.
 */
@RestController
@RequestMapping("/api/stores/{storeId}/agent/trend-keywords")
@RequiredArgsConstructor
public class AgentTrendKeywordController {

    private final AgentTrendKeywordService agentTrendKeywordService;

    @GetMapping
    @Operation(summary = "카페 트렌드 키워드",
            description = "요즘 이슈인 카페 메뉴 · 재료 키워드 1 ~ 4개와 근거 글입니다. 전국 공통 결과를 2주에 한 번 만들어 둔 것을 읽기만 합니다. "
                    + "보관된 결과가 없으면 200 { baseDate: null, keywords: [] } 입니다 (화면은 버튼을 숨깁니다).")
    public AgentTrendKeywordsResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return agentTrendKeywordService.view(LoginMember.id(jwt), storeId);
    }
}
