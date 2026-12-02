"""발주 제안 테스트용 가짜 Spring 과 계약 예시 값. 네트워크 · 실제 쇼핑몰 없이 그래프를 돌린다.

맥락 · 검증 결과는 계약 예시(contracts/purchase-suggest/)를, 상품 조회 결과는 실행기 계약 예시
(contracts/executor/result.lookup-product.succeeded.json)를 바탕으로 만든다.
"""

import json
from pathlib import Path
from typing import Any

from app.graphs.purchase import build_purchase_graph
from app.models.executor import LookupProductResult
from app.models.job import JobReport
from app.models.purchase import ProductLookupRequest, PurchaseContext, PurchasePlan, PurchaseValidation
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
INVALID = PurchaseValidation.model_validate(load("validate.invalid.response.json"))
START_INPUT = {"job_id": 1, "workflow_key": "purchase:store:1:supplier:3:0"}

LOOKUP_EXAMPLE = load("result.lookup-product.succeeded.json", "executor")


def lookup(product_id: str, **data: Any) -> LookupProductResult:
    """성공한 조회 결과. data 로 상품 칸(camelCase)을 바꾼다. 품절이면 inStock=False, expectedDeliveryDate=None 을 함께 준다."""
    return LookupProductResult.model_validate(
        {**LOOKUP_EXAMPLE, "data": {**LOOKUP_EXAMPLE["data"], "productId": product_id, **data}}
    )


def failed(status: str, error_code: str) -> LookupProductResult:
    """실패한 조회 결과 (NEEDS_AUTH · FAILED). data 는 없다."""
    return LookupProductResult.model_validate({**LOOKUP_EXAMPLE, "status": status, "errorCode": error_code, "data": None})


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
    """products 에 넣은 상품 코드별 조회 결과와 validations 의 검증 결과를 차례로 돌려주고, 받은 요청을 기록한다."""

    def __init__(
        self,
        products: dict[str, LookupProductResult],
        validations: list[PurchaseValidation],
        context: PurchaseContext = CONTEXT,
    ):
        self._products = products
        self._validations = list(validations)
        self._context = context
        self.looked_up: list[str] = []
        self.validated: list[PurchasePlan] = []
        self.saved: list[SuggestionSave] = []
        self.reports: list[tuple[int, JobReport]] = []      # 워커 테스트용 진행 보고 기록

    def report(self, job_id: int, report: JobReport) -> None:
        self.reports.append((job_id, report))

    def get_purchase_context(self, job_id: int) -> PurchaseContext:
        return self._context

    def lookup_product(self, job_id: int, request: ProductLookupRequest) -> LookupProductResult:
        self.looked_up.append(request.payload.product_id)
        return self._products[request.payload.product_id]

    def validate_purchase_plan(self, job_id: int, plan: PurchasePlan) -> PurchaseValidation:
        self.validated.append(plan)
        return self._validations.pop(0)

    def save_suggestion(self, job_id: int, suggestion: SuggestionSave) -> SavedSuggestion:
        self.saved.append(suggestion)
        return SavedSuggestion(suggestion_id=700, version=1)


def run(spring: FakeSpring) -> dict:
    return build_purchase_graph(spring).invoke(dict(START_INPUT))
