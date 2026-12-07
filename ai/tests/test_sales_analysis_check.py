"""매출 AI 분석의 LLM 출력 검사 (#297): 문장 속 숫자 · 날짜 · 가리키는 제안 번호. 외부 의존 없음.

맥락은 계약 예시(contracts/sales-analysis/context.response.json)를 쓴다.
- 숫자: 매출 15000 · 20000, 증감 -5000 · -25.0%, 객단가 증감률 -62.5%, 원가율 19.0, 하루 평균 주문 2.00 …
- 날짜: 2026-11-02 · 11-03 (분석), 10-26 · 10-27 (비교). 12 · 26 · 10 · 11 은 숫자 값으로는 없다
- 검토 대기 제안: 123번 쿠폰 "평일 오후 라떼 500원 할인"
"""

import json
from decimal import Decimal
from pathlib import Path

import pytest

from app.graphs.sales_analysis import (
    ACTION_CATEGORIES,
    allowed_keys,
    change_signs,
    draft_problems,
    unknown_numbers,
    wrong_directions,
)
from app.models.sales_analysis import SalesAnalysisContext, SalesAnalysisDraft
from tests.sales_analysis_fakes import change_fields

EXAMPLE = Path(__file__).resolve().parents[2] / "contracts" / "sales-analysis" / "context.response.json"
# 그래프 상태와 같은 모양: 모델을 한 번 거친 JSON
CONTEXT = SalesAnalysisContext.model_validate(json.loads(EXAMPLE.read_text(encoding="utf-8"))).model_dump(mode="json")
ALLOWED = allowed_keys(CONTEXT)


def draft(causes=(), actions=()) -> SalesAnalysisDraft:
    return SalesAnalysisDraft.model_validate({"causes": list(causes), "actions": list(actions)})


# 제안 유형마다 맞는 분석 분류 (REVIEW 는 확인할 자료에 따라 고른다. 여기서는 매출 추이)
CATEGORY_OF = {**ACTION_CATEGORIES, "REVIEW": "SALES_TREND"}


def cause(observed: str, basis: str = "비교 기간 매출 대비") -> dict:
    return {"observed": observed, "basis": basis, "kind": "OBSERVED", "category": "SALES_TREND"}


def action(type_: str = "COUPON", suggestion_id: int | None = 123, title: str = "쿠폰 제안 확인", category: str | None = None) -> dict:
    return {
        "type": type_, "title": title, "reason": "매출이 줄었습니다", "suggestionId": suggestion_id,
        "category": category or CATEGORY_OF[type_],
    }


@pytest.mark.parametrize("title", ["아침 세트 검토", "커피 콤보 할인", "Breakfast bundle", "Breakfast set"])
def test_set_menu_actions_are_rejected(title):
    problems = draft_problems(draft(actions=[action(title=title, suggestion_id=None)]), CONTEXT)
    assert any("세트·콤보 메뉴는 제외" in problem for problem in problems)


def test_set_menu_reference_is_rejected_even_when_action_title_omits_set():
    context = json.loads(json.dumps(CONTEXT))
    context["pendingSuggestions"][0]["title"] = "아침 세트"
    problems = draft_problems(draft(actions=[action()]), context)
    assert any("세트·콤보 메뉴는 제외" in problem for problem in problems)


def test_individual_menu_coupon_remains_allowed():
    assert draft_problems(draft(actions=[action(title="오후 라떼 쿠폰 검토")]), CONTEXT) == []


# ---------- 숫자 · 날짜 ----------


@pytest.mark.parametrize(
    "text",
    [
        "매출이 줄었습니다",                                # 숫자 없음
        "매출이 20,000원에서 15,000원으로 5,000원 줄었습니다",
        "매출이 15000원입니다",                             # 쉼표 없이 적어도 같은 숫자
        "매출이 25% 줄었습니다",                            # 맥락은 -25.0: 부호 · 소수 표기 차이
        "매출이 -25.0% 변했습니다",
        "객단가가 62.5% 줄었습니다",
        "월요일 하루 평균 주문이 2.00건입니다",             # 맥락 2.00 은 2.0 으로 읽힌다. 값이 같으면 통과
        "원가율은 19%입니다",
        "11월 2일 매출이 15,000원입니다",
        "2026년 10월 26일 ~ 27일과 비교했습니다",           # 연 · 월 일 짝 · 일만 따로
        "2026-11-02 ~ 2026-11-03 기간입니다",
        "10월보다 11월 매출이 낮습니다",
        "라떼 500원 할인 쿠폰이 검토 대기 중입니다",        # 검토 대기 제안 제목의 숫자
    ],
)
def test_values_from_the_context_pass(text):
    assert unknown_numbers(text, ALLOWED) == []


