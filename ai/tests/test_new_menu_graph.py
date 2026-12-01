"""신메뉴 추천 모드 흐름 테스트 (#42, 가짜 Spring · 가짜 LLM).

신메뉴 모드 = 시작 값에 menu_name 이 없다. 검증 · 수정 · 저장은 레시피 초안 그래프를 그대로 쓴다.
"""

from datetime import date, datetime, timedelta
from decimal import Decimal

import pytest
from pydantic import ValidationError

from app.graphs import recipe as recipe_graph
from app.graphs.recipe import (
    MAX_NEW_ITEMS,
    MENU_NAME_TAKEN,
    NO_STORE_ITEM,
    TOO_MANY_NEW_ITEMS,
    RecipeOutcome,
    _plain,
    build_prompt,
    build_recipe_graph,
    new_menu_problems,
)
from app.models.new_menu import MenuSuggestContext
from app.models.recipe import (
    ContextItem,
    NewMenuJobInput,
    RecipeContext,
    RecipeLineCheck,
    RecipeLineDraft,
    RecipeValidation,
)
from tests.fakes import CONTEXT, GOOD_DRAFT, VALID, FakeSpring, FakeWriter

START_INPUT = {"job_id": 7, "workflow_key": "NEW_MENU:7", "focus": "여름에 팔 시원한 음료"}

# 품목 3개 = 추천에 필요한 최소 개수 (CONTEXT 는 2개라 부족)
ENOUGH_CONTEXT = CONTEXT.model_copy(
    update={"items": [*CONTEXT.items, ContextItem(item_id=3, name="얼음", unit="G")]}
)


def run(spring: FakeSpring, writer: FakeWriter) -> dict:
    return build_recipe_graph(spring, writer).invoke(dict(START_INPUT))


def new_items_draft(count: int, store_items: int = 1):
    """매장 품목 store_items 줄 + 매장에 없는 새 재료 count 줄짜리 초안과, 그 초안의 통과 검증 결과."""
    lines = [RecipeLineDraft(item_id=i + 1, item_name=f"품목{i + 1}", quantity=Decimal("40"), unit="G") for i in range(store_items)]
    lines += [RecipeLineDraft(item_name=f"새재료{i}", quantity=Decimal("10"), unit="G") for i in range(count)]
    checks = [RecipeLineCheck(ok=True, item_id=i + 1) for i in range(store_items)]
    checks += [RecipeLineCheck(ok=True, reason="NEW_ITEM") for _ in range(count)]
    draft = GOOD_DRAFT.model_copy(update={"menu_name": "망고스무디", "lines": lines})
    return draft, RecipeValidation(valid=True, lines=checks)


def test_new_menu_candidate_is_saved_with_name_from_llm():
    spring = FakeSpring([VALID], context=ENOUGH_CONTEXT)

    result = run(spring, FakeWriter([GOOD_DRAFT]))

    assert result["outcome"] == RecipeOutcome.SAVED
    saved = spring.saved[0]
    assert saved.suggestion_type == "MENU"
    assert saved.title == "신메뉴 추천: 딸기라떼"             # 이름은 LLM 이 정한다
    assert saved.payload["menuName"] == "딸기라떼"


def test_new_menu_reads_its_own_context_and_keeps_sales_in_state():
    # #132: 신메뉴는 menu-suggest-context 를 읽고, 판매 분석 · 부족한 자료 코드를 상태에 남긴다 (뒤 단계의 프롬프트 · 근거용)
    context = MenuSuggestContext.model_validate(
        {**ENOUGH_CONTEXT.model_dump(), "sales": None, "dataGaps": ["SALES_NOT_RECEIVED"]}
    )
    spring = FakeSpring([VALID], context=context)

    result = run(spring, FakeWriter([GOOD_DRAFT]))

    assert spring.context_calls == ["menu-suggest-context"]
    assert result["context"]["sales"] is None
    assert result["context"]["dataGaps"] == ["SALES_NOT_RECEIVED"]


def test_not_enough_items_ends_without_llm_or_save():
    spring = FakeSpring([], context=CONTEXT)                 # 품목 2개
    writer = FakeWriter([])

    result = run(spring, writer)

    assert result["outcome"] == RecipeOutcome.INSUFFICIENT_DATA
    assert writer.feedbacks == []                            # LLM 을 부르지 않음 (비용)
    assert spring.validated == [] and spring.saved == []


def test_existing_menu_name_is_sent_back_and_renamed():
    taken = GOOD_DRAFT.model_copy(update={"menu_name": "카페 라떼"})   # 기존 "카페라떼" 와 띄어쓰기만 다름
    assert _plain("Iced Latte") == _plain("iced latte")      # 영문 대소문자도 같은 이름으로 본다
    spring = FakeSpring([VALID, VALID], context=ENOUGH_CONTEXT)
    writer = FakeWriter([taken, GOOD_DRAFT])

    result = run(spring, writer)

    assert result["outcome"] == RecipeOutcome.SAVED
    assert MENU_NAME_TAKEN in writer.feedbacks[1].reasons    # 수정 요청에 이름 중복이 들어감
    assert spring.saved[0].payload["menuName"] == "딸기라떼"  # 수정 때 이름을 바꿀 수 있다


