"""contracts/purchase-suggest/ 예시 JSON 으로 발주 제안 계약을 확인한다 (#39, docs/rules/ai.md 계약 테스트).

Spring 쪽(#162 P3)도 같은 파일로 Java 계약 테스트를 만든다. 칸 이름이 한쪽만 바뀌면 여기서 실패한다.
"""

import json
import math
from decimal import Decimal
from pathlib import Path

import pytest
from pydantic import ValidationError

from app.models.executor import LookupProductResult, SearchProductsResult
from app.models.purchase import (
    Alternative,
    PayloadItem,
    PlanItem,
    ProductLookupRequest,
    ProductSearchRequest,
    PurchaseCalculated,
    PurchaseConfig,
    PurchaseContext,
    PurchaseContextItem,
    PurchaseIssue,
    PurchaseLineCalc,
    PurchasePayload,
    PurchasePlan,
    PurchaseSupplier,
    PurchaseValidation,
    Substitutes,
)
from app.models.suggestion import SuggestionSave

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"


def load(name: str, folder: str = "purchase-suggest") -> dict:
    return json.loads((CONTRACTS / folder / name).read_text(encoding="utf-8"))


def json_names(model) -> set[str]:
    """모델 칸의 JSON 이름(camelCase) 목록."""
    return {field.alias or name for name, field in model.model_fields.items()}


# #422 대안 쇼핑몰: Python 이 미리 받는 칸. 예시 JSON 을 먼저 고치면 Java 계약 테스트(맥락을 다시 내보내 모양 비교)가
# 깨지므로, Spring 구현 PR 에서 예시에 넣고 이 목록을 비운다
CONTEXT_FIELDS_NOT_IN_SPRING_YET = {"alternativeSuppliers"}


# ---------- 맥락 ----------


def test_context_example_has_same_fields_as_python_models():
    example = load("context.response.json")
    PurchaseContext.model_validate(example)

    # 이름이 다른 칸은 Pydantic 이 조용히 무시하므로, 예시와 모델의 칸 이름이 같아야 한다
    # 예외: Spring 이 아직 주지 않는 칸 (#422). Spring 구현과 함께 예시에 넣고 여기서 지운다
    assert set(example) == json_names(PurchaseContext) - CONTEXT_FIELDS_NOT_IN_SPRING_YET
    assert set(example["supplier"]) == json_names(PurchaseSupplier)
    assert example["items"] and all(set(item) == json_names(PurchaseContextItem) for item in example["items"])
    configs = [item["purchaseConfig"] for item in example["items"] if item["purchaseConfig"]]
    assert configs and all(set(c) == json_names(PurchaseConfig) for c in configs)
    assert all(set(c["substitutes"]) == json_names(Substitutes) for c in configs)


def test_context_keeps_unknown_values_as_none_not_zero():
    syrup = PurchaseContext.model_validate(load("context.response.json")).items[2]

    assert syrup.reasons == ["NOT_INITIALIZED"]                     # 초기 재고가 없으면 추정 재고 · 필요량을 모른다
    assert syrup.estimated_qty is None and syrup.need_qty is None and syrup.order_qty is None
    assert syrup.needed_by is None and syrup.purchase_config is None


def test_context_need_matches_need_formula():
    # 필요량 = 목표 − 추정 재고 − 입고 예정, 0 아래면 0 (docs/rules/domain.md 발주 필요량 1)
    items = [i for i in PurchaseContext.model_validate(load("context.response.json")).items if i.need_qty is not None]
    assert items
    for item in items:
        assert item.need_qty == max(Decimal(0), item.target_qty - item.estimated_qty - item.incoming_qty)


@pytest.mark.parametrize("value", [20261205, "2026-12-05T00:00:00+09:00"])
def test_context_dates_are_calendar_dates_only(value):
    example = load("context.response.json")
    example["items"][0]["neededBy"] = value                         # 숫자를 타임스탬프로 바꿔 읽지 않는다

    with pytest.raises(ValidationError):
        PurchaseContext.model_validate(example)


def test_context_without_alternative_suppliers_means_none_designated():
    # 지금 Spring 은 이 칸을 주지 않는다 → 지정 쇼핑몰 없음 (작업이 깨지지 않는다)
    assert PurchaseContext.model_validate(load("context.response.json")).alternative_suppliers == []


