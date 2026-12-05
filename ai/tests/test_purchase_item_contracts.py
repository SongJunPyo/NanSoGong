"""contracts/purchase-suggest/item/ 예시 JSON 으로 품목 단위 발주 제안 계약 초안을 확인한다 (#452 · #460).

Spring(#463)이 초안을 받아들이면 같은 예시로 Java 계약 테스트를 만든다. 칸 이름이 한쪽만 바뀌면 여기서 실패한다.
"""

import copy
import json
import math
from decimal import Decimal
from pathlib import Path

import pytest
from pydantic import ValidationError

from app.models.purchase import Alternative, PurchaseConfig, PurchaseContextItem, PurchaseSupplier
from app.models.purchase_item import (
    CandidateCalc,
    CandidateLine,
    CandidateResult,
    Designated,
    DroppedCandidate,
    ItemLookupRequest,
    ItemPlan,
    ItemPurchaseEvidence,
    ItemPurchasePayload,
    ItemPurchaseContext,
    ItemSearchRequest,
    ItemValidation,
    NeedEvidence,
    PartnerMall,
    PayloadCandidate,
    PlanIssue,
)
from app.models.suggestion import SuggestionSave

ITEM = Path(__file__).resolve().parents[2] / "contracts" / "purchase-suggest" / "item"


def load(name: str) -> dict:
    return json.loads((ITEM / name).read_text(encoding="utf-8"))


def json_names(model) -> set[str]:
    """모델 칸의 JSON 이름(camelCase) 목록."""
    return {field.alias or name for name, field in model.model_fields.items()}


# ---------- 맥락 ----------


def test_context_example_has_same_fields_as_python_models():
    # 맥락은 Spring 이 숫자로 보내는 값이라 다시 내보낸 모양(Decimal 문자열)과 비교하지 않는다. 칸 이름만 맞춘다
    example = load("context.response.json")
    ItemPurchaseContext.model_validate(example)

    # 이름이 다른 칸은 Pydantic 이 조용히 무시하므로, 예시와 모델의 칸 이름이 같아야 한다
    assert set(example) == json_names(ItemPurchaseContext)
    assert set(example["supplier"]) == json_names(PurchaseSupplier)
    assert all(set(mall) == json_names(PartnerMall) for mall in example["partnerMalls"])
    assert set(example["item"]) == json_names(PurchaseContextItem)
    assert set(example["item"]["purchaseConfig"]) == json_names(PurchaseConfig)


def test_context_has_one_item_and_unregistered_partner_mall():
    context = ItemPurchaseContext.model_validate(load("context.response.json"))

    assert context.item.item_id == 21                               # 품목 하나 = 작업 하나
    assert [(m.mall_key, m.supplier_id) for m in context.partner_malls] == [("mall-b", None)]


def test_context_without_partner_malls_means_none():
    example = load("context.response.json")
    del example["partnerMalls"]

    assert ItemPurchaseContext.model_validate(example).partner_malls == []


@pytest.mark.parametrize("change", [{"mallKey": ""}, {"supplierId": 0}])
def test_partner_mall_rejects_bad_values(change):
    with pytest.raises(ValidationError):
        PartnerMall.model_validate({**load("context.response.json")["partnerMalls"][0], **change})


def test_manual_supplier_is_not_a_purchase_suggest_context():
    example = load("context.response.json")
    example["supplier"]["orderChannel"] = "MANUAL"                  # 단골 가게 "대안 탐색"은 이 초안에 없다

    with pytest.raises(ValidationError):
        ItemPurchaseContext.model_validate(example)


# ---------- 상품 확인 ----------


@pytest.mark.parametrize(("name", "model"), [("lookup.request.json", ItemLookupRequest), ("search.request.json", ItemSearchRequest)])
def test_lookup_request_is_exactly_what_python_sends(name, model):
    example = load(name)

    assert model.model_validate(example).model_dump(mode="json") == example


