"""품목 단위 발주 제안 그래프 테스트용 가짜 Spring · 가짜 선택기 (#460). 네트워크 · 실제 쇼핑몰 · 과금 없이 그래프를 돌린다.

맥락은 계약 예시(contracts/purchase-suggest/context.response.json: 원두, 주 거래처 ○○마켓, 제휴몰 ○○컬리 mall-b),
상품 조회 · 검색 결과는 실행기 계약 예시(contracts/executor/result.lookup-product.succeeded.json)를 바탕으로 만든다.
쇼핑몰은 "main"(주 거래처) · 등록한 제휴몰의 supplierId(int) · 등록 안 한 제휴몰의 mallKey(str) 로 가리킨다.
"""

import json
from decimal import Decimal
from pathlib import Path
from typing import Any
from uuid import UUID

from app.graphs.purchase_item import build_item_purchase_graph
from app.models.executor import LookupProductResult, SearchProductsResult
from app.models.job import JobReport
from app.models.purchase import CandidateView, Substitutes
from app.models.purchase_execute import CommandToken
from app.models.purchase_item import ItemLookupRequest, ItemPlan, ItemPurchaseContext, ItemSearchRequest, ItemValidation
from app.models.suggestion import SavedSuggestion, SuggestionSave

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"


def load(name: str, folder: str = "purchase-suggest") -> dict:
    return json.loads((CONTRACTS / folder / name).read_text(encoding="utf-8"))


CONTEXT_JSON = load("context.response.json")     # 원두(21) 9500g 필요, 12-05 까지, 1g 당 26원까지, 지정 상품 P-1001
CONTEXT = ItemPurchaseContext.model_validate(CONTEXT_JSON)
KEYWORD = CONTEXT.item.purchase_config.search_keyword
START_INPUT = {"job_id": 1, "workflow_key": "purchase:store:1:item:21:0"}
LOOKUP_EXAMPLE = load("result.lookup-product.succeeded.json", "executor")
OUT_OF_STOCK = {"inStock": False, "expectedDeliveryDate": None}


def context(**changes: Any) -> ItemPurchaseContext:
    """맥락 예시에서 칸을 바꾼 것. item 은 품목 칸만 바꾼다 (예: item={"purchaseConfig": None})."""
    body = json.loads(json.dumps(CONTEXT_JSON))
    if "item" in changes:
        body["item"].update(changes.pop("item"))
    body.update(changes)
    return ItemPurchaseContext.model_validate(body)


def lookup(product_id: str, **data: Any) -> LookupProductResult:
    """성공한 조회 결과 (원두 1kg 23,000원 + 배송비 3,000원, 12-01 도착). data 로 상품 칸(camelCase)을 바꾼다."""
    return LookupProductResult.model_validate(
        {**LOOKUP_EXAMPLE, "data": {**LOOKUP_EXAMPLE["data"], "productId": product_id, **data}}
    )


def failed(status: str, error_code: str) -> LookupProductResult:
    return LookupProductResult.model_validate({**LOOKUP_EXAMPLE, "status": status, "errorCode": error_code, "data": None})


def summary(product_id: str, name: str = "원두 1kg", in_stock: bool = True) -> dict:
    """검색 결과의 상품 한 줄. 포장 · 옵션 · 도착 예정일은 없다."""
    return {"productId": product_id, "name": name, "sellerName": "라마바 로스터리", "price": 24500, "shippingFee": 2500,
            "inStock": in_stock}


def search(keyword: str, *products: dict) -> SearchProductsResult:
    return SearchProductsResult.model_validate(
        {**LOOKUP_EXAMPLE, "type": "SEARCH_PRODUCTS", "data": {"keyword": keyword, "products": list(products)}}
    )


def search_failed(status: str, error_code: str) -> SearchProductsResult:
    return SearchProductsResult.model_validate(
        {**LOOKUP_EXAMPLE, "type": "SEARCH_PRODUCTS", "status": status, "errorCode": error_code, "data": None}
    )


def mall_of(request: ItemLookupRequest | ItemSearchRequest) -> str | int:
    if request.supplier_id is not None:
        return request.supplier_id
    return request.mall_key if request.mall_key is not None else "main"


