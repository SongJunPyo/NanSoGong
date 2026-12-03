"""contracts/coupon-suggest/ 예시 JSON 으로 쿠폰 제안 계약을 확인한다 (#168, docs/rules/ai.md 계약 테스트).

Spring 쪽(#150)도 같은 파일로 Java 계약 테스트를 만든다. 칸 이름이 한쪽만 바뀌면 여기서 실패한다.
"""

import json
from decimal import Decimal
from pathlib import Path

import pytest
from pydantic import ValidationError

from app.models.coupon import (
    ActiveCoupon,
    CouponBudget,
    CouponCalculated,
    CouponCondition,
    CouponContext,
    CouponIssue,
    CouponMenu,
    CouponMenuCalc,
    CouponPrecheck,
    CouponSettings,
    CouponValidation,
    HourSales,
    SalesPeriod,
    TimeRange,
    WeekdaySales,
)
from app.models.suggestion import SuggestionSave
from tests.coupon_fakes import BLOCKED_CONTEXT, CONDITION, VALID, FakeSpring, FakeWriter, run

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "coupon-suggest"


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


def json_names(model) -> set[str]:
    """모델 칸의 JSON 이름(camelCase) 목록."""
    return {field.alias or name for name, field in model.model_fields.items()}


def test_context_example_has_same_fields_as_python_models():
    example = load("context.response.json")
    context = CouponContext.model_validate(example)

    # 이름이 다른 칸은 Pydantic 이 조용히 무시하므로, 예시와 모델의 칸 이름이 같아야 한다
    assert set(example) == json_names(CouponContext)
    assert set(example["couponSettings"]) == json_names(CouponSettings)
    assert set(example["salesPeriod"]) == json_names(SalesPeriod)
    assert set(example["budget"]) == json_names(CouponBudget)
    assert set(example["precheck"]) == json_names(CouponPrecheck)
    # 빈 목록이면 all() 이 아무것도 확인하지 않고 통과하므로, 예시에 항목이 있는지 먼저 본다
    for key, model in [
        ("menus", CouponMenu),
        ("activeCoupons", ActiveCoupon),
        ("salesByHour", HourSales),
        ("salesByWeekday", WeekdaySales),
    ]:
        assert example[key] and all(set(row) == json_names(model) for row in example[key])
    hours = example["couponSettings"]["excludedHours"]
    assert hours and all(set(row) == json_names(TimeRange) for row in hours)

    assert context.coupon_settings.readjust_limit == 2
    assert context.precheck.ok is True
    assert context.base_suggestion is None


def test_unknown_cost_and_sales_stay_none_not_zero():
    context = CouponContext.model_validate(load("context.response.json"))
    strawberry = next(menu for menu in context.menus if menu.menu_id == 13)

    assert strawberry.unit_cost is None
    assert strawberry.max_unit_discount is None                         # 원가를 모르면 할인 상한도 모른다
    assert strawberry.recent_sales_qty is None


def test_max_unit_discount_is_half_of_unit_profit_rounded_down():
    for menu in CouponContext.model_validate(load("context.response.json")).menus:
        if menu.unit_cost is not None:
            assert menu.max_unit_discount == ((menu.price - menu.unit_cost) / 2).to_integral_value(rounding="ROUND_FLOOR")


def test_sales_by_hour_has_24_rows_and_weekday_rows_mon_to_sun():
    context = CouponContext.model_validate(load("context.response.json"))

    assert [row.hour for row in context.sales_by_hour] == list(range(24))
    assert [row.day_of_week for row in context.sales_by_weekday] == ["MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"]   # #258
    assert sum(r.orders for r in context.sales_by_weekday) == sum(r.orders for r in context.sales_by_hour)   # 같은 기간 · 같은 주문
    assert context.sales_period.received_days == 28


def test_old_weekday_checkpoint_has_unknown_sample_size_and_average():
    row = WeekdaySales.model_validate({"dayOfWeek": "MON", "orders": 0, "salesAmount": 0})

    assert row.days is None and row.average_orders is None