@pytest.mark.parametrize(
    ("text", "unknown"),
    [
        ("매출이 12% 줄었습니다", ["12"]),                  # 지어낸 비율
        ("매출이 3,000원 줄었습니다", ["3,000"]),           # 지어낸 금액
        ("객단가가 약 63% 줄었습니다", ["63"]),             # 반올림한 값
        ("매출이 1.5만원입니다", ["1.5만"]),                # 단위를 바꾼 값
        ("매출이 2만원입니다", ["2만"]),                    # 앞 숫자(2)가 맥락에 있어도 단위가 붙으면 다른 값
        ("매출이 5천원 줄고 주문이 2배입니다", ["5천", "2배"]),
        ("매출이 15,0000원입니다", ["15"]),                 # 잘못 쓴 숫자를 15,000 으로 읽어 주지 않는다
        ("11월 12일 매출이 낮습니다", ["11월 12일"]),       # 맥락에 없는 날짜
        ("11월 26일 매출이 낮습니다", ["11월 26일"]),       # 11월 · 26일이 각각 있어도 그 날짜는 없다
        ("9월보다 줄었습니다", ["9월"]),
        ("100일에 매출이 가장 낮았습니다", ["100일"]),      # 100 은 비율 값이다. 일수 · 날짜가 아니면 "N일" 로 못 쓴다
        ("2026-11-12 매출이 낮습니다", ["2026-11-12"]),
        ("2026-13-45 매출이 낮습니다", ["2026-13-45"]),     # 없는 날짜
        ("매출이 26% 줄었습니다", ["26"]),                  # 26 은 날짜(10-26)에만 있다 → 비율로는 쓸 수 없다
        ("매출이 10% 줄었습니다", ["10"]),                  # 10 은 달(10월)에만 있다
        ("123% 늘었습니다", ["123"]),                       # 제안 번호는 숫자로 쓸 수 없다
        ("매출이 9시 10분에 줄었습니다", ["9", "10"]),      # 기준 시각(09:10)의 시 · 분도 숫자로 쓸 수 없다
        ("12% 줄고 2026-11-12 에 26% 늘었습니다", ["12", "2026-11-12", "26"]),   # 여러 개면 적힌 순서로 모두
    ],
)
def test_values_not_in_the_context_are_reported_as_written(text, unknown):
    assert unknown_numbers(text, ALLOWED) == unknown


def test_day_count_can_be_written_with_the_day_unit():
    # 일수 칸(days · receivedDays · compareDays)의 값은 날짜에 없어도 "N일" 로 쓸 수 있다
    period = {**CONTEXT["sales"]["period"], "days": 30, "receivedDays": 28}
    allowed = allowed_keys({**CONTEXT, "sales": {**CONTEXT["sales"], "period": period}})

    assert unknown_numbers("30일 가운데 28일 치 판매 자료를 받았습니다", allowed) == []
    assert unknown_numbers("30일 가운데 29일 치", allowed) == ["29일"]


def test_thousands_comma_is_not_confused_with_a_list_comma():
    # "15,000" 은 숫자 하나, "2,3" 은 숫자 둘 (2 · 3 모두 맥락에 있다)
    assert unknown_numbers("주문 2,3건과 매출 15,000원", ALLOWED) == []
    assert unknown_numbers("주문 2,12건", ALLOWED) == ["12"]


