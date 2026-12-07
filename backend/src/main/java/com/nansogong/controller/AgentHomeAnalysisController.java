package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.AgentHomeAnalysisResponse;
import com.nansogong.service.AgentHomeAnalysisService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 홈 AI 운영 분석 시작 (#165). 운영 분석 작업(OPERATIONS_ANALYSIS, scope HOME)을 시작한다. 결과는 홈 브리핑(GET …/home/briefing)의 aiAnalysis 로 본다.
 * 오류는 { code, message } (AgentAnalysisException → GlobalExceptionHandler): 남의 매장 403 FORBIDDEN.
 * 다시 분석(refresh=true)의 AI 접수 실패는 503 · 500 REQUEST_FAILED.
 */
@RestController
@RequestMapping("/api/stores/{storeId}/agent/home-analysis")
@RequiredArgsConstructor
public class AgentHomeAnalysisController {

    private final AgentHomeAnalysisService agentHomeAnalysisService;

    @PostMapping
    @Operation(summary = "홈 AI 분석 시작",
            description = "홈 화면이 진입할 때 부릅니다. 오늘 작업이 하나도 없을 때만 새로 시작합니다 (매장당 하루 한 번, 실패해도 다시 자동 시작하지 않음). "
                    + "refresh=true(다시 분석)는 진행 중이 아니면 새로 시작합니다. 새로 시작하면 202, 아니면 200. "
                    + "본문은 홈 브리핑의 aiAnalysis 와 같은 모양입니다 (결과 · 진행 중 · 실패 · 오래됨). 진행은 GET …/agent/jobs/{jobId} 로 봅니다. "
                    + "자동 시작이 AI 접수에 실패해도 200 으로 failedJob 을 줍니다.")
    public ResponseEntity<AgentHomeAnalysisResponse> start(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                           @RequestParam(defaultValue = "false") boolean refresh) {
        AgentHomeAnalysisService.Started started = agentHomeAnalysisService.start(LoginMember.id(jwt), storeId, refresh);
        return ResponseEntity.status(started.created() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(started.analysis());
    }
}
