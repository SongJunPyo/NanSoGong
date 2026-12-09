"""contracts/purchase-suggest/ 예시 JSON 으로 품목 단위 발주 제안 계약을 확인한다 (#452 · #460).

Spring(#463)도 같은 예시로 Java 계약 테스트(PurchaseSuggestContractTest)를 한다. 칸 이름이 한쪽만 바뀌면 여기서 실패한다.
"""

import copy
import json
import math
from datetime import timedelta
from decimal import Decimal
from pathlib import Path

import pytest
from pydantic import ValidationError

from app.models.purchase import PurchaseConfig, PurchaseContextItem, PurchaseSupplier
from app.models.purchase_item import (
    AlternativesJobInput,
    CandidateCalc,
    CandidateLine,
    CandidateResult,
    Designated,
    DroppedCandidate,
    ItemAlternative,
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
from app.models.purchase_execute import CommandToken
from app.models.suggestion import SuggestionSave

CONTRACT = Path(__file__).resolve().parents[2] / "contracts" / "purchase-suggest"


def load(name: str) -> dict:
    return json.loads((CONTRACT / name).read_text(encoding="utf-8"))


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


def test_manual_supplier_context_is_for_alternative_search():
    # 단골 가게 품목은 "대안 탐색" 작업에서만 이 맥락을 받는다 (제안 자체는 Spring 이 만든다, #423)
    example = load("context.response.json")
    example["supplier"] = {"supplierId": 9, "name": "동네상회", "orderChannel": "MANUAL", "leadTimeDays": None}

    assert ItemPurchaseContext.model_validate(example).supplier.order_channel == "MANUAL"


def test_unknown_order_channel_is_rejected():
    example = load("context.response.json")
    example["supplier"]["orderChannel"] = "PHONE"

    with pytest.raises(ValidationError):
        ItemPurchaseContext.model_validate(example)


def test_context_keeps_unknown_values_as_none_not_zero():
    # 초기 재고가 없으면 추정 재고 · 필요량을 모른다. 모르는 값을 0 으로 읽지 않는다
    example = load("context.response.json")
    example["item"].update(
        reasons=["NOT_INITIALIZED"], estimatedQty=None, needQty=None, orderQty=None, neededBy=None, purchaseConfig=None,
    )

    item = ItemPurchaseContext.model_validate(example).item

    assert item.reasons == ["NOT_INITIALIZED"]
    assert item.estimated_qty is None and item.need_qty is None and item.order_qty is None
    assert item.needed_by is None and item.purchase_config is None


def test_context_need_matches_need_formula():
    # 필요량 = 목표 − 추정 재고 − 입고 예정, 0 아래면 0 (docs/rules/domain.md 발주 필요량 1)
    item = ItemPurchaseContext.model_validate(load("context.response.json")).item

    assert item.need_qty == max(Decimal(0), item.target_qty - item.estimated_qty - item.incoming_qty)


@pytest.mark.parametrize("value", [20261205, "2026-12-05T00:00:00+09:00"])
def test_context_dates_are_calendar_dates_only(value):
    example = load("context.response.json")
    example["item"]["neededBy"] = value                             # 숫자를 타임스탬프로 바꿔 읽지 않는다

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


# ---------- 실행기 조회 (BROWSER, #580) ----------


@pytest.mark.parametrize(("name", "request_name", "command_type"), [
    ("lookup.accepted.response.json", "lookup.request.json", "LOOKUP_PRODUCT"),
    ("search.accepted.response.json", "search.request.json", "SEARCH_PRODUCTS"),
])
def test_accepted_lookup_is_a_command_token_for_the_requested_lookup(name, request_name, command_type):
    """purchase-lookups 의 202 본문은 주문서 만들기의 토큰 응답과 같은 모양이고, 명령은 요청한 조회 그대로다."""
    example = load(name)
    token = CommandToken.model_validate(example)

    assert token.model_dump(by_alias=True, mode="json") == example     # 모르는 칸 · 빠진 칸이 없다
    assert token.command.type == command_type
    assert token.command.command_id == token.command_id
    assert token.command.payload.model_dump(by_alias=True) == load(request_name)["payload"]


@pytest.mark.parametrize("name", ["lookup.accepted.response.json", "search.accepted.response.json"])
def test_accepted_lookup_expiry_rules(name):
    token = CommandToken.model_validate(load(name))

    assert token.command.expires_at - token.command.issued_at == timedelta(minutes=2)   # 조회 상한 120초
    assert token.expires_at - token.command.expires_at == timedelta(minutes=10)         # 주문서 만들기(#558)와 같다


# ---------- 계획 ----------


def test_validate_request_is_exactly_what_python_sends():
    example = load("validate.request.json")

    sent = ItemPlan.model_validate(example).model_dump(mode="json")

    assert sent == example                                          # 칸 이름 · 날짜 · 시각 · Decimal 문자열까지 같다
    assert set(example["designated"]) == json_names(Designated)
    assert all(set(line) == json_names(CandidateLine) for line in example["candidates"])
    assert all(set(line["alternative"]) == json_names(ItemAlternative) for line in example["candidates"])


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
        {"qty": 0},
        {"qty": "10"},                                              # 수량을 짐작하지 않는다
        {"qty": 10.0},
        {"unitsPerOrder": "0"},
        {"unitPrice": -1},
        {"unitPrice": "23800"},                                     # 상품 조회 값은 원 단위 정수만
        {"sellerName": "  "},
        {"productRef": ""},
        {"optionId": ""},                                           # 옵션이 없으면 빈 글자가 아니라 null
        {"expectedArrival": 20261205},
        {"checkedAt": "2026-12-02T10:00:09"},                       # 시간대 없는 시각
        {"alternative": {"reason": "SESSION_EXPIRED", "designatedProductRef": "P-1001"}},   # 로그인 만료는 대안 사유가 아니다
    ],
)
def test_candidate_rejects_bad_values(change):
    plan = load("validate.request.json")
    plan["candidates"][0] = {**plan["candidates"][0], **change}

    with pytest.raises(ValidationError):
        ItemPlan.model_validate(plan)


