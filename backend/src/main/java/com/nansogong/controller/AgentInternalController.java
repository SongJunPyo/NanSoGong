package com.nansogong.controller;

import com.nansogong.dto.PurchaseCommandTokenResponse;
import com.nansogong.dto.AgentHomeAnalysisContextResponse;
import com.nansogong.dto.AgentHomeAnalysisResult;
import com.nansogong.dto.AgentJobReportRequest;
import com.nansogong.dto.AgentJobReportResponse;
import com.nansogong.dto.AgentSalesAnalysisContextResponse;
import com.nansogong.dto.AgentSalesAnalysisResult;
import com.nansogong.dto.AgentSuggestionSaveRequest;
import com.nansogong.dto.AgentSuggestionSavedResponse;
import com.nansogong.dto.CouponConditionRequest;
import com.nansogong.dto.CouponContextResponse;
import com.nansogong.dto.CouponValidateResponse;
import com.nansogong.dto.MenuSuggestContextResponse;
import com.nansogong.dto.MenuSuggestTrendRequest;
import com.nansogong.dto.MenuSuggestTrendResponse;
import com.nansogong.dto.PurchaseContextResponse;
import com.nansogong.dto.PurchaseLookupRequest;
import com.nansogong.dto.PurchaseLookupResponse;
import com.nansogong.dto.PurchasePlanRequest;
import com.nansogong.dto.PurchaseValidateResponse;
import com.nansogong.dto.RecipeContextResponse;
import com.nansogong.dto.RecipeDraftValidateRequest;
import com.nansogong.dto.RecipeDraftValidateResponse;
import com.nansogong.dto.MenuImproveContextResponse;
import com.nansogong.service.AgentAnalysisService;
import com.nansogong.service.AgentHomeAnalysisService;
import com.nansogong.service.AgentJobService;
import com.nansogong.service.AgentSuggestionService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Python AI 워커가 부르는 내부 API (#34 · #35). X-Internal-Token 으로만 들어온다 (사용자 JWT 불가, SecurityConfig).
 * 모든 경로는 jobId 아래 → 매장 · 사용자는 ai_job 행에서 정한다.
 * 계약 예시: contracts/recipe-draft/ · contracts/new-menu/ · contracts/coupon-suggest/ · contracts/purchase-suggest/ · contracts/sales-analysis/ · contracts/home-analysis/
 */
@Hidden   // 사장님용 Swagger 에는 보이지 않게
@RestController
@RequestMapping("/internal/ai-jobs/{jobId}")
@RequiredArgsConstructor
public class AgentInternalController {

    private final AgentJobService agentJobService;
    private final AgentSuggestionService agentSuggestionService;
    private final AgentAnalysisService agentAnalysisService;
    private final AgentHomeAnalysisService agentHomeAnalysisService;

    @GetMapping("/recipe-context")
    public RecipeContextResponse recipeContext(@PathVariable Long jobId) {
        return agentJobService.recipeContext(jobId);
    }

    @PostMapping("/recipe-drafts/validate")
    public RecipeDraftValidateResponse validateRecipeDraft(@PathVariable Long jobId, @Valid @RequestBody RecipeDraftValidateRequest request) {
        return agentJobService.validateRecipeDraft(jobId, request);
    }

    /** #185 메뉴 개선 추천 맥락 (contracts/menu-improve/context.response.json). 원가를 계산할 수 없게 됐으면 409 */
    @GetMapping("/menu-improve-context")
    public MenuImproveContextResponse menuImproveContext(@PathVariable Long jobId) {
        return agentJobService.menuImproveContext(jobId);
    }

    /** #133 신메뉴 추천 맥락 (contracts/new-menu/context.response.json) */
    @GetMapping("/menu-suggest-context")
    public MenuSuggestContextResponse menuSuggestContext(@PathVariable Long jobId) {
        return agentJobService.menuSuggestContext(jobId);
    }

    /** #133 신메뉴 후보 키워드 트렌드 (contracts/new-menu/trends.*.json). 조회하지 못해도 200 + available=false */
    @PostMapping("/trends")
    public MenuSuggestTrendResponse menuSuggestTrends(@PathVariable Long jobId, @Valid @RequestBody MenuSuggestTrendRequest request) {
        return agentJobService.menuSuggestTrends(jobId, request);
    }

    /** #150 쿠폰 제안 맥락 (contracts/coupon-suggest/context.response.json) */
    @GetMapping("/coupon-context")
    public CouponContextResponse couponContext(@PathVariable Long jobId) {
        return agentJobService.couponContext(jobId);
    }

    /** #150 쿠폰 조건 후보 검증 (contracts/coupon-suggest/validate.*.json). 형식 오류는 400, 내용 문제는 200 + issues */
    @PostMapping("/coupon-conditions/validate")
    public CouponValidateResponse validateCouponCondition(@PathVariable Long jobId, @Valid @RequestBody CouponConditionRequest request) {
        return agentJobService.validateCouponCondition(jobId, request);
    }

    /** #305 발주 제안 맥락 (contracts/purchase-suggest/context.response.json). 거래처가 단골 가게로 바뀌었거나 살 품목이 없으면 409 */
    @GetMapping("/purchase-context")
    public PurchaseContextResponse purchaseContext(@PathVariable Long jobId) {
        return agentJobService.purchaseContext(jobId);
    }

    /**
     * #305 발주 제안 상품 확인 (contracts/purchase-suggest/lookup.request.json · search.request.json).
     * 응답은 실행기 결과 모양 (contracts/executor). 조회 실패 · 로그인 필요도 200 + status
     */
    @PostMapping("/purchase-lookups")
    public PurchaseLookupResponse purchaseLookup(@PathVariable Long jobId, @Valid @RequestBody PurchaseLookupRequest request) {
        return agentJobService.purchaseLookup(jobId, request);
    }

    /** #305 발주 계획 검증 (contracts/purchase-suggest/validate.*.json). 형식 오류는 400, 내용 문제는 200 + issues */
    @PostMapping("/purchase-plans/validate")
    public PurchaseValidateResponse validatePurchasePlan(@PathVariable Long jobId, @Valid @RequestBody PurchasePlanRequest request) {
        return agentJobService.validatePurchasePlan(jobId, request);
    }

    /** AI 워커가 주문서 명령의 토큰 · 본문을 받는다 (#408, contracts/purchase-execute). 다른 작업 · 명령 404, 결과를 받은 명령 409 COMMAND_FINISHED */
    @GetMapping("/commands/{commandId}/token")
    public PurchaseCommandTokenResponse commandToken(@PathVariable Long jobId, @PathVariable java.util.UUID commandId) {
        return agentJobService.commandTokenFor(jobId, commandId);
    }

    @PostMapping("/reports")
    public AgentJobReportResponse report(@PathVariable Long jobId, @Valid @RequestBody AgentJobReportRequest request) {
        return agentJobService.report(jobId, request);
    }

    @PostMapping("/suggestions")
    public AgentSuggestionSavedResponse saveSuggestion(@PathVariable Long jobId, @Valid @RequestBody AgentSuggestionSaveRequest request) {
        return agentSuggestionService.saveFromJob(jobId, request);
    }

    /** #247 운영 분석(매출) 맥락 (contracts/sales-analysis/context.response.json): 매출 · 원가 · 비용 · 증감 · 부족한 자료 + 검토 대기 제안 */
    @GetMapping("/sales-analysis-context")
    public AgentSalesAnalysisContextResponse salesAnalysisContext(@PathVariable Long jobId,
            @RequestHeader(value = "X-Sales-Workflow-Version", defaultValue = "0") int workflowVersion) {
        return agentAnalysisService.salesContext(jobId, workflowVersion);
    }

    /**
     * #247 운영 분석(매출) 결과 저장 (contracts/sales-analysis/result.request.json). 같은 작업이 다시 보내면 처음 저장한 결과를 돌려준다.
     * 결과를 저장해야 완료(SUCCEEDED) 보고를 받는다
     */
    @PostMapping("/analysis-result")
    public AgentSalesAnalysisResult saveAnalysisResult(@PathVariable Long jobId, @Valid @RequestBody AgentSalesAnalysisResult request) {
        return agentAnalysisService.saveResult(jobId, request);
    }

    /** #165 운영 분석(홈) 맥락 (contracts/home-analysis/context.response.json): 오늘 매출 · 재고 확인 대상 · 미입고 발주 · 날씨 · 공휴일 · 부족한 자료 + 결정 대기 제안 */
    @GetMapping("/home-analysis-context")
    public AgentHomeAnalysisContextResponse homeAnalysisContext(@PathVariable Long jobId) {
        return agentHomeAnalysisService.context(jobId);
    }

    /**
     * #165 운영 분석(홈) 결과 저장 (contracts/home-analysis/result.request.json). 같은 작업이 다시 보내면 처음 저장한 결과를 돌려준다.
     * 결과를 저장해야 완료(SUCCEEDED) 보고를 받는다
     */
    @PostMapping("/home-analysis-result")
    public AgentHomeAnalysisResult saveHomeAnalysisResult(@PathVariable Long jobId, @Valid @RequestBody AgentHomeAnalysisResult request) {
        return agentHomeAnalysisService.saveResult(jobId, request);
    }
}