def test_context_reads_alternative_suppliers_in_supplier_shape():
    example = load("context.response.json")
    # #422 에서 맞춘 모양: 작업 거래처(supplier)와 같은 칸. 연락처는 넣지 않는다
    mall = {"supplierId": 5, "name": "네이버 쇼핑", "orderChannel": "BROWSER", "leadTimeDays": 2}
    example["alternativeSuppliers"] = [mall]

    context = PurchaseContext.model_validate(example)

    assert set(mall) == json_names(PurchaseSupplier)
    assert [(s.supplier_id, s.name, s.lead_time_days) for s in context.alternative_suppliers] == [(5, "네이버 쇼핑", 2)]
    assert context.model_dump(mode="json")["alternativeSuppliers"] == [mall]


def test_manual_supplier_is_not_a_purchase_suggest_context():
    example = load("context.response.json")
    example["supplier"]["orderChannel"] = "MANUAL"

    with pytest.raises(ValidationError):
        PurchaseContext.model_validate(example)


# ---------- 상품 확인 ----------


@pytest.mark.parametrize(("name", "model"), [("lookup.request.json", ProductLookupRequest), ("search.request.json", ProductSearchRequest)])
def test_lookup_request_is_exactly_what_python_sends(name, model):
    example = load(name)

    assert model.model_validate(example).model_dump(mode="json") == example


def test_lookup_request_built_in_code_has_type():
    sent = ProductLookupRequest(payload={"productId": "P-1001"}).model_dump(mode="json")

    assert sent == load("lookup.request.json")          # 거래처를 정하지 않으면 supplierId 칸이 없다 (지금 Spring 과 같은 모양)


@pytest.mark.parametrize(("name", "model"), [("lookup.request.json", ProductLookupRequest), ("search.request.json", ProductSearchRequest)])
def test_lookup_request_names_alternative_supplier_when_given(name, model):
    # #422: 대안 쇼핑몰을 조회할 때만 supplierId 를 붙인다
    example = load(name)

    sent = model.model_validate({**example, "supplierId": 5}).model_dump(mode="json")

    assert sent == {"supplierId": 5, **example}


@pytest.mark.parametrize("supplier_id", [0, -1])
def test_lookup_request_rejects_bad_supplier_id(supplier_id):
    with pytest.raises(ValidationError):
        ProductLookupRequest(supplier_id=supplier_id, payload={"productId": "P-1001"})


def test_lookup_response_is_executor_result_shape():
    # 응답 예시는 실행기 계약 폴더에 한 번만 둔다 (README 표)
    product = LookupProductResult.model_validate(load("result.lookup-product.succeeded.json", "executor")).data

    assert product.product_id == "P-1001" and product.in_stock is True
    SearchProductsResult.model_validate(
        {
            "commandId": "3f2c1a7e-0b6d-4c39-9a51-6d2f8e4b1c02",
            "storeId": 1,
            "type": "SEARCH_PRODUCTS",
            "status": "SUCCEEDED",
            "errorCode": None,
            "finishedAt": "2026-12-02T10:00:05+09:00",
            "data": {"keyword": "브라질 산토스 원두 1kg", "products": []},  # 0건은 실패가 아니라 빈 목록
        }
    )


# ---------- 계획 · 검증 ----------


def test_validate_request_is_exactly_what_python_sends():
    example = load("validate.request.json")

    sent = PurchasePlan.model_validate(example).model_dump(mode="json")

    assert sent == example                      # 칸 이름 · 날짜 · 시각 · Decimal 문자열까지 같다
    assert all(set(item) == json_names(PlanItem) for item in example["items"])
    assert set(example["items"][0]["alternative"]) == json_names(Alternative)


def test_example_qty_covers_need_with_chosen_product_pack():
    # 수량 = ⌈필요량 ÷ 상품 1개에 든 양⌉ (Spring QTY_MISMATCH 와 같은 기준). 우유는 1L x 10개 상품이라 84 가 아니라 9
    needs = {item.item_id: item.need_qty for item in PurchaseContext.model_validate(load("context.response.json")).items}
    for item in PurchasePlan.model_validate(load("validate.request.json")).items:
        assert item.qty == math.ceil(needs[item.item_id] / item.units_per_order)


@pytest.mark.parametrize(
    "change",
    [
        {"items": []},
        {"supplierId": 0},
    ],
)
def test_plan_rejects_bad_top_level(change):
    with pytest.raises(ValidationError):
        PurchasePlan.model_validate({**load("validate.request.json"), **change})


