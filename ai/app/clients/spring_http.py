"""Python → Spring 내부 API 의 HTTP 구현 (Spring AgentInternalController, PR #56).

- 인증: X-Internal-Token 헤더 = INTERNAL_API_TOKEN (Spring app.internal.token 과 같은 값)
- 요청 JSON 은 camelCase, 금액 · 수량 Decimal 은 문자열("200")로 보낸다 (contracts/recipe-draft · coupon-suggest README: Spring 이 받음)
- 오류 구분
  - 400 · 404 · 409 → SpringRejected: 다시 보내도 같은 답 (요청 오류 · 없는 작업 · 끝난 작업 · 순서 역전)
  - 401 · 5xx · 연결 오류 · 시간 초과 → httpx 예외 그대로: 토큰 설정이나 일시 장애라 나중에 다시 시도한다
- 요청 · 응답 본문은 예외 메시지 · 로그에 넣지 않는다 (메뉴 · 재료 정보가 섞인다). 방법 · 경로 · 상태 코드만 남긴다
"""

import httpx
from pydantic import BaseModel

from app.clients.spring import SpringRejected
from app.models.coupon import CouponCondition, CouponContext, CouponValidation
from app.models.executor import LookupProductResult, SearchProductsResult
from app.models.home_analysis import HomeAnalysisContext, HomeAnalysisResult
from app.models.job import JobReport
from app.models.menu_improve import MenuImproveContext
from app.models.new_menu import MenuSuggestContext, TrendRequest, TrendResult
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
from app.security import INTERNAL_TOKEN_HEADER

REJECTED_STATUSES = frozenset({400, 404, 409})
DEFAULT_TIMEOUT = httpx.Timeout(10.0)
# 무거운 조회용. 맥락 조회(*-context)는 모두 이 값을 쓴다. 여러 표를 한 번에 모아서
# 공용 DB(터널)에서는 기본 10초를 넘을 수 있다. 매출 맥락은 분석·비교 기간의 매출/원가/비용을 집계하고,
# 신메뉴 맥락은 최근 28일 · 그 앞 28일 판매를 집계한다. 쿠폰 맥락은 쿼리를 30번쯤 보내고, 쿠폰 조건 검증도 20번쯤 보낸다
# (검증은 저장하지 않아 다시 보내도 안전하다). 홈 분석 맥락은 날씨 · 공휴일 외부 API(각각 최대 13초)를 차례로 부르고,
# 트렌드 조회는 Spring 이 네이버 데이터랩 응답을 기다린다.
# 연결·전송 제한은 유지하고 이 조회의 응답 대기만 늘린다. 저장 · 보고 · 그 밖의 검증은 기본 10초를 쓴다.
CONTEXT_TIMEOUT = httpx.Timeout(10.0, read=60.0)
# 상품 조회는 Spring 이 실행기 결과를 기다렸다가 답한다. 그 기다리는 시간(미정)보다 길게 잡는다는 가정이다 (계약 README)
LOOKUP_TIMEOUT = httpx.Timeout(60.0)