def test_lookup_request_to_main_supplier_has_both_mall_keys_null():
    # 둘 다 null 이면 주 거래처. 키는 항상 보낸다
    sent = ItemLookupRequest(payload={"productId": "P-1001"}).model_dump(mode="json")

    assert sent == {"type": "LOOKUP_PRODUCT", "supplierId": None, "mallKey": None, "payload": {"productId": "P-1001"}}


@pytest.mark.parametrize(
    "change",
    [
        {"supplierId": 3, "mallKey": "mall-b"},                     # 쇼핑몰은 하나만
        {"supplierId": 0},
        {"mallKey": ""},
    ],
)
def test_lookup_request_rejects_bad_mall(change):
    with pytest.raises(ValidationError):
        ItemSearchRequest.model_validate({**load("search.request.json"), **change})


# ---------- 계획 ----------


def test_validate_request_is_exactly_what_python_sends():
    example = load("validate.request.json")

    sent = ItemPlan.model_validate(example).model_dump(mode="json")

    assert sent == example                                          # 칸 이름 · 날짜 · 시각 · Decimal 문자열까지 같다
    assert set(example["designated"]) == json_names(Designated)
    assert all(set(line) == json_names(CandidateLine) for line in example["candidates"])
    assert all(set(line["alternative"]) == json_names(Alternative) for line in example["candidates"])


def test_example_candidates_are_cheapest_first_and_cover_need():
    need = ItemPurchaseContext.model_validate(load("context.response.json")).item.need_qty
    plan = ItemPlan.model_validate(load("validate.request.json"))

    assert [c.total_cost() for c in plan.candidates] == [241000, 247500]       # 총비용 순 (제휴몰 상품이 더 싸다)
    assert all(c.qty == math.ceil(need / c.units_per_order) for c in plan.candidates)


def designated_ok_plan() -> dict:
    """지정 상품을 쓸 수 있는 계획: 후보는 지정 상품 하나."""
    plan = load("validate.request.json")
    line = {**plan["candidates"][1], "productRef": "P-1001", "productName": "원두 (브라질 산토스) 1kg",
            "sellerName": "가나다 커피", "unitPrice": 23000, "shippingFee": 3000, "alternative": None}
    return {**plan, "designated": {"supplierId": 3, "productRef": "P-1001", "outcome": "OK"}, "candidates": [line]}


def test_designated_ok_plan_has_only_the_designated_product():
    plan = ItemPlan.model_validate(designated_ok_plan())

    assert [(c.product_ref, c.alternative) for c in plan.candidates] == [("P-1001", None)]


def test_designated_ok_plan_rejects_extra_or_other_candidates():
    two = designated_ok_plan()
    two["candidates"].append(load("validate.request.json")["candidates"][0])
    other = designated_ok_plan()
    other["candidates"][0]["productRef"] = "P-2001"                  # 지정 상품이 아님
    with_alt = designated_ok_plan()
    with_alt["candidates"][0]["alternative"] = {"reason": "OUT_OF_STOCK", "designatedProductRef": "P-1001"}

    for plan in (two, other, with_alt):
        with pytest.raises(ValidationError):
            ItemPlan.model_validate(plan)


@pytest.mark.parametrize(
    "change",
    [
        {"designated": {"supplierId": 3, "productRef": "P-1001", "outcome": "PRODUCT_NOT_FOUND"}},   # 사유가 후보와 다름
        {"designated": {"supplierId": 3, "productRef": "P-9999", "outcome": "OUT_OF_STOCK"}},        # 지정 상품이 후보와 다름
        {"designated": {"supplierId": 3, "productRef": "P-1001", "outcome": "UNIT_UNKNOWN"}},        # 후보를 만들지 않는 결과
        {"designated": {"supplierId": 3, "productRef": "P-1001", "outcome": "SESSION_EXPIRED"}},     # 로그인 만료는 결과가 아니다
        {"candidates": []},
        {"itemId": 0},
    ],
)
def test_plan_rejects_bad_designated_or_candidates(change):
    with pytest.raises(ValidationError):
        ItemPlan.model_validate({**load("validate.request.json"), **change})


