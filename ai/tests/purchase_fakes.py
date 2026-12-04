"""발주 제안 테스트용 가짜 Spring · 가짜 선택기와 계약 예시 값. 네트워크 · 실제 쇼핑몰 · 과금 없이 그래프를 돌린다.

맥락 · 검증 결과는 계약 예시(contracts/purchase-suggest/)를, 상품 조회 · 검색 결과는 실행기 계약 예시
(contracts/executor/result.lookup-product.succeeded.json)를 바탕으로 만든다.
"""

import json
from pathlib import Path
from typing import Any

from app.graphs.purchase import build_purchase_graph
from app.models.executor import LookupProductResult, SearchProductsResult
from app.models.job import JobReport
from app.models.purchase import (
    CandidateView,
    ProductLookupRequest,
    ProductSearchRequest,
    PurchaseContext,
    PurchasePlan,
    PurchaseValidation,
    Substitutes,
)
from app.models.suggestion import SavedSuggestion, SuggestionSave

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"


def load(name: str, folder: str = "purchase-suggest") -> dict:
    return json.loads((CONTRACTS / folder / name).read_text(encoding="utf-8"))


CONTEXT = PurchaseContext.model_validate(load("context.response.json"))   # 원두(21) · 우유(22) 필요, 시럽(23) 필요량 모름
VALID = PurchaseValidation.model_validate(load("validate.valid.response.json"))      # 원두(21) · 우유(22) 두 줄 계산
# 우유(22) 한 줄만 계획했을 때의 검증 통과 (계산도 그 줄만)
VALID_MILK_ONLY = PurchaseValidation.model_validate({
    "valid": True,
    "issues": [],
    "calculated": {
        "items": [{"itemId": 22, "lineAmount": 234000, "pricePerUnit": 2.6}],
        "shippingFeeTotal": 0,
        "totalAmount": 234000,
    },
})
INVALID = PurchaseValidation.model_validate(load("validate.invalid.response.json"))   # 원두 가격 기준 초과 + 우유 수량 불일치


def invalid(*issues: tuple[str, int | None]) -> PurchaseValidation:
    """(코드, 품목 번호) 문제들로 떨어진 검증 결과."""
    return PurchaseValidation.model_validate({
        "valid": False,
        "issues": [{"code": code, "itemId": item_id, "message": "테스트"} for code, item_id in issues],
        "calculated": None,
    })


START_INPUT = {"job_id": 1, "workflow_key": "purchase:store:1:supplier:3:0"}

LOOKUP_EXAMPLE = load("result.lookup-product.succeeded.json", "executor")
COFFEE_KEYWORD = CONTEXT.items[0].purchase_config.search_keyword          # 원두 구매 설정의 검색어


def lookup(product_id: str, **data: Any) -> LookupProductResult:
    """성공한 조회 결과. data 로 상품 칸(camelCase)을 바꾼다. 품절이면 inStock=False, expectedDeliveryDate=None 을 함께 준다."""
    return LookupProductResult.model_validate(
        {**LOOKUP_EXAMPLE, "data": {**LOOKUP_EXAMPLE["data"], "productId": product_id, **data}}
    )


def failed(status: str, error_code: str) -> LookupProductResult:
    """실패한 조회 결과 (NEEDS_AUTH · FAILED). data 는 없다."""
    return LookupProductResult.model_validate({**LOOKUP_EXAMPLE, "status": status, "errorCode": error_code, "data": None})


def summary(product_id: str, name: str = "원두 1kg", in_stock: bool = True) -> dict:
    """검색 결과의 상품 한 줄 (ProductSummary). 포장 · 옵션 · 도착 예정일은 없다."""
    return {"productId": product_id, "name": name, "sellerName": "라마바 로스터리", "price": 24500, "shippingFee": 2500, "inStock": in_stock}


def search(keyword: str, *products: dict) -> SearchProductsResult:
    """성공한 검색 결과."""
    return SearchProductsResult.model_validate(
        {**LOOKUP_EXAMPLE, "type": "SEARCH_PRODUCTS", "data": {"keyword": keyword, "products": list(products)}}
    )


def search_failed(status: str, error_code: str) -> SearchProductsResult:
    return SearchProductsResult.model_validate(
        {**LOOKUP_EXAMPLE, "type": "SEARCH_PRODUCTS", "status": status, "errorCode": error_code, "data": None}
    )


