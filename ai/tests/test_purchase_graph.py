"""발주 제안 그래프 흐름 테스트 (가짜 Spring). 실제 쇼핑몰 · 실제 Spring 은 부르지 않는다.

지금은 지정 상품 흐름만 있다. 대안 탐색은 다음 단계에서 테스트를 더한다.
가짜 Spring 과 계약 예시 값은 tests/purchase_fakes.py 에 있다.
"""

from datetime import datetime
from decimal import Decimal

import pytest

from app.graphs.purchase import (
    CheckOutcome,
    PurchaseOutcome,
    build_payload,
    build_purchase_graph,
    build_summary,
    order_qty,
    pick_option,
    units_per_order,
)
from app.models.executor import Product
from app.models.purchase import PurchaseContext, PurchasePlan
from tests.purchase_fakes import (
    COFFEE,
    CONTEXT,
    INVALID,
    MILK,
    OUT_OF_STOCK,
    START_INPUT,
    VALID,
    VALID_MILK_ONLY,
    FakeSpring,
    failed,
    load,
    lookup,
    run,
)


def test_designated_products_in_stock_are_validated_and_saved_without_search():
    spring = FakeSpring({"P-1001": COFFEE, "P-1002": MILK}, [VALID])

    result = run(spring)

    assert result["outcome"] == PurchaseOutcome.SAVED and result["suggestion_id"] == 700
    assert spring.looked_up == ["P-1001", "P-1002"]                    # 필요량 모름(시럽)은 조회하지 않는다
    plan = spring.validated[0]
    assert plan.supplier_id == 3
    coffee, milk = plan.items
    assert (coffee.item_id, coffee.product_ref, coffee.option_id, coffee.qty) == (21, "P-1001", "OPT-WHOLE", 10)   # ⌈9500 ÷ 1000⌉
    assert coffee.units_per_order == Decimal(1000) and coffee.alternative is None
    assert coffee.checked_at == COFFEE.finished_at                       # 조회 시각 = 실행기 결과 시각
    assert (milk.item_id, milk.qty, milk.units_per_order) == (22, 9, Decimal(10000))                 # ⌈84000 ÷ 10000⌉

    saved = spring.saved[0]
    assert (saved.suggestion_type, saved.status, saved.workflow_key) == ("PURCHASE", "PENDING", "purchase:store:1:supplier:3:0")
    assert saved.title == "쿠팡 발주 (원두 외 1개)" and saved.summary is None
    assert [line["lineAmount"] for line in saved.payload["items"]] == ["245000", "234000"]          # 금액은 Spring 계산 그대로
    assert saved.payload["totalAmount"] == "481500"
    assert saved.payload["items"][0]["unitsPerOrder"] == "1000"                                      # 계약처럼 camelCase · 문자열
    assert saved.evidence["checks"] == [
        {"itemId": 21, "productRef": "P-1001", "outcome": "OK", "planned": True},
        {"itemId": 22, "productRef": "P-1002", "outcome": "OK", "planned": True},
    ]
    assert [need["itemId"] for need in saved.evidence["needs"]] == [21, 22, 23]   # 필요량 모름도 근거로 남긴다
    assert saved.evidence["needs"][2]["reasons"] == ["NOT_INITIALIZED"]
    assert saved.evidence["validation"] == VALID.model_dump(mode="json")
    context = saved.generation_context
    assert context["jobId"] == 1 and context["graphVersion"] == "purchase-suggest/1"
    assert datetime.fromisoformat(context["generatedAt"]).tzinfo is not None


def test_out_of_stock_item_is_left_out_and_the_rest_is_saved():
    spring = FakeSpring({"P-1001": lookup("P-1001", **OUT_OF_STOCK), "P-1002": MILK}, [VALID_MILK_ONLY])

    result = run(spring)

    assert result["outcome"] == PurchaseOutcome.SAVED
    assert [line.item_id for line in spring.validated[0].items] == [22]
    saved = spring.saved[0]
    assert saved.title == "쿠팡 발주 (우유)"
    assert saved.summary == "이번 발주에서 빠진 품목: 원두 (지정 상품 품절)"
    assert saved.evidence["checks"][0] == {"itemId": 21, "productRef": "P-1001", "outcome": "OUT_OF_STOCK", "planned": False}
    assert [line["itemId"] for line in saved.payload["items"]] == [22]
    assert saved.payload["items"][0]["lineAmount"] == "234000" and saved.payload["totalAmount"] == "234000"