def test_candidate_without_option_keeps_null_option_id():
    """옵션 없는 상품(연동 거래처 options: [])은 optionId null. Spring 도 null 을 받는다 (#364). 칸을 빼면 안 된다."""
    plan = load("validate.request.json")
    plan["candidates"][0] = {**plan["candidates"][0], "optionId": None}

    assert ItemPlan.model_validate(plan).model_dump(mode="json")["candidates"][0]["optionId"] is None
    del plan["candidates"][0]["optionId"]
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


# ---------- 단골 가게 "대안 탐색" ----------


def test_alternatives_job_input_example():
    example = load("alternatives.input.json")

    job = AlternativesJobInput.model_validate(example)

    assert (job.suggestion_id, job.base_version) == (140, 1)
    assert job.model_dump(mode="json") == example


@pytest.mark.parametrize("change", [{"suggestionId": 0}, {"baseVersion": 0}, {"baseVersion": "1"}, {"suggestionId": None}])
def test_alternatives_job_input_rejects_bad_values(change):
    with pytest.raises(ValidationError):
        AlternativesJobInput.model_validate({**load("alternatives.input.json"), **change})


def test_manual_plan_is_exactly_what_python_sends():
    example = load("validate.manual.request.json")

    plan = ItemPlan.model_validate(example)

    assert plan.model_dump(mode="json") == example
    # 제휴몰 후보만 보낸다. 단골 가게 줄은 Spring 이 기존 버전에서 붙인다
    assert all(c.supplier_id != plan.designated.supplier_id for c in plan.candidates)
    assert [c.total_cost() for c in plan.candidates] == [241000, 247500]


def manual_plan() -> dict:
    return load("validate.manual.request.json")


@pytest.mark.parametrize(
    "change",
    [
        {"alternative": {"reason": "OUT_OF_STOCK", "designatedProductRef": None}},          # 사장님 요청이 사유다
        {"alternative": {"reason": "OWNER_REQUESTED", "designatedProductRef": "P-1001"}},   # 지정 상품이 없다
        {"alternative": None},                                                            # 단골 가게 줄 자체를 보내지 않는다
        {"supplierId": 9, "mallKey": None},                                               # 단골 가게 자신은 후보가 아니다
    ],
)
def test_manual_plan_candidates_are_partner_alternatives_only(change):
    plan = manual_plan()
    plan["candidates"][0] = {**plan["candidates"][0], **change}

    with pytest.raises(ValidationError):
        ItemPlan.model_validate(plan)


@pytest.mark.parametrize(
    "designated",
    [
        {"supplierId": 9, "productRef": "P-1001", "outcome": "MANUAL_SUPPLIER"},     # 단골 가게에는 지정 상품 코드가 없다
    ],
)
def test_manual_designated_has_no_product_ref(designated):
    with pytest.raises(ValidationError):
        Designated.model_validate(designated)


def test_owner_requested_is_only_for_manual_search():
    # 온라인 거래처의 대안은 확인된 사유가 있어야 한다 (사장님 요청 사유를 쓰지 않는다)
    plan = load("validate.request.json")
    for line in plan["candidates"]:
        line["alternative"] = {"reason": "OWNER_REQUESTED", "designatedProductRef": None}

    with pytest.raises(ValidationError):
        ItemPlan.model_validate(plan)


# ---------- 쇼핑몰 주 거래처 "대안 추천 받기" ----------


def test_online_alternatives_plan_is_exactly_what_python_sends():
    example = load("validate.alternatives.request.json")

    plan = ItemPlan.model_validate(example)

    assert plan.model_dump(mode="json") == example
    # 지정 상품(주 거래처 줄)은 보내지 않는다. Spring 이 기준 버전에서 붙인다. 주 거래처의 다른 상품은 대안이 될 수 있다
    assert plan.designated.outcome == "OK"
    assert {c.mall() for c in plan.candidates} == {("mall", "mall-b"), ("supplier", plan.designated.supplier_id)}
    assert all(c.alternative.reason == "OWNER_REQUESTED" and c.alternative.designated_product_ref == "P-1001"
               for c in plan.candidates)


@pytest.mark.parametrize(
    "change",
    [
        {"productRef": "P-1001"},                                                          # 지정 상품 자신은 대안이 아니다
        {"alternative": {"reason": "OWNER_REQUESTED", "designatedProductRef": None}},       # 기준 지정 상품을 가리킨다
        {"alternative": {"reason": "OWNER_REQUESTED", "designatedProductRef": "P-9999"}},
        {"alternative": {"reason": "OUT_OF_STOCK", "designatedProductRef": "P-1001"}},      # 사장님 요청이 사유다
        {"alternative": None},
    ],
)
def test_online_alternatives_plan_rejects_designated_product_or_other_reason(change):
    plan = load("validate.alternatives.request.json")
    plan["candidates"][1] = {**plan["candidates"][1], **change}

    with pytest.raises(ValidationError):
        ItemPlan.model_validate(plan)