def test_pending_suggestion_text_can_be_quoted_as_written():
    # 제목 속 날짜 · 단위 붙은 숫자는 적힌 그대로만 통한다. 날짜 조각(11 · 5)이 일반 숫자가 되지 않는다
    title = "2026-11-05 라떼 1만원 할인 (11월 5일까지)"
    context = {**CONTEXT, "pendingSuggestions": [{**CONTEXT["pendingSuggestions"][0], "title": title}]}
    allowed = allowed_keys(context)

    assert unknown_numbers(f"검토 대기 중인 '{title}' 쿠폰", allowed) == []
    assert unknown_numbers("11월 5일까지인 1만원 할인 쿠폰", allowed) == []
    assert unknown_numbers("매출이 11% 줄어 5% 할인", allowed) == ["11", "5"]


# ---------- 증감 방향 (#346) ----------

SIGNS = change_signs(CONTEXT)
DOWN_25 = "25(자료에서는 줄어든 값)"


def test_only_change_values_with_one_meaning_have_a_known_direction():
    # 예시 맥락의 증감은 대부분 음수(줄어듦)다. 방향을 아는 값 = 증감 칸에만 있고 부호가 하나인 값
    assert SIGNS == {Decimal(n): -1 for n in ("25", "62.5", "179.3", "950", "12500", "29050")}
    # 5000: 매출 증감(-5000)이면서 취소 금액 · 기타 비용 / 100: 주문 증감률(+)이면서 원가 확인 비율 / 25000: 운영 비용 증감이면서 운영 비용
    assert not {Decimal("5000"), Decimal("100"), Decimal("25000"), Decimal("0")} & SIGNS.keys()


@pytest.mark.parametrize(
    "text",
    [
        "매출이 25% 줄었습니다",
        "매출이 -25.0% 감소했습니다",
        "객단가가 62.5%나 떨어졌습니다",
        "매출이 25% 변했습니다",                            # 방향 낱말이 없다
        "매출 증가율은 25%입니다",                          # 낱말이 숫자 앞에 있으면 보지 않는다
        "매출이 5,000원 늘었습니다",                        # 5000 은 취소 금액이기도 해서 방향을 모른다
        "10월 매출이 25% 더 많았습니다",                    # 많다 · 적다는 어느 기간 기준인지 몰라 보지 않는다
        "25일에 매출이 늘었습니다",                         # 날짜 단위가 붙은 숫자
        "라떼 500원 할인 쿠폰으로 주문이 늘어날 수 있습니다",
        # 숫자와 낱말 사이에 조사 · 쉼표 · 다른 낱말이 있으면 다른 항목 이야기다
        "객단가가 62.5% 낮아졌지만 주문은 늘었습니다",
        "매출 25%, 주문 2건이 늘었습니다",
        "매출 감소율 25%는 주문이 늘었는데도 큽니다",
        "객단가 변화 12,500원이 주문이 늘어난 효과보다 큽니다",
        # 일어난 변화가 아니라 필요 · 조건 · 목표를 말하는 꼴은 보지 않는다
        "객단가가 12,500원 올라야 비교 기간 수준으로 돌아갑니다",
        "매출 25% 증가가 필요합니다",
        "매출이 25% 늘어야 비교 기간 수준입니다",
        # 가정 · 조건 · 부정 · 물음은 일어난 변화가 아니다
        "객단가가 12,500원 증가한다면 비교 기간 수준을 회복합니다",
        "매출이 25% 늘어난다면 회복됩니다",
        "매출이 25% 늘었다면 좋았을 것입니다",
        "객단가가 12,500원 올랐어야 비교 기간 수준입니다",
        "매출이 25% 증가한 것은 아닙니다",
        "매출이 25% 늘었다고 보기 어렵습니다",
        "매출이 25% 늘었는지 확인이 필요합니다",
        # 같은 문장의 숫자 앞에 뜻을 뒤집는 낱말이 있으면 보지 않는다 (적자가 늘었다 = 이익이 줄었다)
        "예상 이익 적자 폭이 29,050원 늘었습니다",
        "적자가 비교 기간과 견주어 보면 29,050원 늘었습니다",
        "매출 감소 폭이 25% 늘었습니다",
        "매출 증감률이 -25.0% 증가했습니다",                # 부호를 붙여 쓴 것은 방향이 아니라 표기 문제다 (프롬프트가 막는다)
        # 금액과 비율을 괄호로 함께 쓴 꼴 (#366)
        "매출이 5,000원(25.0%) 줄었습니다",
        "객단가가 12,500원(62.5%) 줄었고 재료 원가는 950원(25.0%) 줄었습니다",
        "객단가가 12,500원(-62.5%) 올랐습니다",             # 어느 한쪽에 부호를 붙여 쓰면 두 숫자 모두 표기 문제로 본다
        "객단가가 -12,500원(62.5%) 올랐습니다",
        "예상 이익이 29,050원(\n179.3%) 늘었습니다",         # 줄바꿈을 넘어 짝짓지 않는다 (칸을 줄바꿈으로 잇는다)
        "객단가 변화(62.5%) 올랐습니다",                    # 괄호 앞에 짝이 되는 숫자가 없다
        "매출이 15,000원(주문 25건) 늘었습니다",            # 괄호 안에 다른 낱말이 있으면 다른 항목 이야기일 수 있다
        "매출이 25 줄었습니다(62.5%)",                      # 괄호가 낱말 뒤에 있다
    ],
)
def test_direction_like_the_data_or_unclear_passes(text):
    assert wrong_directions(text, SIGNS) == []