def test_plan_allows_at_most_two_alternatives():
    plan = load("validate.request.json")
    third = {**plan["candidates"][1], "productRef": "P-2002", "productName": "산토스 원두 500g"}
    plan["candidates"].append(third)

    with pytest.raises(ValidationError):
        ItemPlan.model_validate(plan)


@pytest.mark.parametrize(
    "change",
    [
        {"supplierId": 3, "mallKey": "mall-b"},                     # 쇼핑몰 둘
        {"supplierId": None, "mallKey": None},                      # 쇼핑몰 없음
        {"qty": "10"},                                              # 수량을 짐작하지 않는다
        {"unitPrice": "23800"},                                     # 상품 조회 값은 원 단위 정수만
        {"optionId": ""},                                           # 옵션이 없으면 빈 글자가 아니라 null
        {"checkedAt": "2026-12-02T10:00:09"},                       # 시간대 없는 시각
    ],
)
def test_candidate_rejects_bad_values(change):
    plan = load("validate.request.json")
    plan["candidates"][0] = {**plan["candidates"][0], **change}

    with pytest.raises(ValidationError):
        ItemPlan.model_validate(plan)


def test_same_product_in_same_mall_twice_is_rejected_but_other_mall_is_fine():
    plan = load("validate.request.json")
    same = copy.deepcopy(plan)
    same["candidates"][1] = {**same["candidates"][0]}                 # 같은 쇼핑몰 · 같은 상품 · 같은 옵션
    other_mall = copy.deepcopy(plan)
    other_mall["candidates"][1]["productRef"] = "B-3101"              # 상품 코드가 같아도 쇼핑몰이 다르면 다른 상품

    with pytest.raises(ValidationError):
        ItemPlan.model_validate(same)
    ItemPlan.model_validate(other_mall)


@pytest.mark.parametrize(
    "designated",
    [
        {"supplierId": 3, "productRef": "P-1001", "outcome": "NO_DESIGNATED_PRODUCT"},   # 지정 상품이 없는데 코드가 있음
        {"supplierId": 3, "productRef": None, "outcome": "OUT_OF_STOCK"},               # 품절인데 지정 상품 코드가 없음
    ],
)
def test_designated_ref_must_match_outcome(designated):
    with pytest.raises(ValidationError):
        Designated.model_validate(designated)


def test_designated_url_only_has_no_product_ref():
    assert Designated.model_validate({"supplierId": 3, "productRef": None, "outcome": "DESIGNATED_URL_ONLY"}).product_ref is None


# ---------- 검증 ----------


@pytest.mark.parametrize("name", ["validate.valid.response.json", "validate.partial.response.json"])
def test_validate_response_examples_have_same_fields_as_python_models(name):
    example = load(name)
    validation = ItemValidation.model_validate(example)

    assert set(example) == json_names(ItemValidation)
    assert all(set(c) == json_names(CandidateResult) for c in example["candidates"])
    assert all(set(c["calculated"]) == json_names(CandidateCalc) for c in example["candidates"])
    assert all(set(i) == json_names(PlanIssue) for c in example["candidates"] for i in c["issues"])
    # 요청 후보와 같은 순서 · 같은 수
    assert len(validation.candidates) == len(load("validate.request.json")["candidates"])


def test_validate_numbers_match_request():
    plan = ItemPlan.model_validate(load("validate.request.json"))
    results = ItemValidation.model_validate(load("validate.valid.response.json")).candidates

    for line, result in zip(plan.candidates, results, strict=True):
        assert result.calculated.line_amount == line.qty * line.unit_price
        assert result.calculated.total_amount == line.total_cost()
        assert result.calculated.price_per_unit == Decimal(line.unit_price) / line.units_per_order