class HttpSpringClient:
    def __init__(self, base_url: str, token: str, transport: httpx.BaseTransport | None = None):
        """transport 는 테스트에서 가짜 응답(httpx.MockTransport)을 넣을 때만 쓴다."""
        self._http = httpx.Client(
            base_url=base_url.rstrip("/"),
            headers={INTERNAL_TOKEN_HEADER: token},
            timeout=DEFAULT_TIMEOUT,
            transport=transport,
        )

    def close(self) -> None:
        self._http.close()

    def get_recipe_context(self, job_id: int) -> RecipeContext:
        response = self._send("GET", f"/internal/ai-jobs/{job_id}/recipe-context", timeout=CONTEXT_TIMEOUT)
        return RecipeContext.model_validate(response.json())

    def get_menu_suggest_context(self, job_id: int) -> MenuSuggestContext:
        response = self._send("GET", f"/internal/ai-jobs/{job_id}/menu-suggest-context", timeout=CONTEXT_TIMEOUT)
        return MenuSuggestContext.model_validate(response.json())

    def get_trends(self, job_id: int, keywords: list[str]) -> TrendResult:
        response = self._send("POST", f"/internal/ai-jobs/{job_id}/trends", TrendRequest(keywords=keywords),
                              timeout=CONTEXT_TIMEOUT)
        return TrendResult.model_validate(response.json())

    def get_menu_improve_context(self, job_id: int) -> MenuImproveContext:
        response = self._send("GET", f"/internal/ai-jobs/{job_id}/menu-improve-context", timeout=CONTEXT_TIMEOUT)
        return MenuImproveContext.model_validate(response.json())

    def validate_recipe(self, job_id: int, draft: RecipeDraft) -> RecipeValidation:
        response = self._send("POST", f"/internal/ai-jobs/{job_id}/recipe-drafts/validate", draft)
        return RecipeValidation.model_validate(response.json())

    def get_coupon_context(self, job_id: int) -> CouponContext:
        response = self._send("GET", f"/internal/ai-jobs/{job_id}/coupon-context", timeout=CONTEXT_TIMEOUT)
        return CouponContext.model_validate(response.json())

    def validate_coupon(self, job_id: int, condition: CouponCondition) -> CouponValidation:
        response = self._send("POST", f"/internal/ai-jobs/{job_id}/coupon-conditions/validate", condition,
                              timeout=CONTEXT_TIMEOUT)
        return CouponValidation.model_validate(response.json())

    def get_purchase_context(self, job_id: int) -> PurchaseContext:
        response = self._send("GET", f"/internal/ai-jobs/{job_id}/purchase-context", timeout=CONTEXT_TIMEOUT)
        return PurchaseContext.model_validate(response.json())

    def lookup_product(self, job_id: int, request: ProductLookupRequest) -> LookupProductResult:
        response = self._send("POST", f"/internal/ai-jobs/{job_id}/purchase-lookups", request, timeout=LOOKUP_TIMEOUT)
        return LookupProductResult.model_validate(response.json())

    def search_products(self, job_id: int, request: ProductSearchRequest) -> SearchProductsResult:
        response = self._send("POST", f"/internal/ai-jobs/{job_id}/purchase-lookups", request, timeout=LOOKUP_TIMEOUT)
        return SearchProductsResult.model_validate(response.json())

    def validate_purchase_plan(self, job_id: int, plan: PurchasePlan) -> PurchaseValidation:
        response = self._send("POST", f"/internal/ai-jobs/{job_id}/purchase-plans/validate", plan)
        return PurchaseValidation.model_validate(response.json())

    # 품목 단위 발주 제안 (#460). 주소 · 기다림은 거래처 단위와 같고 모양만 다르다 (app/clients/spring.py)

    def get_item_purchase_context(self, job_id: int) -> ItemPurchaseContext:
        response = self._send("GET", f"/internal/ai-jobs/{job_id}/purchase-context", timeout=CONTEXT_TIMEOUT)
        return ItemPurchaseContext.model_validate(response.json())

    def lookup_item_product(self, job_id: int, request: ItemLookupRequest) -> LookupProductResult:
        response = self._send("POST", f"/internal/ai-jobs/{job_id}/purchase-lookups", request, timeout=LOOKUP_TIMEOUT)
        return LookupProductResult.model_validate(response.json())

    def search_item_products(self, job_id: int, request: ItemSearchRequest) -> SearchProductsResult:
        response = self._send("POST", f"/internal/ai-jobs/{job_id}/purchase-lookups", request, timeout=LOOKUP_TIMEOUT)
        return SearchProductsResult.model_validate(response.json())

    def validate_item_plan(self, job_id: int, plan: ItemPlan) -> ItemValidation:
        response = self._send("POST", f"/internal/ai-jobs/{job_id}/purchase-plans/validate", plan)
        return ItemValidation.model_validate(response.json())

    def get_sales_analysis_context(self, job_id: int) -> SalesAnalysisContext:
        response = self._send("GET", f"/internal/ai-jobs/{job_id}/sales-analysis-context", timeout=CONTEXT_TIMEOUT,
                              headers={"X-Sales-Workflow-Version": "1"})
        return SalesAnalysisContext.model_validate(response.json())

    def save_analysis_result(self, job_id: int, result: SalesAnalysisResult) -> None:
        # 응답(저장된 결과)은 쓰지 않는다. 다시 보내면 처음 저장한 결과가 200 으로 온다
        self._send("POST", f"/internal/ai-jobs/{job_id}/analysis-result", result)

    def get_home_analysis_context(self, job_id: int) -> HomeAnalysisContext:
        response = self._send("GET", f"/internal/ai-jobs/{job_id}/home-analysis-context", timeout=CONTEXT_TIMEOUT)
        return HomeAnalysisContext.model_validate(response.json())

    def save_home_analysis_result(self, job_id: int, result: HomeAnalysisResult) -> None:
        # 응답(저장된 결과)은 쓰지 않는다. 다시 보내면 처음 저장한 결과가 200 으로 온다
        self._send("POST", f"/internal/ai-jobs/{job_id}/home-analysis-result", result)

    def save_suggestion(self, job_id: int, suggestion: SuggestionSave) -> SavedSuggestion:
        response = self._send("POST", f"/internal/ai-jobs/{job_id}/suggestions", suggestion)
        return SavedSuggestion.model_validate(response.json())

    def report(self, job_id: int, report: JobReport) -> None:
        # 같은 seq 를 다시 보내면 Spring 이 applied=false 로 답한다 (오류 아님). 응답 본문은 쓰지 않는다
        self._send("POST", f"/internal/ai-jobs/{job_id}/reports", report)

    def _send(
        self, method: str, path: str, body: BaseModel | None = None, timeout: httpx.Timeout = DEFAULT_TIMEOUT,
        headers: dict[str, str] | None = None
    ) -> httpx.Response:
        json = body.model_dump(mode="json") if body is not None else None
        response = self._http.request(method, path, json=json, timeout=timeout, headers=headers)
        if response.status_code in REJECTED_STATUSES:
            raise SpringRejected(f"{method} {path} → {response.status_code}")
        response.raise_for_status()
        return response