@pytest.mark.parametrize(
    ("text", "wrong"),
    [
        ("매출이 25% 늘었습니다", [DOWN_25]),
        ("매출이 25%가량 증가했습니다", [DOWN_25]),
        ("객단가가 62.5%나 올랐습니다", ["62.5(자료에서는 줄어든 값)"]),
        ("예상 이익이 29,050원 늘었고 179.3% 상승했습니다", ["29,050(자료에서는 줄어든 값)", "179.3(자료에서는 줄어든 값)"]),
        ("주문 수는 100% 줄었지만 매출은 25% 늘었습니다", [DOWN_25]),     # 숫자마다 바로 뒤 낱말을 본다. 100 은 방향을 모른다
        ("적자가 났습니다. 매출은 25% 늘었어요", [DOWN_25]),              # 뜻을 뒤집는 낱말은 같은 문장 안에서만 본다
        # 금액과 비율을 괄호로 함께 쓴 꼴은 두 숫자 모두 본다 (#366). 5000 은 방향을 모른다
        ("매출이 5,000원(25.0%) 늘었습니다", ["25.0(자료에서는 줄어든 값)"]),
        ("객단가가 12,500원(62.5%) 올랐고", ["12,500(자료에서는 줄어든 값)", "62.5(자료에서는 줄어든 값)"]),
        ("재료 원가가 25%(950원)나 증가했습니다", [DOWN_25, "950(자료에서는 줄어든 값)"]),
        ("객단가가 12,500원 (62.5%) 올랐습니다", ["12,500(자료에서는 줄어든 값)", "62.5(자료에서는 줄어든 값)"]),     # 괄호 앞 빈칸
        ("객단가가 12,500원  ( 62.5%\t) 올랐습니다", ["12,500(자료에서는 줄어든 값)", "62.5(자료에서는 줄어든 값)"]),  # 괄호 앞뒤 · 안 빈칸 · 탭
        # "+" 는 부호와 낱말이 같은 방향이라 표기 문제가 아니다
        ("매출 증감률이 +25.0% 증가했습니다", ["25.0(자료에서는 줄어든 값)"]),
        ("객단가가 +12,500원(62.5%) 올랐습니다", ["12,500(자료에서는 줄어든 값)", "62.5(자료에서는 줄어든 값)"]),
    ],
)
def test_direction_opposite_to_the_data_is_reported_as_written(text, wrong):
    assert wrong_directions(text, SIGNS) == wrong