@pytest.mark.parametrize("days", [0, -1])
def test_weekday_sample_size_must_be_positive(days):
    with pytest.raises(ValidationError):
        WeekdaySales.model_validate({"dayOfWeek": "MON", "orders": 0, "salesAmount": 0, "days": days})


def test_context_without_sales_breakdown_still_reads_as_unknown():
    example = load("context.response.json")
    del example["salesByHour"], example["salesByWeekday"]               # Spring 이 아직 보내지 않는 경우

    context = CouponContext.model_validate(example)

    assert context.sales_by_hour is None and context.sales_by_weekday is None


def test_validate_request_is_exactly_what_python_sends():
    example = load("validate.request.json")

    sent = CouponCondition.model_validate(example).model_dump(mode="json")

    assert sent == example                      # 칸 이름 · 날짜 모양 · Decimal 문자열까지 같다


@pytest.mark.parametrize(
    "change",
    [
        {"menuIds": []},                        # 적용 메뉴 없음
        {"discountValue": "0"},                 # 할인 0
        {"issueQty": 0},
        {"discountType": "FREE"},
        {"timeRanges": [{"start": "25:00", "end": "26:00"}]},
        {"name": "   "},
        {"reason": "   "},
        {"menuIds": [10, 10]},                  # 같은 메뉴 두 번
        {"menuIds": [-1]},
        {"discountType": "RATE", "discountValue": "150"},
        {"discountType": "RATE", "discountValue": "100"},   # 적용 가격 0원
        {"discountType": "RATE", "discountValue": "0.5"},
        {"daysOfWeek": ["MON", "MON"]},
        {"daysOfWeek": ["MONDAY"]},
        {"discountValue": "499.5"},             # 정액은 원 단위
        {"validFrom": "2026-12-13", "validTo": "2026-12-07"},
        {"timeRanges": [{"start": "22:00", "end": "02:00"}]},   # 자정을 넘는 구간
        {"menuIds": list(range(1, 52))},        # Spring @Size(max = 50)
        {"timeRanges": [{"start": f"{h:02d}:00", "end": f"{h:02d}:30"} for h in range(9, 15)]},   # 6개, Spring @Size(max = 5)
    ],
)
def test_condition_rejects_values_spring_would_reject(change):
    with pytest.raises(ValidationError):
        CouponCondition.model_validate({**load("validate.request.json"), **change})


def test_condition_accepts_boundary_values():
    base = load("validate.request.json")

    CouponCondition.model_validate({**base, "discountType": "RATE", "discountValue": "1"})
    CouponCondition.model_validate({**base, "discountType": "RATE", "discountValue": "99"})
    CouponCondition.model_validate({**base, "validFrom": "2026-12-07", "validTo": "2026-12-07"})    # 하루짜리
    CouponCondition.model_validate({**base, "timeRanges": [], "daysOfWeek": []})                    # 매일 하루 종일


@pytest.mark.parametrize("name", ["validate.valid.response.json", "validate.invalid.response.json"])
def test_validate_response_examples_have_same_fields_as_python_models(name):
    example = load(name)
    validation = CouponValidation.model_validate(example)

    assert set(example) == json_names(CouponValidation)
    assert set(example["calculated"]) == json_names(CouponCalculated)
    assert all(set(menu) == json_names(CouponMenuCalc) for menu in example["calculated"]["menus"])
    assert all(set(issue) == json_names(CouponIssue) for issue in example["issues"])
    assert validation.valid is (not validation.issues)


def test_invalid_response_without_calculation_still_gives_issues():
    example = {**load("validate.invalid.response.json"), "calculated": None}

    assert CouponValidation.model_validate(example).issues


@pytest.mark.parametrize("name", ["suggestion.pending.request.json", "suggestion.precheck.request.json"])
def test_suggestion_save_example_is_exactly_what_python_sends(name):
    example = load(name)

    assert SuggestionSave.model_validate(example).model_dump(mode="json") == example


