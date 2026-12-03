"""홈 AI 운영 분석의 LLM 출력 검사 (#298): 문장 속 숫자 · 날짜 · 가리키는 제안 번호. 외부 의존 없음.

맥락은 계약 예시(contracts/home-analysis/context.response.json)를 쓴다.
- 숫자: 매출 182000 · 640000, 증감 -458000 · -71.6%, 주문 31 · 102, 우유 추정 재고 1800, 기온 3.5, 강수 확률 20 …
- 날짜: 2026-12-02 (기준), 11-25 (비교), 12-03 (도착 예정), 12-04 (소진 예상), 12-06 (공휴일)
- 번호: 품목 11 · 12 · 13, 발주 501 → 숫자로 쓸 수 없다
- 결정 대기 제안: 123번 쿠폰 "평일 오후 라떼 10% 할인", 124번 발주 "서울유업 우유 12L"
숫자 · 날짜를 읽는 규칙 자체는 매출 분석 검사(test_sales_analysis_check.py)가 확인한다. 여기서는 홈 맥락에서 달라지는 것만 본다.
"""

import json
from decimal import Decimal
from pathlib import Path

import pytest

from app.graphs.home_analysis import allowed_keys, change_signs, draft_problems, without_repeated_conflicts
from app.graphs.sales_analysis import unknown_numbers
from app.models.home_analysis import HomeAnalysisContext, HomeAnalysisDraft
from tests.sales_analysis_fakes import change_fields

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "home-analysis"


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


# 그래프 상태와 같은 모양: 모델을 한 번 거친 JSON
CONTEXT = HomeAnalysisContext.model_validate(load("context.response.json")).model_dump(mode="json")
ALLOWED = allowed_keys(CONTEXT)
MENU_SUGGESTION = {
    "suggestionId": 125, "suggestionType": "MENU", "status": "PENDING",
    "title": "신메뉴 추천: 바닐라 라떼", "summary": None, "businessDate": "2026-12-02",
}


def draft(summary=("오늘 처리할 일이 있어요",), tasks=(), conflicts=()) -> HomeAnalysisDraft:
    return HomeAnalysisDraft.model_validate({"summary": list(summary), "tasks": list(tasks), "conflicts": list(conflicts)})


def task(type_: str = "PURCHASE", suggestion_id: int | None = 124, title: str = "우유 발주 보완") -> dict:
    return {"type": type_, "urgency": "URGENT", "title": title, "reason": "우유가 부족해요", "suggestionId": suggestion_id}


def conflict(kind: str = "STOCK_SHORTAGE", suggestion_id: int = 123, related: int | None = None) -> dict:
    return {"kind": kind, "suggestionId": suggestion_id, "relatedSuggestionId": related, "reason": "부족한 우유를 더 써요"}


# ---------- 숫자 · 날짜 ----------


@pytest.mark.parametrize(
    "text",
    [
        "오늘 매출은 182,000원, 주문은 31건이에요",
        "지난주 같은 요일(11월 25일) 매출 640,000원보다 71.6% 적어요",      # 맥락은 -71.6
        "우유 추정 재고가 1,800으로 발주 검토 기준 5,000보다 적어요",
        "원두는 12월 4일에 소진될 것으로 예상돼요",
        "입고가 끝나지 않은 발주가 1건 있고 도착 예정일은 12월 3일이에요",
        "기온 3.5도, 강수 확률 20% 예보예요",
        "12월 6일은 공휴일이에요",
        "라떼 10% 할인 쿠폰이 결정 대기 중이에요",                          # 결정 대기 제안 요약의 숫자
        "우유 12L 발주 제안을 보완해 주세요",
    ],
)
def test_values_from_the_context_pass(text):
    assert unknown_numbers(text, ALLOWED) == []


@pytest.mark.parametrize(
    ("text", "unknown"),
    [
        ("매출이 70% 줄었어요", ["70"]),                    # 지어낸 비율
        ("매출이 약 72% 줄었어요", ["72"]),                 # 반올림한 값
        ("우유가 1.8L 남았어요", ["1.8"]),                  # 단위를 바꾼 값 (맥락은 1800 ML)
        ("쿠폰으로 주문이 13건 늘 수 있어요", ["13"]),      # 13 은 품목 번호에만 있다
        ("발주 501건을 확인해 주세요", ["501"]),            # 발주 번호
        ("주문이 123건이에요", ["123"]),                    # 제안 번호
        ("12월 5일에 도착해요", ["12월 5일"]),              # 맥락에 없는 날짜
        ("7일 안에 공휴일이 있어요", ["7일"]),              # 일수 칸이 없어 날짜의 일(日)만 "N일" 로 통한다
        ("오전 10시 40분 기준이에요", ["40"]),              # 기준 시각의 분 (10 은 제안 요약 "10% 할인" 에 있다)
    ],
)
def test_values_not_in_the_context_are_reported_as_written(text, unknown):
    assert unknown_numbers(text, ALLOWED) == unknown