def test_too_many_new_items_is_sent_back():
    too_many, too_many_check = new_items_draft(MAX_NEW_ITEMS + 1)
    allowed, allowed_check = new_items_draft(MAX_NEW_ITEMS)
    spring = FakeSpring([too_many_check, allowed_check], context=ENOUGH_CONTEXT)
    writer = FakeWriter([too_many, allowed])

    result = run(spring, writer)

    assert result["outcome"] == RecipeOutcome.SAVED
    assert writer.feedbacks[1].reasons == [TOO_MANY_NEW_ITEMS]
    assert len(spring.saved[0].payload["lines"]) == 1 + MAX_NEW_ITEMS      # 매장 품목 1 + 새 재료 2


def test_draft_with_only_new_items_is_sent_back():
    # #132: 매장 재료를 하나도 쓰지 않고 새 재료로만 만든 후보는 저장하지 않고 고치게 한다
    only_new, only_new_check = new_items_draft(MAX_NEW_ITEMS, store_items=0)
    spring = FakeSpring([only_new_check, VALID], context=ENOUGH_CONTEXT)
    writer = FakeWriter([only_new, GOOD_DRAFT])

    result = run(spring, writer)

    assert result["outcome"] == RecipeOutcome.SAVED
    assert writer.feedbacks[1].reasons == [NO_STORE_ITEM]
    assert spring.saved[0].payload["menuName"] == "딸기라떼"


def test_failed_store_item_line_is_not_reported_as_no_store_item():
    # 매장 품목을 썼지만 단위가 틀린 경우: 그 줄의 사유(UNIT_MISMATCH)로만 고치게 하고, "매장 품목 안 씀"은 붙이지 않는다
    draft, _ = new_items_draft(1)
    checks = RecipeValidation(
        valid=False,
        lines=[RecipeLineCheck(ok=False, reason="UNIT_MISMATCH", item_id=1, unit="ML"), RecipeLineCheck(ok=True, reason="NEW_ITEM")],
    )

    assert NO_STORE_ITEM not in new_menu_problems(draft, checks, ENOUGH_CONTEXT)


class _TickingClock(datetime):
    """now() 를 부를 때마다 하루씩 넘어가는 시계. 날짜를 다시 계산하면 테스트가 잡도록."""

    calls = 0

    @classmethod
    def now(cls, tz=None):
        cls.calls += 1
        return datetime(2026, 11, 30, 23, 59, tzinfo=tz) + timedelta(days=cls.calls - 1)


def test_base_date_is_fixed_once_and_recorded_with_focus(monkeypatch):
    monkeypatch.setattr(recipe_graph, "datetime", _TickingClock)
    _TickingClock.calls = 0
    spring = FakeSpring([VALID, VALID], context=ENOUGH_CONTEXT)
    taken = GOOD_DRAFT.model_copy(update={"menu_name": "카페라떼"})     # 첫 초안은 이름 중복 → 수정 단계로
    writer = FakeWriter([taken, GOOD_DRAFT])

    run(spring, writer)

    assert writer.todays == [date(2026, 11, 30)] * 2                  # 시계가 넘어가도 수정 단계는 첫 날짜를 쓴다
    context = spring.saved[0].generation_context                      # 기록용 (화면에는 주지 않는 칸)
    assert context["baseDate"] == "2026-11-30"
    assert context["focus"] == "여름에 팔 시원한 음료"


def test_recipe_mode_keeps_requested_name_even_if_menu_exists():
    """레시피 초안 모드는 기존 메뉴의 레시피를 만들 수 있다. 이름 중복 검사를 하지 않는다."""
    spring = FakeSpring([VALID])
    existing = GOOD_DRAFT.model_copy(update={"menu_name": "카페라떼"})

    result = build_recipe_graph(spring, FakeWriter([existing])).invoke(
        {"job_id": 1, "workflow_key": "MENU:1", "menu_name": "카페라떼"}
    )

    assert result["outcome"] == RecipeOutcome.SAVED
    assert spring.saved[0].title == "카페라떼 레시피 초안"
    assert spring.saved[0].generation_context["baseDate"] is None     # 기준 날짜는 신메뉴 모드에서만


def test_job_input_focus_is_optional_and_up_to_100_chars():
    # Spring 계약(#133): focus 는 선택, 100자까지
    assert NewMenuJobInput.model_validate({}).focus is None
    assert NewMenuJobInput.model_validate({"focus": "가" * 100}).focus == "가" * 100
    assert NewMenuJobInput.model_validate({"focus": "  겨울 음료 "}).focus == "겨울 음료"   # 앞뒤 공백 제거
    assert NewMenuJobInput.model_validate({"focus": "   "}).focus == ""                   # 공백뿐 → 프롬프트에 "(없음)"
    with pytest.raises(ValidationError):
        NewMenuJobInput.model_validate({"focus": "가" * 101})


def test_new_menu_prompt_has_focus_and_limits_without_costs():
    prompt = build_prompt(None, ENOUGH_CONTEXT, focus="여름에 팔 시원한 음료", today=date(2026, 11, 30))

    assert "2026-11-30 (11월)" in prompt                     # 계절에 맞게 추천할 기준 날짜
    assert "여름에 팔 시원한 음료" in prompt
    assert f"{MAX_NEW_ITEMS}개까지" in prompt
    assert "3 | 얼음 | G" in prompt
    assert "- 카페라떼" in prompt
    assert "12.5" not in prompt                              # 단가는 LLM 에 보내지 않는다