def test_graph_sends_the_same_fields_as_save_examples():
    # 예시만 맞고 그래프가 다른 모양을 보내면 안 되므로, 가짜 Spring 으로 그래프를 돌려 실제 저장 요청을 비교한다
    pending, held = FakeSpring([VALID]), FakeSpring([], context=BLOCKED_CONTEXT)
    run(pending, FakeWriter([CONDITION]))
    run(held, FakeWriter([]))

    for spring, name in [(pending, "suggestion.pending.request.json"), (held, "suggestion.precheck.request.json")]:
        sent, example = spring.saved[0].model_dump(mode="json"), load(name)
        assert set(sent) == set(example)
        assert set(sent["evidence"]) == set(example["evidence"])
        assert set(sent["evidence"]["validation"] or {}) == set(example["evidence"]["validation"] or {})   # 보류는 둘 다 null
        assert set(sent["generationContext"]) == set(example["generationContext"])
        assert set(sent["payload"]) == set(example["payload"])         # 사전 점검 보류는 둘 다 {}
        assert (sent["status"], sent["evidence"]["stage"]) == (example["status"], example["evidence"]["stage"])
    assert held.saved[0].title == load("suggestion.precheck.request.json")["title"]


def test_valid_response_numbers_are_decimal():
    menu = CouponValidation.model_validate(load("validate.valid.response.json")).calculated.menus[0]

    assert menu.coupon_price == menu.price - menu.discount_amount == Decimal("4000")
    assert menu.margin_rate == Decimal("66.3")


def test_invalid_response_keeps_unknown_values_as_none():
    validation = CouponValidation.model_validate(load("validate.invalid.response.json"))
    menus = {menu.menu_id: menu for menu in validation.calculated.menus}

    assert [issue.code for issue in validation.issues] == ["LOW_MARGIN", "DISCOUNT_EXCEEDS_PRICE", "COST_UNKNOWN", "OVER_BUDGET"]
    assert menus[10].margin_rate == Decimal("-35.0")                    # (1000 − 1350) ÷ 1000 × 100
    assert menus[11].coupon_price is None and menus[11].margin_rate is None     # 할인액 = 판매가 → 0원
    assert menus[13].unit_cost is None and menus[13].margin_rate is None        # 원가 모름
    assert validation.calculated.max_discount_amount == 30 * Decimal("3500")    # 발행 수량 × 가장 큰 할인액
    assert validation.calculated.budget_remaining_after == Decimal("-35000")
    assert next(issue for issue in validation.issues if issue.code == "OVER_BUDGET").menu_id is None


# ---------- 재생성 (#195) ----------


def test_regenerate_job_input_and_plain_input():
    from app.models.coupon import CouponJobInput

    example = load("job.regenerate.input.json")
    job_input = CouponJobInput.model_validate(example)

    assert set(example) == json_names(CouponJobInput)
    assert job_input.base_suggestion_id == 41 and job_input.request == example["request"]
    assert CouponJobInput.model_validate({}).request is None                # 처음 추천은 빈 객체
    for bad in ({"request": "줄여 주세요"}, {"baseSuggestionId": 41}, {"baseSuggestionId": 41, "request": "  "},
                {"baseSuggestionId": 41, "request": "가" * 301}, {"baseSuggestionId": 0, "request": "줄여 주세요"}):
        with pytest.raises(ValidationError):
            CouponJobInput.model_validate(bad)


def test_regenerate_context_has_base_suggestion_with_same_fields():
    from app.models.coupon import BaseSuggestion

    example = load("context.regenerate.response.json")
    context = CouponContext.model_validate(example)

    assert set(example) == json_names(CouponContext)
    assert set(example["baseSuggestion"]) == json_names(BaseSuggestion)
    assert context.base_suggestion.suggestion_id == 41 and context.base_suggestion.status == "PENDING"
    # 기준 제안의 조건은 검증 요청과 같은 모양이다
    assert CouponCondition.model_validate(context.base_suggestion.payload).name == example["baseSuggestion"]["payload"]["name"]
