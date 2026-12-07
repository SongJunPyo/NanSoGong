package com.nansogong.controller;

import com.nansogong.dto.AgentAnalysisSettingRequest;
import com.nansogong.dto.AgentAnalysisSettingResponse;
import com.nansogong.dto.AgentWeeklySalesAnalysisResponse;
import com.nansogong.service.AgentWeeklySalesAnalysisService;
import com.nansogong.dto.AgentJobResponse;
import com.nansogong.dto.AgentSalesAnalysisResponse;
import com.nansogong.dto.AgentSalesAnalysisStage;
import com.nansogong.dto.AgentSalesAnalysisResult;
import java.util.List;
import com.nansogong.dto.AgentSalesAnalysisStartRequest;
import com.nansogong.service.AgentAnalysisService;
import com.nansogong.service.AgentAnalysisSettingService;
import com.nansogong.service.AgentJobStartService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import com.nansogong.exception.AgentAnalysisException;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 매출 AI 원인 분석 · 운영 제안 (#247, 화면 연결 #215). 운영 분석 작업(OPERATIONS_ANALYSIS, scope SALES)을 시작하고 결과를 조회한다.
 * 회원별 분석 설정(꺼 둔 분류, #304)도 여기서 조회 · 저장한다.
 * 오류는 { code, message } (AgentAnalysisExceptionHandler): 기간 · 형식 오류 400 INVALID_REQUEST, 남의 매장 403 FORBIDDEN.
 */
@RestController
@RequestMapping("/api/stores/{storeId}/agent/sales-analysis")
@RequiredArgsConstructor
public class AgentAnalysisController {

    private final AgentAnalysisService agentAnalysisService;
    private final AgentAnalysisSettingService agentAnalysisSettingService;
    private final AgentWeeklySalesAnalysisService weeklyService;

    @PostMapping({"", "/staged"})
    @Operation(summary = "매출 AI 분석 시작",
            description = "새로 시작하면 202, 같은 단계·분석/비교 기간의 작업(운영 제안은 기준 진단과 정규화한 선택 주제도 같음)이 진행 중이면 200으로 줍니다. 진행은 GET …/agent/jobs/{jobId} 로 봅니다. "
                    + "기간은 양 끝 포함 최대 366일, compareFrom · compareTo 는 함께 넣거나 함께 뺍니다. "
                    + "두 기간 모두 어제(한국 날짜)까지만 됩니다 (오늘이 들면 400, 조회도 같음).")
    public ResponseEntity<AgentJobResponse> start(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                  @Valid @RequestBody AgentSalesAnalysisStartRequest request, HttpServletRequest httpRequest) {
        requireStagedRoute(httpRequest, request.stage());
        AgentJobStartService.Started started = agentAnalysisService.startSales(memberId(jwt), storeId, request);
        return ResponseEntity.status(started.created() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(started.job());
    }

    @GetMapping({"", "/staged"})
    @Operation(summary = "매출 AI 분석 결과",
            description = "같은 업무 키(단계·분석/비교 기간, 운영 제안의 기준 진단·선택 주제)의 최근 완료 결과(result, 없으면 null)와 진행 중 작업(runningJob)을 줍니다. "
                    + "다시 분석하는 동안이나 새 분석이 실패해도 이전 결과를 계속 줍니다. actions[].suggestionStatus 는 가리키는 제안의 지금 상태입니다. stale 은 결과를 만든 뒤 매출 · 비용 자료가 바뀌었으면 true 입니다.")
    public AgentSalesAnalysisResponse result(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate compareFrom,
                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate compareTo,
                                             @RequestParam(required = false) AgentSalesAnalysisStage stage,
                                             @RequestParam(required = false) List<AgentSalesAnalysisResult.ActionType> actionTypes,
                                             @RequestParam(required = false) Long diagnosisJobId, HttpServletRequest httpRequest) {
        requireStagedRoute(httpRequest, stage);
        return agentAnalysisService.salesResult(memberId(jwt), storeId, from, to, compareFrom, compareTo, stage, actionTypes, diagnosisJobId);
    }

    @GetMapping("/weekly")
    @Operation(summary = "주간 매출 AI 분석 · 알림 조회", description = "저장된 주간 결과와 이번 회차 상태만 조회합니다. AI 생성은 시작하지 않습니다.")
    public AgentWeeklySalesAnalysisResponse weekly(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return weeklyService.view(memberId(jwt), storeId);
    }

    @GetMapping("/settings")
    @Operation(summary = "매출 AI 분석 설정 조회",
            description = "로그인한 회원이 이 매장에서 꺼 둔 분석 분류(disabledCategories)를 줍니다. 정한 적이 없으면 빈 배열(모두 켬)과 BALANCED 모드입니다.")
    public AgentAnalysisSettingResponse settings(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return agentAnalysisSettingService.get(memberId(jwt), storeId);
    }

    @PutMapping("/settings")
    @Operation(summary = "매출 AI 분석 설정 저장",
            description = "mode는 BALANCED(기본)·SALES_FOCUSED(매출 추이 우선)이며 생략하면 기존 모드를 유지합니다. 꺼 둘 분석 분류 전체를 보냅니다 (빈 배열이면 모두 켬). 값: SALES_TREND · COST_LABOR · PROMOTION · PURCHASE_INVENTORY · CASH_FLOW. "
                    + "분석 결과 조회는 이 분류의 원인(causes) · 운영 제안(actions)을 빼고 줍니다. 분석은 매장 단위로 모든 분류를 만들며 이 설정은 AI 호출과 무관합니다.")
    public AgentAnalysisSettingResponse updateSettings(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                       @Valid @RequestBody AgentAnalysisSettingRequest request) {
        return agentAnalysisSettingService.update(memberId(jwt), storeId, request.disabledCategories(), request.mode());
    }

    private void requireStagedRoute(HttpServletRequest request, AgentSalesAnalysisStage stage) {
        if (request.getRequestURI().endsWith("/staged") && (stage == null || stage == AgentSalesAnalysisStage.COMBINED)) {
            throw AgentAnalysisException.invalid("단계별 진단 또는 운영 제안의 단계를 선택해 주세요");
        }
    }

    private Long memberId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());   // 토큰의 subject = 회원 번호
    }
}