class FakeItemSpring:
    """쇼핑몰 · 상품 코드별 조회 결과, 쇼핑몰 · 검색어별 검색 결과를 돌려주고, 받은 요청을 기록한다.

    검증은 validations 에 넣은 답을 차례로 쓴다. 답 하나 = 후보마다 떨어진 코드(통과면 None)의 목록,
    또는 {"issues": [코드, …]} (계획 전체의 문제). 답이 없으면 모든 후보를 통과시킨다. 금액은 후보 줄로 계산한다.
    searches 에 없는 검색어는 결과 0개로 답한다. products 값이 예외면 그 상품을 조회할 때 던진다.

    실행기 조회(#580): tokens 에 (쇼핑몰, 상품 번호 또는 "검색:검색어") 를 넣으면 start_item_lookup 이 그 토큰을 준다 (202).
    get_item_lookup_result 는 polls[명령 번호] 에 넣은 답(결과 · None = 아직)을 차례로 주고, 다 쓰면 None 이다.
    """

    def __init__(
        self,
        products: dict[str | int, dict[str, LookupProductResult]] | None = None,
        searches: dict[str | int, dict[str, SearchProductsResult]] | None = None,
        validations: list[Any] | None = None,
        context: ItemPurchaseContext = CONTEXT,
        tokens: dict[tuple[str | int, str], CommandToken] | None = None,
        polls: dict[UUID, list[Any]] | None = None,
    ):
        self._tokens = tokens or {}
        self._polls = {command_id: list(answers) for command_id, answers in (polls or {}).items()}
        self.polled: list[UUID] = []                         # 결과를 물은 명령 번호 순서대로
        self._products = products or {}
        self._searches = searches or {}
        self._validations = list(validations or [])
        self._context = context
        self.calls: list[tuple[str | int, str]] = []         # (쇼핑몰, 조회한 상품 번호 또는 "검색:검색어") 순서대로
        self.validated: list[ItemPlan] = []
        self.saved: list[SuggestionSave] = []
        self.reports: list[tuple[int, JobReport]] = []       # 워커 테스트용 진행 보고 기록

    def report(self, job_id: int, report: JobReport) -> None:
        self.reports.append((job_id, report))

    def get_item_purchase_context(self, job_id: int) -> ItemPurchaseContext:
        return self._context

    def lookup_item_product(self, job_id: int, request: ItemLookupRequest) -> LookupProductResult:
        mall = mall_of(request)
        self.calls.append((mall, request.payload.product_id))
        result = self._products[mall][request.payload.product_id]
        if isinstance(result, BaseException):
            raise result
        return result

    def search_item_products(self, job_id: int, request: ItemSearchRequest) -> SearchProductsResult:
        mall, keyword = mall_of(request), request.payload.keyword
        self.calls.append((mall, f"검색:{keyword}"))
        return self._searches.get(mall, {}).get(keyword) or search(keyword)

    def start_item_lookup(self, job_id: int, request: ItemLookupRequest | ItemSearchRequest):
        key = request.payload.product_id if isinstance(request, ItemLookupRequest) else f"검색:{request.payload.keyword}"
        token = self._tokens.get((mall_of(request), key))
        if token is None:
            if isinstance(request, ItemLookupRequest):
                return self.lookup_item_product(job_id, request)
            return self.search_item_products(job_id, request)
        self.calls.append((mall_of(request), key))
        return token

    def get_item_lookup_result(self, job_id: int, command_id: UUID):
        self.polled.append(command_id)
        answers = self._polls.get(command_id, [])
        return answers.pop(0) if answers else None

    def validate_item_plan(self, job_id: int, plan: ItemPlan) -> ItemValidation:
        self.validated.append(plan)
        answer = self._validations.pop(0) if self._validations else [None] * len(plan.candidates)
        if isinstance(answer, dict):            # 계획 전체의 문제
            issues = [{"code": code, "message": "테스트"} for code in answer["issues"]]
            return ItemValidation(valid=False, issues=issues, candidates=[_result(c, None) for c in plan.candidates])
        results = [_result(line, code) for line, code in zip(plan.candidates, answer, strict=True)]
        return ItemValidation(valid=any(r["valid"] for r in results), issues=[], candidates=results)

    def save_suggestion(self, job_id: int, suggestion: SuggestionSave) -> SavedSuggestion:
        self.saved.append(suggestion)
        return SavedSuggestion(suggestion_id=700, version=1)


def _result(line, code: str | None) -> dict:
    line_amount = line.qty * line.unit_price
    return {
        "valid": code is None,
        "issues": [] if code is None else [{"code": code, "message": "테스트"}],
        "calculated": {
            "lineAmount": line_amount,
            "pricePerUnit": Decimal(line.unit_price) / line.units_per_order,
            "totalAmount": line_amount + line.shipping_fee,
        },
    }


class FakePicker:
    """picks 에 넣은 답(상품 번호 목록 또는 예외)을 차례로 돌려주고, 받은 품목 · 후보를 기록한다."""

    def __init__(self, picks: list[Any] | None = None):
        self._picks = list(picks or [])
        self.asked: list[tuple[str, list[str]]] = []
        self.received: list[tuple[Substitutes | None, list[CandidateView]]] = []

    def pick(self, item_name: str, substitutes: Substitutes | None, candidates: list[CandidateView]) -> list[str]:
        self.asked.append((item_name, [c.product_id for c in candidates]))
        self.received.append((substitutes, candidates))
        result = self._picks.pop(0)
        if isinstance(result, Exception):
            raise result
        return result


def run(spring: FakeItemSpring, picker: FakePicker | None = None) -> dict:
    return build_item_purchase_graph(spring, picker or FakePicker()).invoke(dict(START_INPUT))
