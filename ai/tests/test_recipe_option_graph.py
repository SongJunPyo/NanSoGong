"""옵션 메뉴 레시피 초안 흐름 테스트 (#220, 가짜 Spring · 가짜 LLM).

옵션 모드 = 시작 값에 base_menu_name 이 있다. 초안은 기본 레시피 대비 증감량(음수 허용)이고,
맥락 · 검증 응답은 contracts/recipe-draft/option.*.json 예시를 쓴다.
"""

import json
from decimal import Decimal
from pathlib import Path

import pytest

from app.graphs.recipe import (
    NOT_IN_BASE_RECIPE,
    OPTION_REASON_MESSAGES,
    REASON_MESSAGES,
    LlmDraftWriter,
    RecipeOutcome,
    build_prompt,
    build_recipe_graph,
)
from app.jobs.handlers import JobStart, RecipeDraftHandler
from app.models.job import JobErrorCode
from app.models.recipe import (
    OptionDraft,
    OptionLineDraft,
    RecipeContext,
    RecipeDraft,
    RecipeLineCheck,
    RecipeReason,
    RecipeValidation,
)
from tests.fakes import BAD_DRAFT, FakeSpring, FakeWriter

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "recipe-draft"


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


OPTION_CONTEXT = RecipeContext.model_validate(load("option.context.response.json"))
OPTION_DRAFT = OptionDraft.model_validate(load("option.validate.request.json"))           # 우유 -200, 오트밀크 +200
OPTION_VALID = RecipeValidation.model_validate(load("option.validate.valid.response.json"))
START = {"job_id": 7, "workflow_key": "recipe-draft:menu:11", "menu_name": "오트밀크 변경", "base_menu_name": "카페라떼"}


def run(spring: FakeSpring, writer: FakeWriter) -> dict:
    return build_recipe_graph(spring, writer).invoke(dict(START))


def test_option_draft_keeps_negative_quantity_through_validation_and_save():
    spring = FakeSpring([OPTION_VALID], context=OPTION_CONTEXT)
    writer = FakeWriter([OPTION_DRAFT.model_copy(update={"menu_name": "다른 이름"})])

    result = run(spring, writer)

    assert result["outcome"] == RecipeOutcome.SAVED
    assert writer.options == [True]                                    # 옵션 프롬프트 · 증감량 모양으로 부른다
    assert spring.validated[0].lines[0].quantity == Decimal("-200")    # 빼는 양을 그대로 검증에 보낸다
    saved = spring.saved[0]
    assert saved.title == "오트밀크 변경 레시피 초안"                    # 이름은 요청한 옵션 이름으로 고정
    assert [line["quantity"] for line in saved.payload["lines"]] == ["-200", "200"]
    assert saved.evidence == OPTION_VALID.model_dump(mode="json")      # 근거는 기본 메뉴 초안처럼 검증 결과뿐


def test_option_without_base_menu_in_context_ends_without_llm():
    spring = FakeSpring([], context=OPTION_CONTEXT.model_copy(update={"base_menu": None}))
    writer = FakeWriter([])

    result = run(spring, writer)

    # 기본 레시피 없이는 빼는 줄을 만들 수 없다. 품목 부족(INSUFFICIENT_DATA)과 화면 안내가 달라 코드를 나눈다
    assert result["outcome"] == RecipeOutcome.BASE_MENU_NOT_FOUND
    assert writer.feedbacks == [] and spring.validated == [] and spring.saved == []
    job_result = RecipeDraftHandler(spring, writer).result(result)
    assert job_result.error_code == JobErrorCode.BASE_MENU_NOT_FOUND


def test_failed_validation_with_only_whole_draft_reasons_goes_to_revision():
    # 줄 없이 초안 전체 사유만 온 실패 결과는 빼는 줄 검사 없이 수정으로 간다 (기본 메뉴 초안과 같다)
    whole_only = RecipeValidation(valid=False, lines=[], reasons=["TOO_MANY_LINES"])
    spring = FakeSpring([whole_only, OPTION_VALID], context=OPTION_CONTEXT)
    writer = FakeWriter([OPTION_DRAFT, OPTION_DRAFT])

    result = run(spring, writer)

    assert result["outcome"] == RecipeOutcome.SAVED
    assert writer.feedbacks[1] == whole_only


def test_passed_validation_with_different_line_count_stops_instead_of_saving_unchecked():
    # 통과했는데 줄 수가 다르면 어느 줄이 빼는 줄인지 맞출 수 없다. 기본 레시피에 없는 품목을 빼는 초안이 검사 없이 저장되지 않게 멈춘다
    short = OPTION_VALID.model_copy(update={"lines": OPTION_VALID.lines[:1]})
    spring = FakeSpring([short], context=OPTION_CONTEXT)
    writer = FakeWriter([OPTION_DRAFT])

    with pytest.raises(ValueError):
        run(spring, writer)
    assert spring.saved == []


def test_removing_an_item_not_in_base_recipe_is_sent_back():
    # 딸기퓨레(3)는 매장 품목이라 Spring 은 통과시키지만, 카페라떼 기본 레시피에는 없어 뺄 수 없다
    wrong = OPTION_DRAFT.model_copy(
        update={"lines": [OptionLineDraft(item_id=3, item_name="딸기퓨레", quantity=Decimal("-10"), unit="ML")]}
    )
    passed = RecipeValidation(valid=True, lines=[RecipeLineCheck(ok=True, item_id=3, normalized_qty=Decimal("-10"))])
    spring = FakeSpring([passed, OPTION_VALID], context=OPTION_CONTEXT)
    writer = FakeWriter([wrong, OPTION_DRAFT])

    result = run(spring, writer)

    assert result["outcome"] == RecipeOutcome.SAVED
    sent_back = writer.feedbacks[1]
    assert sent_back.valid is False and sent_back.lines[0].reason == NOT_IN_BASE_RECIPE
    assert type(writer.previouses[1]) is OptionDraft                  # 수정 때도 증감량 초안으로 보여 준다