def test_sentences_the_real_model_wrote_pass_and_their_opposites_do_not():
    # #366: claude-haiku-5-5 가 쓴 문장 그대로다 (매출은 늘고 주문은 줄어든 주). 규칙을 고쳐도 이 문장들이 걸리면 안 된다
    signs = {Decimal(n): 1 for n in ("124000", "7.8", "717", "15.9")} | {Decimal(n): -1 for n in ("25", "7.0", "11.7")}
    written = [
        "매출이 1,599,500원에서 1,723,500원으로 124,000원(7.8%) 늘었습니다.",
        "객단가는 4,506원에서 5,223원으로 717원(15.9%) 늘었습니다.",
        "주문 수는 355에서 330으로 7.0% 줄었습니다.",
        "주문 수가 25 줄었습니다(7.0%).",
        "주문 수는 줄었지만 객단가가 함께 올라 매출이 늘어난 흐름이 보입니다.",
        "원가율이 31.0%에서 42.0%로 올랐고 이익률은 13.7%에서 2.0%로 11.7%p 줄었습니다.",
        "객단가가 717원(15.9%) 늘었으니 신메뉴를 함께 검토해 볼 수 있습니다.",       # "늘었으니" 는 목록에 없는 꼴이라 보지 않는다
    ]

    assert [wrong_directions(text, signs) for text in written] == [[]] * len(written)
    assert wrong_directions("매출이 1,599,500원에서 1,723,500원으로 124,000원(7.8%) 줄었습니다.", signs) == [
        "124,000(자료에서는 늘어난 값)", "7.8(자료에서는 늘어난 값)",
    ]


def test_value_that_went_up_cannot_be_written_as_going_down():
    signs = change_signs({**CONTEXT, "sales": {"salesChange": {"orderCount": {"amount": 3, "rate": 8.3}}}})

    assert signs == {Decimal("3"): 1, Decimal("8.3"): 1}
    assert wrong_directions("주문이 3건, 8.3% 줄었습니다", signs) == ["8.3(자료에서는 늘어난 값)"]     # 3 뒤에는 숫자가 먼저 온다
    assert wrong_directions("주문이 8.3% 늘었습니다", signs) == []


def test_other_numbers_under_a_change_field_are_not_changes():
    # Change 안에 증감이 아닌 숫자(일수 등)가 생겨도 증감으로 보지 않는다. 증감 값과 같은 숫자면 그 값도 방향을 모른다
    change = {"amount": 3, "rate": 8.3, "compareDays": 7}

    assert change_signs({**CONTEXT, "sales": {"salesChange": {"orderCount": change}}}) == {Decimal("3"): 1, Decimal("8.3"): 1}
    assert Decimal("3") not in change_signs({**CONTEXT, "sales": {"salesChange": {"orderCount": {**change, "compareDays": 3}}}})


def test_contract_example_has_only_the_change_fields_the_direction_check_knows():
    # 이름이 Change · RatePoint 로 끝나는 칸이 늘거나 안쪽 모양이 바뀌면 여기서 걸린다. 그때는 증감 방향 검사(_numbers)를 같이 고친다.
    # 다른 이름으로 더한 증감 칸은 여기서도 모른다 (계약 README 에 이름 규칙을 적어 두었다).
    # 예시 파일의 칸 이름이 Spring 응답 타입과 같은지는 Java 계약 테스트(SalesAnalysisContractTest)가 확인한다
    changes = [
        "salesChange.salesAmount", "salesChange.orderCount", "salesChange.averageOrderValue",
        "weekdays.averageSalesChange", "weekdays.averageOrdersChange",
        "profitChange.expectedProfit", "profitChange.materialCost", "profitChange.operatingCost",
    ]

    assert change_fields(CONTEXT["sales"]) == {
        *(f"{change}.{value}" for change in changes for value in ("amount", "rate")),
        "profitChange.costRatePoint", "profitChange.profitRatePoint",
    }


def test_number_in_a_pending_suggestion_has_no_known_direction():
    # 증감 값과 같은 숫자가 제안 제목에 있으면 그 숫자는 할인율일 수도 있다
    quoted = {**CONTEXT, "pendingSuggestions": [{**CONTEXT["pendingSuggestions"][0], "title": "라떼 25% 할인"}]}

    assert Decimal("25") not in change_signs(quoted)


# ---------- 출력 전체 ----------


def test_opposite_direction_is_reported_with_where_it_is():
    bad = draft(causes=[cause("매출이 25% 줄었습니다"), cause("객단가가 62.5% 올랐습니다")])

    assert draft_problems(bad, CONTEXT) == ["원인 2: 증감 방향이 자료와 반대인 숫자 62.5(자료에서는 줄어든 값)"]