@pytest.mark.parametrize(
    "change",
    [
        {"qty": 0},
        {"qty": "9"},                           # 수량을 짐작하지 않는다
        {"qty": 9.0},
        {"unitsPerOrder": "0"},
        {"unitPrice": -1},
        {"unitPrice": "26000"},                 # 상품 조회 값은 원 단위 정수만
        {"sellerName": "  "},
        {"productRef": ""},
        {"optionId": ""},                       # 옵션이 없으면 빈 글자가 아니라 null
        {"expectedArrival": 20261203},
        {"checkedAt": "2026-12-02T10:00:02"},   # 시간대 없는 시각
        {"alternative": {"reason": "SESSION_EXPIRED", "designatedProductRef": "P-1002"}},   # 로그인 만료는 대안 사유가 아니다
        {"alternative": {"reason": "OUT_OF_STOCK", "designatedProductRef": None}},
        {"alternative": {"reason": "NO_DESIGNATED_PRODUCT", "designatedProductRef": "P-1002"}},
    ],
)
def test_plan_item_rejects_values_spring_would_reject(change):
    example = load("validate.request.json")
    example["items"][1] = {**example["items"][1], **change}

    with pytest.raises(ValidationError):
        PurchasePlan.model_validate(example)


def test_plan_item_without_option_keeps_null_option_id():
    """옵션 없는 상품(연동 거래처 options: [])은 optionId null. Spring 도 null 을 받는다 (#364). 칸을 빼면 안 된다."""
    example = load("validate.request.json")
    example["items"][1] = {**example["items"][1], "optionId": None}

    plan = PurchasePlan.model_validate(example)

    assert plan.model_dump(mode="json")["items"][1]["optionId"] is None
    del example["items"][1]["optionId"]
    with pytest.raises(ValidationError):
        PurchasePlan.model_validate(example)


def test_plan_rejects_same_item_twice():
    example = load("validate.request.json")
    example["items"][1]["itemId"] = example["items"][0]["itemId"]

    with pytest.raises(ValidationError):
        PurchasePlan.model_validate(example)


def test_plan_accepts_searched_product_without_designated_one():
    example = load("validate.request.json")
    example["items"][1]["alternative"] = {"reason": "NO_DESIGNATED_PRODUCT", "designatedProductRef": None}

    PurchasePlan.model_validate(example)


@pytest.mark.parametrize("name", ["validate.valid.response.json", "validate.invalid.response.json"])
def test_validate_response_examples_have_same_fields_as_python_models(name):
    example = load(name)
    validation = PurchaseValidation.model_validate(example)

    assert set(example) == json_names(PurchaseValidation)
    assert set(example["calculated"]) == json_names(PurchaseCalculated)
    assert all(set(line) == json_names(PurchaseLineCalc) for line in example["calculated"]["items"])
    assert all(set(issue) == json_names(PurchaseIssue) for issue in example["issues"])
    assert validation.valid is (not validation.issues)
    calc = validation.calculated
    assert calc.total_amount == sum(line.line_amount for line in calc.items) + calc.shipping_fee_total


def test_valid_response_matches_request_numbers():
    plan = PurchasePlan.model_validate(load("validate.request.json"))
    calc = {line.item_id: line for line in PurchaseValidation.model_validate(load("validate.valid.response.json")).calculated.items}

    for item in plan.items:
        assert calc[item.item_id].line_amount == item.qty * item.unit_price
        assert calc[item.item_id].price_per_unit == Decimal(item.unit_price) / item.units_per_order


def test_invalid_response_without_calculation_still_gives_issues():
    example = {**load("validate.invalid.response.json"), "calculated": None}

    assert [i.code for i in PurchaseValidation.model_validate(example).issues] == ["PRICE_LIMIT_EXCEEDED", "QTY_MISMATCH"]


# ---------- 제안 저장 ----------


def test_suggestion_save_example_is_exactly_what_python_sends():
    example = load("suggestion.request.json")

    assert SuggestionSave.model_validate(example).model_dump(mode="json") == example


def test_suggestion_payload_is_validated_plan_plus_spring_amounts():
    example = load("suggestion.request.json")
    payload = PurchasePayload.model_validate(example["payload"])
    plan = load("validate.request.json")
    validation = PurchaseValidation.model_validate(load("validate.valid.response.json"))

    assert payload.model_dump(mode="json") == example["payload"]
    assert all(set(item) == json_names(PayloadItem) for item in example["payload"]["items"])
    # payload 에서 Spring 계산 칸을 빼면 검증받은 계획과 같다
    assert {k: v for k, v in example["payload"].items() if k != "totalAmount"} | {
        "items": [{k: v for k, v in item.items() if k != "lineAmount"} for item in example["payload"]["items"]]
    } == plan
    assert payload.total_amount == validation.calculated.total_amount
    assert [i.line_amount for i in payload.items] == [line.line_amount for line in validation.calculated.items]
    assert example["evidence"]["validation"] == validation.model_dump(mode="json")   # 그래프가 넣는 모양