def test_removing_an_order_type_only_base_item_is_sent_back():
    # 테이크아웃컵(4)은 기본 레시피에 있지만 포장 · 배달 전용이다. 옵션 줄은 모든 주문에 적용돼 매장 식사가 음수가 된다
    cup = OPTION_DRAFT.model_copy(
        update={"lines": [OptionLineDraft(item_id=4, item_name="테이크아웃컵", quantity=Decimal("-1"), unit="EA")]}
    )
    passed = RecipeValidation(valid=True, lines=[RecipeLineCheck(ok=True, item_id=4)])
    spring = FakeSpring([passed, OPTION_VALID], context=OPTION_CONTEXT)
    writer = FakeWriter([cup, OPTION_DRAFT])

    run(spring, writer)

    assert writer.feedbacks[1].lines[0].reason == NOT_IN_BASE_RECIPE


def test_adding_a_new_item_or_removing_a_base_item_is_not_sent_back():
    spring = FakeSpring([OPTION_VALID], context=OPTION_CONTEXT)       # 우유(기본 레시피) -200, 오트밀크(새 재료) +200
    writer = FakeWriter([OPTION_DRAFT])

    run(spring, writer)

    assert len(writer.feedbacks) == 1                                  # 수정 없이 저장


def test_option_feedback_uses_option_sentences():
    checks = RecipeValidation(
        valid=False,
        lines=[
            RecipeLineCheck(ok=False, reason=RecipeReason.OVER_DEDUCTED, item_id=2),
            RecipeLineCheck(ok=False, reason=RecipeReason.INVALID_QTY, item_id=1),
        ],
    )

    prompt = build_prompt("오트밀크 변경", OPTION_CONTEXT, previous=OPTION_DRAFT, validation=checks, option=True)

    assert f"우유: {REASON_MESSAGES[RecipeReason.OVER_DEDUCTED]}" in prompt
    assert f"오트밀크: {OPTION_REASON_MESSAGES[RecipeReason.INVALID_QTY]}" in prompt   # 0 이라는 뜻. "0 보다 큰 값"으로 고치게 하지 않는다
    assert "0 보다 큰 값" not in prompt
    # 빼는 줄은 itemId 를 비워도 새 재료가 되지 않는다. "itemId 를 비우세요"만 따르면 같은 실패가 반복된다
    missing = RecipeValidation(valid=False, lines=[RecipeLineCheck(ok=False, reason=RecipeReason.ITEM_NOT_FOUND), checks.lines[1]])
    missing_prompt = build_prompt("오트밀크 변경", OPTION_CONTEXT, previous=OPTION_DRAFT, validation=missing, option=True)
    assert f"우유: {OPTION_REASON_MESSAGES[RecipeReason.ITEM_NOT_FOUND]}" in missing_prompt
    assert REASON_MESSAGES[RecipeReason.ITEM_NOT_FOUND] not in missing_prompt
    whole = checks.model_copy(update={"lines": [], "reasons": [RecipeReason.INVALID_QTY]})   # 초안 전체 사유로 와도 같다
    assert "0 보다 큰 값" not in build_prompt("오트밀크 변경", OPTION_CONTEXT, previous=OPTION_DRAFT, validation=whole, option=True)
    base = build_prompt("딸기라떼", OPTION_CONTEXT, previous=BAD_DRAFT, validation=checks)
    assert REASON_MESSAGES[RecipeReason.INVALID_QTY] in base           # 기본 메뉴 초안 문장은 그대로


def test_option_prompt_shows_base_recipe_and_items_without_costs():
    prompt = build_prompt("오트밀크 변경", OPTION_CONTEXT, option=True)

    assert '"카페라떼" 메뉴에 옵션 "오트밀크 변경"' in prompt
    assert "2 | 우유 | 200 ML | 모든 주문\n" in prompt
    assert "4 | 테이크아웃컵 | 1 EA | 포장 · 배달만\n" in prompt     # 주문 유형 전용 줄도 알려 준다
    assert "1 | 원두 | G\n" in prompt                                  # 매장 품목
    assert "MANUAL" not in prompt and "4500" not in prompt             # 단가 · 판매가는 보내지 않는다
    empty = OPTION_CONTEXT.model_copy(update={"base_menu": OPTION_CONTEXT.base_menu.model_copy(update={"recipe": []})})
    assert "(기본 레시피 없음)" in build_prompt("샷 추가", empty, option=True)


class _SchemaChatModel:
    """with_structured_output 에 넘긴 스키마를 그대로 돌려준다 (어느 스키마로 불렀는지 보려고)."""

    def with_structured_output(self, schema, method=None):
        model = _SchemaChatModel()
        model.schema = schema
        return model

    def invoke(self, prompt):
        return self.schema


def test_llm_writer_asks_for_option_shape_only_in_option_mode():
    writer = LlmDraftWriter(_SchemaChatModel())

    assert writer.write("오트밀크 변경", OPTION_CONTEXT, option=True) is OptionDraft
    assert writer.write("딸기라떼", OPTION_CONTEXT) is RecipeDraft


def test_handler_starts_option_mode_only_with_base_menu_name():
    handler = RecipeDraftHandler(FakeSpring([]), FakeWriter([]))

    option = handler.initial_state(JobStart(7, "recipe-draft:menu:11", load("option.job.input.json")))
    plain = handler.initial_state(JobStart(1, "recipe-draft:menu:10", {"menuName": "카페라떼"}))

    assert option["base_menu_name"] == "카페라떼"
    assert plain["base_menu_name"] is None