def test_direction_word_in_the_next_field_is_not_attached_to_the_number():
    # observed 가 숫자로 끝나고 basis 가 방향 낱말로 시작해도 한 문장으로 읽지 않는다
    split = draft(causes=[cause("객단가 변화율은 62.5%", "올랐습니다만 주문 수와 함께 봐야 합니다")])

    assert draft_problems(split, CONTEXT) == []


def test_month_and_day_in_different_fields_are_not_read_as_one_date():
    # 10월 · 2일(일수)은 각각 맥락에 있다. 칸이 달라서 "10월 2일"(맥락에 없는 날짜)로 읽지 않는다
    split = draft(causes=[cause("매출이 높았던 달은 10월", "2일 치 판매 자료 기준")])

    assert draft_problems(split, CONTEXT) == []


def test_clean_draft_has_no_problems():
    good = draft(
        causes=[cause("매출이 25% 줄었습니다", "10월 26일 ~ 27일 매출 20,000원 대비")],
        actions=[action(), action("REVIEW", None, "11월 비용 입력 확인")],
    )

    assert draft_problems(good, CONTEXT) == []


def test_unknown_numbers_are_reported_with_where_they_are():
    bad = draft(
        causes=[cause("매출이 25% 줄었습니다"), cause("객단가가 63% 줄었습니다", "지난달 대비 12% 차이")],
        actions=[action(title="쿠폰으로 매출 30% 회복")],
    )

    assert draft_problems(bad, CONTEXT) == [
        "원인 2: 받은 자료에 없는 숫자 63, 12",           # observed · basis 를 함께 본다
        "운영 제안 1: 받은 자료에 없는 숫자 30",
    ]


def test_suggestion_must_be_in_the_pending_list():
    problems = draft_problems(draft(actions=[action(), action(suggestion_id=999)]), CONTEXT)

    assert problems == ["운영 제안 2: 검토 대기 제안 목록에 없는 suggestionId 999"]


def test_suggestion_must_be_of_the_same_type():
    # 123번은 쿠폰 제안이다. 메뉴 제안으로 가리키면 Spring 이 400 으로 거절한다
    problems = draft_problems(draft(actions=[action("MENU", 123)]), CONTEXT)

    assert problems == ["운영 제안 1: suggestionId 123 는 COUPON 제안이라 type MENU 과 맞지 않음"]


def test_action_without_suggestion_is_fine_even_when_nothing_is_pending():
    context = {**CONTEXT, "pendingSuggestions": []}

    assert draft_problems(draft(actions=[action("PURCHASE", None)]), context) == []
    assert draft_problems(draft(actions=[action()]), context) == ["운영 제안 1: 검토 대기 제안 목록에 없는 suggestionId 123"]



# ---------- 분석 분류 (#304) ----------


@pytest.mark.parametrize(
    ("type_", "wrong", "expected"),
    [("PURCHASE", "SALES_TREND", "PURCHASE_INVENTORY"), ("COUPON", "COST_LABOR", "PROMOTION"), ("MENU", "PROMOTION", "SALES_TREND")],
)
def test_action_category_must_match_its_type(type_, wrong, expected):
    # 제안이 없는(suggestionId null) 운영 제안도 본다. 회원이 분류를 끄면 엉뚱한 분류의 제안이 남거나 사라진다
    problems = draft_problems(draft(actions=[action(type_, None, category=wrong)]), CONTEXT)

    assert problems == [f"운영 제안 1: type {type_} 의 category 는 {expected} 여야 함 (지금 {wrong})"]


@pytest.mark.parametrize("category", ["SALES_TREND", "COST_LABOR", "PROMOTION", "PURCHASE_INVENTORY"])
def test_review_category_is_chosen_by_the_model(category):
    # REVIEW 는 확인할 자료에 따라 다르다 (판매 기록 → 매출 추이, 비용 입력 → 비용 · 인건비)
    assert draft_problems(draft(actions=[action("REVIEW", None, "11월 비용 입력 확인", category)]), CONTEXT) == []


def test_cause_category_is_not_checked():
    # 원인 설명은 내용에 따라 고른다. 문장의 뜻은 코드로 보지 않는다 (프롬프트 규칙)
    assert draft_problems(draft(causes=[{**cause("매출이 25% 줄었습니다"), "category": "PROMOTION"}]), CONTEXT) == []