def test_id_fields_are_skipped_at_any_depth_but_same_value_elsewhere_still_counts():
    # 품목 번호 11 은 못 쓰지만, 같은 값이 수량 칸에 있으면 쓸 수 있다
    inventory = {**CONTEXT["home"]["inventory"], "checkCount": 11}
    allowed = allowed_keys({**CONTEXT, "home": {**CONTEXT["home"], "inventory": inventory}})

    assert unknown_numbers("확인할 품목이 11개예요", ALLOWED) == ["11"]
    assert unknown_numbers("확인할 품목이 11개예요", allowed) == []


def test_unread_sources_do_not_break_the_check():
    # 원천을 읽지 못하면 그 묶음이 null 이다. 남은 값(기준 날짜 · 제안)으로만 본다
    home = {**CONTEXT["home"], "sales": None, "inventory": None, "receiving": None, "weather": None, "upcomingHolidays": None}
    allowed = allowed_keys({**CONTEXT, "home": home})

    assert unknown_numbers("12월 2일 자료를 읽지 못했어요", allowed) == []
    assert unknown_numbers("매출이 182,000원이에요", allowed) == ["182,000"]


# ---------- 증감 방향 (#346) ----------


def test_only_the_sales_changes_have_a_known_direction():
    # 오늘 매출 · 주문 수의 증감(모두 음수)만 방향을 안다. 발주 검토 기준(reorderPoint)은 이름이 Point 로 끝나도 증감이 아니다
    assert change_signs(CONTEXT) == {Decimal(n): -1 for n in ("458000", "71.6", "71", "69.6")}


def test_contract_example_has_only_the_change_fields_the_direction_check_knows():
    # 홈 맥락에서 이름이 Change · RatePoint 로 끝나는 칸이 늘거나 바뀌면 여기서 걸린다 (예시 파일과 Spring 타입의 칸 이름은 HomeAnalysisContractTest 가 맞춘다)
    assert change_fields(CONTEXT["home"]) == {
        "sales.salesChange.amount", "sales.salesChange.rate",
        "sales.orderCountChange.amount", "sales.orderCountChange.rate",
    }


def test_opposite_direction_is_reported_with_where_it_is():
    bad = draft(["오늘 매출이 지난주 같은 요일보다 458,000원 늘었어요", "주문은 71건 줄었어요"])

    assert draft_problems(bad, CONTEXT) == ["요약 1: 증감 방향이 자료와 반대인 숫자 458,000(자료에서는 줄어든 값)"]


def test_amount_and_rate_in_parentheses_are_both_checked():
    # 매출 분석과 같은 검사 (#366): 금액(비율) 꼴은 두 숫자 모두 본다
    assert draft_problems(draft(["오늘 매출이 지난주 같은 요일보다 458,000원(71.6%) 줄었어요"]), CONTEXT) == []
    assert draft_problems(draft(["오늘 매출이 지난주 같은 요일보다 458,000원(71.6%) 늘었어요"]), CONTEXT) == [
        "요약 1: 증감 방향이 자료와 반대인 숫자 458,000(자료에서는 줄어든 값), 71.6(자료에서는 줄어든 값)",
    ]


# ---------- 출력 전체 ----------


def test_contract_example_result_has_no_problems():
    example = load("result.request.json")
    good = draft(example["summary"], example["tasks"], example["conflicts"])

    assert draft_problems(good, CONTEXT) == []


def test_unknown_numbers_are_reported_with_where_they_are():
    bad = draft(
        summary=["오늘 매출은 182,000원이에요", "매출이 70% 줄었어요"],
        tasks=[task(title="우유 30L 발주")],
        conflicts=[{**conflict(), "reason": "쿠폰을 쓰면 우유가 2일 안에 떨어져요"}],     # 2일 은 기준 날짜의 일(日)이라 통과
    )

    assert draft_problems(bad, CONTEXT) == [
        "요약 2: 받은 자료에 없는 숫자 70",
        "처리할 일 1: 받은 자료에 없는 숫자 30",
    ]


def test_task_suggestion_must_be_in_the_pending_list():
    problems = draft_problems(draft(tasks=[task(), task(suggestion_id=999)]), CONTEXT)

    assert problems == ["처리할 일 2: 결정 대기 제안 목록에 없는 suggestionId 999"]


def test_task_suggestion_must_be_of_the_same_type():
    # 124번은 발주 제안이다. 쿠폰 할 일로 가리키면 Spring 이 400 으로 거절한다
    problems = draft_problems(draft(tasks=[task("COUPON", 124)]), CONTEXT)

    assert problems == ["처리할 일 1: suggestionId 124 는 PURCHASE 제안이라 type COUPON 과 맞지 않음"]


