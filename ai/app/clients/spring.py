"""Python → Spring 내부 API 약속 (#34 ② · #35).

여기에는 "어떤 함수가 있어야 하는가" 만 적는다 (Protocol = 인터페이스).
실제 HTTP 구현은 app/clients/spring_http.py, 테스트는 tests/fakes.py 의 가짜 구현을 쓴다.
모든 호출은 jobId(Spring ai_job_id) 기준이다. 매장 · 사용자는 Spring 이 ai_job 행에서 정한다 (요청 본문 값을 믿지 않음).
"""

from typing import Protocol

from app.models.coupon import CouponCondition, CouponContext, CouponValidation
from app.models.executor import LookupProductResult, SearchProductsResult
from app.models.home_analysis import HomeAnalysisContext, HomeAnalysisResult
from app.models.job import JobReport
from app.models.menu_improve import MenuImproveContext
from app.models.new_menu import MenuSuggestContext, TrendResult
from app.models.purchase import (
    ProductLookupRequest,
    ProductSearchRequest,
    PurchaseContext,
    PurchasePlan,
    PurchaseValidation,
)
from app.models.purchase_item import ItemLookupRequest, ItemPlan, ItemPurchaseContext, ItemSearchRequest, ItemValidation
from app.models.recipe import RecipeContext, RecipeDraft, RecipeValidation
from app.models.sales_analysis import SalesAnalysisContext, SalesAnalysisResult
from app.models.suggestion import SavedSuggestion, SuggestionSave


class SpringRejected(Exception):
    """Spring 이 요청을 받지 않겠다고 답했다 (400 요청 오류 · 404 없는 작업 · 409 끝난 작업 · 순서 역전).

    다시 보내도 결과가 같으므로 재시도하지 않는다. 네트워크 오류 · 401 · 5xx 는 이 예외가 아니다 (다시 시도한다).
    """


class SpringClient(Protocol):
    def get_recipe_context(self, job_id: int) -> RecipeContext:
        """GET /internal/ai-jobs/{jobId}/recipe-context"""
        ...

    def get_menu_suggest_context(self, job_id: int) -> MenuSuggestContext:
        """GET /internal/ai-jobs/{jobId}/menu-suggest-context (신메뉴 추천)"""
        ...

    def get_trends(self, job_id: int, keywords: list[str]) -> TrendResult:
        """POST /internal/ai-jobs/{jobId}/trends (신메뉴 추천). 조회하지 못해도 200 · available=false 로 온다"""
        ...

    def get_menu_improve_context(self, job_id: int) -> MenuImproveContext:
        """GET /internal/ai-jobs/{jobId}/menu-improve-context (메뉴 개선 추천). 원가를 계산할 수 없게 됐으면 409"""
        ...

    def validate_recipe(self, job_id: int, draft: RecipeDraft) -> RecipeValidation:
        """POST /internal/ai-jobs/{jobId}/recipe-drafts/validate"""
        ...

    def get_coupon_context(self, job_id: int) -> CouponContext:
        """GET /internal/ai-jobs/{jobId}/coupon-context (쿠폰 제안)"""
        ...

    def validate_coupon(self, job_id: int, condition: CouponCondition) -> CouponValidation:
        """POST /internal/ai-jobs/{jobId}/coupon-conditions/validate"""
        ...

    def get_purchase_context(self, job_id: int) -> PurchaseContext:
        """GET /internal/ai-jobs/{jobId}/purchase-context (발주 제안, contracts/purchase-suggest/)"""
        ...

    def lookup_product(self, job_id: int, request: ProductLookupRequest) -> LookupProductResult:
        """POST /internal/ai-jobs/{jobId}/purchase-lookups (상품 하나 조회). 응답은 실행기 결과 모양 그대로.

        Spring 이 주문 방식(API · BROWSER)에 맞게 처리하고 결과를 받을 때까지 기다렸다가 돌려준다 (계약 README 가정).
        """
        ...

    def search_products(self, job_id: int, request: ProductSearchRequest) -> SearchProductsResult:
        """POST /internal/ai-jobs/{jobId}/purchase-lookups (같은 거래처 안에서 검색). 조회와 같은 주소 · 같은 기다림이다."""
        ...

    def validate_purchase_plan(self, job_id: int, plan: PurchasePlan) -> PurchaseValidation:
        """POST /internal/ai-jobs/{jobId}/purchase-plans/validate"""
        ...

    # 품목 단위 발주 제안 (#460, contracts/purchase-suggest/item/). 주소는 위와 같고 모양만 다르다.
    # Spring(#463)이 바꾸기 전에는 부르지 않는다. 그래프를 바꿀 때 위 거래처 단위 메서드를 지우고 이 메서드로 바꾼다

    def get_item_purchase_context(self, job_id: int) -> ItemPurchaseContext:
        """GET /internal/ai-jobs/{jobId}/purchase-context (품목 하나 + 주 거래처 + 제휴몰)"""
        ...

    def lookup_item_product(self, job_id: int, request: ItemLookupRequest) -> LookupProductResult:
        """POST /internal/ai-jobs/{jobId}/purchase-lookups (상품 하나 조회, 쇼핑몰은 supplierId · mallKey). 응답은 실행기 결과 모양 그대로"""
        ...

    def search_item_products(self, job_id: int, request: ItemSearchRequest) -> SearchProductsResult:
        """POST /internal/ai-jobs/{jobId}/purchase-lookups (쇼핑몰 하나에서 검색). 조회와 같은 주소 · 같은 기다림이다"""
        ...

    def validate_item_plan(self, job_id: int, plan: ItemPlan) -> ItemValidation:
        """POST /internal/ai-jobs/{jobId}/purchase-plans/validate (후보마다 통과 여부 · 문제 · 계산)"""
        ...

    def get_sales_analysis_context(self, job_id: int) -> SalesAnalysisContext:
        """GET /internal/ai-jobs/{jobId}/sales-analysis-context (매출 AI 분석). 진행 중인 매출 분석 작업이 아니면 409"""
        ...

    def save_analysis_result(self, job_id: int, result: SalesAnalysisResult) -> None:
        """POST /internal/ai-jobs/{jobId}/analysis-result (매출 AI 분석 결과 → ai_job.result).

        같은 작업이 다시 보내면 Spring 이 처음 저장한 결과를 200 으로 돌려준다 (다시 보내도 안전하다).
        """
        ...

    def get_home_analysis_context(self, job_id: int) -> HomeAnalysisContext:
        """GET /internal/ai-jobs/{jobId}/home-analysis-context (홈 AI 운영 분석). 진행 중인 홈 분석 작업이 아니면 409"""
        ...

    def save_home_analysis_result(self, job_id: int, result: HomeAnalysisResult) -> None:
        """POST /internal/ai-jobs/{jobId}/home-analysis-result (홈 AI 운영 분석 결과 → ai_job.result).

        같은 작업이 다시 보내면 Spring 이 처음 저장한 결과를 200 으로 돌려준다 (다시 보내도 안전하다).
        """
        ...

    def save_suggestion(self, job_id: int, suggestion: SuggestionSave) -> SavedSuggestion:
        """POST /internal/ai-jobs/{jobId}/suggestions"""
        ...

    def report(self, job_id: int, report: JobReport) -> None:
        """POST /internal/ai-jobs/{jobId}/reports"""
        ...
