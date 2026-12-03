package com.nansogong.controller;

import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentSalesAnalysisResponse;
import com.nansogong.dto.AgentSalesAnalysisStage;
import com.nansogong.dto.AgentSalesAnalysisResult;
import java.util.List;
import com.nansogong.dto.AgentSalesAnalysisStartRequest;
import com.nansogong.service.AgentAnalysisService;
import com.nansogong.service.AgentJobStartService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 매출 AI 원인 분석 · 운영 제안 (#247, 화면 연결 #215). 운영 분석 작업(OPERATIONS_ANALYSIS, scope SALES)을 시작하고 결과를 조회한다.
 * 오류는 { code, message } (AgentAnalysisExceptionHandler): 기간 · 형식 오류 400 INVALID_REQUEST, 남의 매장 403 FORBIDDEN.
 */
@RestController
@RequestMapping("/api/stores/{storeId}/agent/sales-analysis")
@RequiredArgsConstructor
public class AgentAnalysisController {

    private final AgentAnalysisService agentAnalysisService;

    @PostMapping
    @Operation(summary = "매출 AI 분석 시작",
            description = "새로 시작하면 202, 같은 기간 · 비교 기간이 진행 중이면 그 작업을 200 으로 줍니다. 진행은 GET …/agent/jobs/{jobId} 로 봅니다. "
                    + "기간은 양 끝 포함 최대 366일, compareFrom · compareTo 는 함께 넣거나 함께 뺍니다. "
                    + "두 기간 모두 어제(한국 날짜)까지만 됩니다 (오늘이 들면 400, 조회도 같음).")
    public ResponseEntity<AgentJobResponse> start(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                  @Valid @RequestBody AgentSalesAnalysisStartRequest request) {
        AgentJobStartService.Started started = agentAnalysisService.startSales(memberId(jwt), storeId, request);
        return ResponseEntity.status(started.created() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(started.job());
    }

    @GetMapping
    @Operation(summary = "매출 AI 분석 결과",
            description = "같은 기간 · 비교 기간의 가장 최근 완료 결과(result, 없으면 null)와 진행 중 작업(runningJob)을 줍니다. "
                    + "다시 분석하는 동안이나 새 분석이 실패해도 이전 결과를 계속 줍니다. actions[].suggestionStatus 는 가리키는 제안의 지금 상태입니다. stale 은 결과를 만든 뒤 매출 · 비용 자료가 바뀌었으면 true 입니다.")
    public AgentSalesAnalysisResponse result(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate compareFrom,
                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate compareTo,
                                             @RequestParam(required = false) AgentSalesAnalysisStage stage,
                                             @RequestParam(required = false) List<AgentSalesAnalysisResult.ActionType> actionTypes,
                                             @RequestParam(required = false) Long diagnosisJobId) {
        return agentAnalysisService.salesResult(memberId(jwt), storeId, from, to, compareFrom, compareTo, stage, actionTypes, diagnosisJobId);
    }

    private Long memberId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());   // 토큰의 subject = 회원 번호
    }
}