@pytest.mark.parametrize("type_", ["RECEIVING", "INVENTORY", "REVIEW"])
def test_task_types_without_a_suggestion_cannot_point_to_one(type_):
    # 목록에 있는 번호여도 안 된다 (Spring 400)
    assert draft_problems(draft(tasks=[task(type_, 124)]), CONTEXT) == [
        f"처리할 일 1: type {type_} 은 제안을 가리킬 수 없음 (suggestionId 는 null)"
    ]
    assert draft_problems(draft(tasks=[task(type_, None)]), CONTEXT) == []


def test_task_without_suggestion_is_fine_even_when_nothing_is_pending():
    context = {**CONTEXT, "pendingSuggestions": []}

    assert draft_problems(draft(tasks=[task("PURCHASE", None)]), context) == []
    assert draft_problems(draft(tasks=[task()]), context) == ["처리할 일 1: 결정 대기 제안 목록에 없는 suggestionId 124"]


def test_conflict_suggestion_must_be_in_the_pending_list():
    problems = draft_problems(draft(conflicts=[conflict(), conflict(suggestion_id=999)]), CONTEXT)

    assert problems == ["제안 충돌 2: 결정 대기 제안 목록에 없는 suggestionId 999"]


def test_stock_shortage_conflict_has_no_related_suggestion():
    problems = draft_problems(draft(conflicts=[conflict(related=124)]), CONTEXT)

    assert problems == ["제안 충돌 1: STOCK_SHORTAGE 는 relatedSuggestionId 를 쓰지 않음 (null)"]


def test_duplicate_conflict_needs_another_pending_suggestion():
    def problems(related):
        return draft_problems(draft(conflicts=[conflict("DUPLICATE", 123, related)]), CONTEXT)

    assert problems(124) == []                  # 유형이 달라도 된다 (같은 재료 · 같은 메뉴를 다루는 제안)
    assert problems(None) == ["제안 충돌 1: DUPLICATE 는 relatedSuggestionId 에 겹치는 다른 제안 번호가 필요함"]
    assert problems(123) == ["제안 충돌 1: 제안 123 이 자기 자신과 겹칠 수 없음"]
    assert problems(999) == ["제안 충돌 1: 결정 대기 제안 목록에 없는 relatedSuggestionId 999"]


def test_repeated_conflicts_keep_only_the_first():
    def kept(*conflicts):
        left = without_repeated_conflicts(draft(conflicts=conflicts)).conflicts
        return [(c.kind, c.suggestion_id, c.related_suggestion_id, c.reason) for c in left]

    first = {**conflict("DUPLICATE", 123, 124), "reason": "둘 다 우유를 다뤄요"}
    assert kept(first, conflict("DUPLICATE", 124, 123)) == [("DUPLICATE", 123, 124, "둘 다 우유를 다뤄요")]    # 순서만 바꾼 쌍
    assert kept(first, conflict("DUPLICATE", 123, 124)) == [("DUPLICATE", 123, 124, "둘 다 우유를 다뤄요")]
    assert len(kept(conflict("STOCK_SHORTAGE", 123), conflict("STOCK_SHORTAGE", 123))) == 1
    # STOCK_SHORTAGE 는 reason 이 다르면 다른 재료일 수 있어 둘 다 남긴다
    assert len(kept(conflict("STOCK_SHORTAGE", 123), {**conflict("STOCK_SHORTAGE", 123), "reason": "원두도 더 써요"})) == 2
    # 종류가 다르거나 제안이 다르면 다른 충돌이라 모두 남는다 (순서 그대로)
    different = [conflict("STOCK_SHORTAGE", 123), conflict("DUPLICATE", 123, 124), conflict("STOCK_SHORTAGE", 124)]
    assert [c[:3] for c in kept(*different)] == [("STOCK_SHORTAGE", 123, None), ("DUPLICATE", 123, 124), ("STOCK_SHORTAGE", 124, None)]
    # STOCK_SHORTAGE 는 relatedSuggestionId 를 쓰지 않으므로 그 칸으로 같은 충돌을 가리지 않는다 (둘 다 남아 검사에 걸린다)
    assert len(kept(conflict("STOCK_SHORTAGE", 123, 124), conflict("STOCK_SHORTAGE", 124, 123))) == 2
    assert kept() == []


def test_every_problem_is_reported_together():
    # LLM 이 한 번에 고치도록 걸린 것을 모두 돌려준다
    context = {**CONTEXT, "pendingSuggestions": [*CONTEXT["pendingSuggestions"], MENU_SUGGESTION]}
    bad = draft(
        tasks=[task("MENU", 125), task("COUPON", 125), task("REVIEW", 123)],
        conflicts=[conflict("DUPLICATE", 999, None)],
    )

    assert draft_problems(bad, context) == [
        "처리할 일 2: suggestionId 125 는 MENU 제안이라 type COUPON 과 맞지 않음",
        "처리할 일 3: type REVIEW 은 제안을 가리킬 수 없음 (suggestionId 는 null)",
        "제안 충돌 1: 결정 대기 제안 목록에 없는 suggestionId 999",
        "제안 충돌 1: DUPLICATE 는 relatedSuggestionId 에 겹치는 다른 제안 번호가 필요함",
    ]