def test_product_not_found_is_a_confirmed_reason_and_lookup_continues():
    spring = FakeSpring({"P-1001": failed("FAILED", "PRODUCT_NOT_FOUND"), "P-1002": MILK}, [VALID_MILK_ONLY])

    result = run(spring)

    assert result["outcome"] == PurchaseOutcome.SAVED
    assert spring.saved[0].evidence["checks"][0]["outcome"] == "PRODUCT_NOT_FOUND"


@pytest.mark.parametrize(
    ("status", "code"),
    [("NEEDS_AUTH", "AUTH_REQUIRED"), ("NEEDS_AUTH", "SESSION_EXPIRED"), ("FAILED", "LOOKUP_ERROR"), ("FAILED", "EXPIRED")],
)
def test_login_or_lookup_error_stops_without_treating_it_as_out_of_stock(status, code):
    spring = FakeSpring({"P-1001": failed(status, code), "P-1002": MILK}, [VALID])

    result = run(spring)

    assert result["outcome"] == PurchaseOutcome.LOOKUP_STOPPED and result["stop_reason"] == code
    assert spring.looked_up == ["P-1001"]                               # 다음 품목도 보지 않고 멈춘다
    assert spring.validated == [] and spring.saved == []                 # 승인할 수 있는 제안을 만들지 않는다


def test_invalid_plan_is_not_saved():
    spring = FakeSpring({"P-1001": COFFEE, "P-1002": MILK}, [INVALID])

    result = run(spring)

    assert result["outcome"] == PurchaseOutcome.VALIDATION_FAILED
    assert len(spring.validated) == 1 and spring.saved == []


def test_nothing_to_plan_ends_without_validation():
    spring = FakeSpring({"P-1001": lookup("P-1001", **OUT_OF_STOCK), "P-1002": lookup("P-1002", **OUT_OF_STOCK)}, [])

    result = run(spring)

    assert result["outcome"] == PurchaseOutcome.NO_PLAN
    assert [check["outcome"] for check in result["checks"]] == ["OUT_OF_STOCK", "OUT_OF_STOCK"]
    assert spring.validated == [] and spring.saved == []


def with_config(**changes) -> PurchaseContext:
    """원두(21)의 구매 설정을 바꾼 맥락."""
    coffee = CONTEXT.items[0]
    config = coffee.purchase_config.model_copy(update=changes)
    return CONTEXT.model_copy(update={"items": [coffee.model_copy(update={"purchase_config": config}), *CONTEXT.items[1:]]})


def test_url_only_designated_product_is_not_replaced_by_search():
    context = with_config(product_ref=None, product_url="https://shop.example/p/1001")
    spring = FakeSpring({"P-1002": MILK}, [VALID_MILK_ONLY], context=context)

    run(spring)

    assert spring.looked_up == ["P-1002"]
    assert spring.saved[0].evidence["checks"][0] == {
        "itemId": 21, "productRef": None, "outcome": "DESIGNATED_URL_ONLY", "planned": False,
    }


def test_item_without_designated_product_is_left_for_search():
    context = with_config(product_ref=None)
    spring = FakeSpring({"P-1002": MILK}, [VALID_MILK_ONLY], context=context)

    run(spring)

    assert spring.saved[0].evidence["checks"][0]["outcome"] == "NO_DESIGNATED_PRODUCT"


@pytest.mark.parametrize(
    ("coffee", "context", "expected"),
    [
        (lookup("P-1001", packUnit="봉"), CONTEXT, "UNIT_UNKNOWN"),
        (COFFEE, "OPT-GROUND", "OPTION_UNKNOWN"),                       # 설정한 옵션이 상품에 없음
        (lookup("P-1001", sellerName="  "), CONTEXT, "PRODUCT_DATA_INVALID"),   # 빈 판매자: 작업 전체를 실패시키지 않는다
        (lookup("P-1001", name=""), CONTEXT, "PRODUCT_DATA_INVALID"),
        (lookup("P-9999"), CONTEXT, "PRODUCT_DATA_INVALID"),            # 조회한 것과 다른 상품 번호
    ],
)
def test_unusable_lookup_leaves_only_that_item_out(coffee, context, expected):
    if context == "OPT-GROUND":
        context = with_config(option_id="OPT-GROUND")
    spring = FakeSpring({"P-1001": coffee, "P-1002": MILK}, [VALID_MILK_ONLY], context=context)

    result = run(spring)

    assert result["outcome"] == PurchaseOutcome.SAVED
    assert spring.saved[0].evidence["checks"][0]["outcome"] == expected
    assert [line["itemId"] for line in spring.saved[0].payload["items"]] == [22]