def test_partial_response_is_savable_with_remaining_candidate():
    validation = ItemValidation.model_validate(load("validate.partial.response.json"))

    assert validation.valid is True                                  # 통과한 후보가 하나 남았다
    assert [(c.valid, [i.code for i in c.issues]) for c in validation.candidates] == [
        (False, ["ARRIVAL_TOO_LATE"]),
        (True, []),
    ]


@pytest.mark.parametrize(
    "change",
    [
        {"valid": True, "issues": [{"code": "ITEM_NOT_IN_JOB", "message": "이 작업의 품목이 아니에요"}]},   # 전체 문제가 있는데 valid
        {"valid": False},                                                                                    # 통과 후보가 있는데 invalid
    ],
)
def test_validation_valid_means_savable(change):
    with pytest.raises(ValidationError):
        ItemValidation.model_validate({**load("validate.valid.response.json"), **change})


def test_all_candidates_failed_is_not_valid():
    example = load("validate.partial.response.json")
    example["candidates"][1] = example["candidates"][0]

    assert ItemValidation.model_validate({**example, "valid": False}).valid is False
    with pytest.raises(ValidationError):
        ItemValidation.model_validate(example)                       # valid: true 로 두면 거절


@pytest.mark.parametrize(
    "result",
    [
        {"valid": True, "issues": [{"code": "QTY_MISMATCH", "message": "수량이 달라요"}], "calculated": None},
        {"valid": False, "issues": [], "calculated": None},
    ],
)
def test_candidate_result_issues_match_valid(result):
    with pytest.raises(ValidationError):
        CandidateResult.model_validate(result)


# ---------- 제안 저장 ----------


def test_suggestion_save_example_is_exactly_what_python_sends():
    example = load("suggestion.request.json")

    assert SuggestionSave.model_validate(example).model_dump(mode="json") == example
    assert example["workflowKey"].endswith(":item:21:0")              # 업무 키 = 품목 기준


def test_suggestion_payload_is_validated_candidates_plus_spring_amounts():
    example = load("suggestion.request.json")
    payload = ItemPurchasePayload.model_validate(example["payload"])
    plan = load("validate.request.json")
    validation = ItemValidation.model_validate(load("validate.valid.response.json"))

    assert payload.model_dump(mode="json") == example["payload"]
    assert all(set(c) == json_names(PayloadCandidate) for c in example["payload"]["candidates"])
    # payload 에서 Spring 계산 칸을 빼면 검증받은 계획과 같다
    spring_fields = {"lineAmount", "totalAmount"}
    assert {**example["payload"], "candidates": [
        {k: v for k, v in c.items() if k not in spring_fields} for c in example["payload"]["candidates"]
    ]} == plan
    assert [(c.line_amount, c.total_amount) for c in payload.candidates] == [
        (r.calculated.line_amount, r.calculated.total_amount) for r in validation.candidates
    ]
    assert example["evidence"]["validation"] == validation.model_dump(mode="json")   # 그래프가 넣는 모양


def test_suggestion_evidence_shape():
    example = load("suggestion.request.json")["evidence"]
    evidence = ItemPurchaseEvidence.model_validate(example)

    assert set(example) == json_names(ItemPurchaseEvidence)
    assert set(example["need"]) == json_names(NeedEvidence)
    assert evidence.model_dump(mode="json") == example
    dropped = {"supplierId": None, "mallKey": "mall-b", "productRef": "B-3101", "code": "ARRIVAL_TOO_LATE"}
    assert DroppedCandidate.model_validate(dropped).model_dump(mode="json") == dropped


def test_payload_candidates_must_be_cheapest_first():
    payload = load("suggestion.request.json")["payload"]
    payload["candidates"].reverse()

    with pytest.raises(ValidationError):
        ItemPurchasePayload.model_validate(payload)