# 원두 1kg (계약 예시 그대로, 옵션 OPT-WHOLE 하나) · 우유 1L × 10개 = 10000ml
COFFEE = lookup("P-1001")
MILK = lookup(
    "P-1002",
    name="우유 1L x 10개",
    sellerName="가나다 유업",
    options=[{"optionId": "OPT-DEFAULT", "optionName": "기본"}],
    packQty=10000,
    packUnit="ml",
    price=26000,
    shippingFee=0,
    expectedDeliveryDate="2026-12-03",
)
OUT_OF_STOCK = {"inStock": False, "expectedDeliveryDate": None}


class FakeSpring:
    """상품 코드별 조회 결과 · 검색어별 검색 결과 · 차례대로 줄 검증 결과를 돌려주고, 받은 요청을 기록한다.

    searches 에 없는 검색어는 결과 0개로 답한다. products 값이 예외면 그 상품을 조회할 때 던진다.
    malls 는 지정 쇼핑몰(#422)마다 { "products": …, "searches": … } 로 따로 답한다 (요청의 supplierId 로 고른다).
    """

    def __init__(
        self,
        products: dict[str, LookupProductResult],
        validations: list[PurchaseValidation],
        context: PurchaseContext = CONTEXT,
        searches: dict[str, SearchProductsResult] | None = None,
        malls: dict[int, dict[str, dict]] | None = None,
    ):
        self._products = products
        self._malls = malls or {}
        self.calls: list[tuple[int | None, str]] = []      # (요청의 supplierId, 조회한 상품 번호 또는 "검색:검색어") 순서대로
        self._validations = list(validations)
        self._context = context
        self._searches = searches or {}
        self.looked_up: list[str] = []
        self.searched: list[str] = []
        self.validated: list[PurchasePlan] = []
        self.saved: list[SuggestionSave] = []
        self.reports: list[tuple[int, JobReport]] = []      # 워커 테스트용 진행 보고 기록

    def report(self, job_id: int, report: JobReport) -> None:
        self.reports.append((job_id, report))

    def get_purchase_context(self, job_id: int) -> PurchaseContext:
        return self._context

    def lookup_product(self, job_id: int, request: ProductLookupRequest) -> LookupProductResult:
        self.looked_up.append(request.payload.product_id)
        self.calls.append((request.supplier_id, request.payload.product_id))
        products = self._products if request.supplier_id is None else self._malls[request.supplier_id]["products"]
        result = products[request.payload.product_id]
        if isinstance(result, BaseException):                # 워커가 조회 도중 죽는 경우를 흉내 낸다
            raise result
        return result

    def search_products(self, job_id: int, request: ProductSearchRequest) -> SearchProductsResult:
        keyword = request.payload.keyword
        self.searched.append(keyword)
        self.calls.append((request.supplier_id, f"검색:{keyword}"))
        searches = self._searches if request.supplier_id is None else self._malls[request.supplier_id].get("searches", {})
        return searches.get(keyword) or search(keyword)

    def validate_purchase_plan(self, job_id: int, plan: PurchasePlan) -> PurchaseValidation:
        self.validated.append(plan)
        return self._validations.pop(0)

    def save_suggestion(self, job_id: int, suggestion: SuggestionSave) -> SavedSuggestion:
        self.saved.append(suggestion)
        return SavedSuggestion(suggestion_id=700, version=1)


class FakePicker:
    """picks 에 넣은 답(상품 번호 목록 또는 예외)을 차례로 돌려주고, 받은 품목 · 후보를 기록한다."""

    def __init__(self, picks: list[Any] | None = None):
        self._picks = list(picks or [])
        self.asked: list[tuple[str, list[str]]] = []        # (품목명, 후보 상품 번호들)
        self.received: list[tuple[Substitutes | None, list[CandidateView]]] = []   # 받은 대체 조건 · 후보 그대로

    def pick(self, item_name: str, substitutes: Substitutes | None, candidates: list[CandidateView]) -> list[str]:
        self.asked.append((item_name, [c.product_id for c in candidates]))
        self.received.append((substitutes, candidates))
        result = self._picks.pop(0)
        if isinstance(result, Exception):
            raise result
        return result


def run(spring: FakeSpring, picker: FakePicker | None = None) -> dict:
    return build_purchase_graph(spring, picker or FakePicker()).invoke(dict(START_INPUT))