def test_each_lookup_is_its_own_step():
    # 조회마다 체크포인트 · 작업 기한 연장이 되도록 품목마다 한 단계씩 지난다
    spring = FakeSpring({"P-1001": COFFEE, "P-1002": MILK}, [VALID])

    steps = [next(iter(update)) for update in build_purchase_graph(spring).stream(dict(START_INPUT), stream_mode="updates")]

    assert steps == ["load_context", "check_item", "check_item", "make_plan", "validate", "save"]


def test_no_needed_items_ends_without_lookup():
    items = [item.model_copy(update={"need_qty": None}) for item in CONTEXT.items]
    spring = FakeSpring({}, [], context=CONTEXT.model_copy(update={"items": items}))

    result = run(spring)

    assert result["outcome"] == PurchaseOutcome.NO_PLAN
    assert spring.looked_up == [] and spring.validated == []


def test_payload_is_not_built_when_spring_amounts_miss_a_planned_item():
    plan = PurchasePlan.model_validate(load("validate.request.json"))   # 원두(21) · 우유(22)

    with pytest.raises(ValueError, match=r"빠졌습니다: \[21\]"):
        build_payload(plan, VALID_MILK_ONLY)


# ---------- 계산 함수 ----------


def product(**data) -> Product:
    return lookup("P-1", **data).data


@pytest.mark.parametrize(
    ("pack_qty", "pack_unit", "item_unit", "expected"),
    [
        (1000, "g", "G", Decimal(1000)),
        (1, "kg", "G", Decimal(1000)),
        (1, "L", "ML", Decimal(1000)),          # 대소문자 · 앞뒤 공백은 무시
        (500, " mL ", "ML", Decimal(500)),
        (12, "개", "EA", Decimal(12)),
        (1, "kg", "ML", None),                  # 무게를 부피로 바꾸지 않는다
        (1, "봉", "G", None),
    ],
)
def test_units_per_order(pack_qty, pack_unit, item_unit, expected):
    assert units_per_order(product(packQty=pack_qty, packUnit=pack_unit), item_unit) == expected


@pytest.mark.parametrize(
    ("need", "per_order", "expected"),
    [("9500", "1000", 10), ("10000", "1000", 10), ("1", "1000", 1), ("84000", "10000", 9), ("0.5", "0.25", 2)],
)
def test_order_qty_rounds_up(need, per_order, expected):
    assert order_qty(Decimal(need), Decimal(per_order)) == expected


def test_pick_option():
    one = product(options=[{"optionId": "A", "optionName": "a"}])
    two = product(options=[{"optionId": "A", "optionName": "a"}, {"optionId": "B", "optionName": "b"}])
    assert pick_option(one, None) == "A"                # 설정이 없어도 하나뿐이면 그것
    assert pick_option(two, None) is None               # 여럿이면 짐작하지 않는다
    assert pick_option(two, "B") == "B"
    assert pick_option(two, "C") is None                # 설정한 옵션이 상품에 없음


def test_summary_lists_only_missing_items():
    checks = [
        {"itemId": 21, "productRef": "P-1001", "outcome": CheckOutcome.PRODUCT_NOT_FOUND.value, "planned": False},
        {"itemId": 22, "productRef": "P-1002", "outcome": CheckOutcome.OK.value, "planned": True},
    ]
    assert build_summary(CONTEXT, checks) == "이번 발주에서 빠진 품목: 원두 (지정 상품 없음)"
    assert build_summary(CONTEXT, checks[1:]) is None


def test_config_none_purchase_item_with_need_is_left_for_search():
    coffee = CONTEXT.items[0].model_copy(update={"purchase_config": None})
    context = CONTEXT.model_copy(update={"items": [coffee, *CONTEXT.items[1:]]})
    spring = FakeSpring({"P-1002": MILK}, [VALID_MILK_ONLY], context=context)

    run(spring)

    assert spring.saved[0].evidence["checks"][0]["outcome"] == "NO_DESIGNATED_PRODUCT"
