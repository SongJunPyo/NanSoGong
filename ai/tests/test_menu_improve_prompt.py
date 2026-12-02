"""메뉴 개선 추천: LLM 에 보내는 글 · LLM 호출 (#137). 실제 모델은 부르지 않는다."""

import json
from pathlib import Path

import pytest
from langchain_core.exceptions import ModelRefusalError, OutputParserException

from app.graphs.menu_improve import ImproveGenerationError, LlmImproveWriter, build_prompt
from app.models.menu_improve import MenuImproveContext, MenuImproveDraft

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "menu-improve"
EXAMPLE = json.loads((CONTRACTS / "context.response.json").read_text(encoding="utf-8"))
CONTEXT = MenuImproveContext.model_validate(EXAMPLE)
DRAFT = MenuImproveDraft(direction="우유 단가가 올랐어요. 구매 조건을 확인해 보세요.", suggested_name=None)


def context_with(target=None, lines=None, **fields) -> MenuImproveContext:
    """계약 예시에서 일부 칸만 바꾼 맥락."""
    body = {**EXAMPLE, **fields, "target": {**EXAMPLE["target"], **(target or {})}}
    if lines is not None:
        body["lines"] = lines
    return MenuImproveContext.model_validate(body)


# ---------- LLM 에 보내는 글 ----------


def test_prompt_shows_server_numbers_as_received():
    prompt = build_prompt(CONTEXT)

    assert "2026-12-01 (비교 시점: 2026-11-03)" in prompt
    assert "- 이름: 카페라떼" in prompt and "- 분류: 커피" in prompt and "우유 든 음료" in prompt
    assert "지금 원가: 1,370원 (원가율 34.3%)" in prompt
    assert "목표 원가율: 30%\n" in prompt                      # 매장이 정한 값이라 기본값 표시 없음
    assert "지금 1개당 이익: 2,630원" in prompt
    assert "비교 시점 원가: 1,050원" in prompt and "비교 시점 1개당 이익: 2,950원" in prompt
    assert "1개당 이익 증감률: -10.8%" in prompt
    assert "- 지금 원가율이 목표 원가율보다 높음" in prompt
    assert "- 1개당 이익이 비교 시점보다 10% 이상 줄어듦" in prompt


def test_prompt_does_not_assume_unit_costs_went_up():
    # 단가가 그대로인데 기본 목표 원가율에만 걸린 메뉴도 있다 (로컬 확인: 데모 치즈케이크)
    same_cost = context_with(
        target={"previousCost": 2500, "cost": 2500, "profitChangeRate": 0.0, "reasons": ["COST_RATE_OVER_TARGET"]},
        lines=[{"itemId": 76, "itemName": "치즈케이크", "unit": "EA", "quantity": 1, "unitCost": 2500, "previousUnitCost": 2500}],
    )

    prompt = build_prompt(same_cost)

    assert "재료 단가 변화로 원가" not in prompt
    assert "원가율이 목표를 넘었거나 1개당 이익이 줄어 개선 후보가 됐습니다" in prompt
    assert "치즈케이크 | 1개 | 1개당 2,500원 → 1개당 2,500원 (같음)" in prompt


def test_prompt_lists_unit_cost_change_per_ingredient():
    prompt = build_prompt(CONTEXT)

    assert "원두 | 18g | 1g당 25원 → 1g당 25원 (같음)" in prompt
    assert "우유 | 200ml | 1ml당 2.5원 → 1ml당 4원 (오름)" in prompt
    assert "컵 | 1개 | 1개당 100원 → 1개당 120원 (오름)" in prompt


def test_prompt_lists_existing_names_once():
    prompt = build_prompt(context_with(menuNames=["카페라떼", "아메리카노", "카페라떼"]))

    assert "이미 있는 메뉴 이름\n카페라떼, 아메리카노\n" in prompt


def test_price_amount_is_never_sent():
    # 판매가 4,000원 · 비교 시점 3,800원 모두 글에 없다. 바뀌었다는 사실만 알린다
    prompt = build_prompt(context_with(target={"price": 4000, "previousPrice": 3800}))

    assert "4,000" not in prompt and "4000" not in prompt
    assert "3,800" not in prompt and "3800" not in prompt
    assert "- 판매가: 비교 시점 뒤에 바뀜" in prompt


def test_same_price_is_not_mentioned():
    assert "판매가: 비교 시점 뒤에 바뀜" not in build_prompt(CONTEXT)


def test_unknown_values_are_written_as_unknown_not_zero():
    context = context_with(
        target={
            "category": None, "costGroup": None, "targetCostRateDefault": True,
            "previousPrice": None, "previousCost": None, "previousGrossProfit": None, "profitChangeRate": None,
            "reasons": [],
        },
        lines=[{"itemId": 2, "itemName": "우유", "unit": "ML", "quantity": 200, "unitCost": 4, "previousUnitCost": None}],
        menuNames=[],
    )

    prompt = build_prompt(context)

    assert "- 분류: 분류 없음" in prompt and "그룹 없음 (매장 기본 목표 원가율)" in prompt
    assert "목표 원가율: 30% (매장이 정하지 않아 기본값)" in prompt
    assert "비교 시점 원가: 비교 자료 없음" in prompt
    assert "비교 시점 1개당 이익: 비교 자료 없음" in prompt
    assert "1개당 이익 증감률: 비교 자료 없음" in prompt
    assert "개선 후보인 이유\n(없음)" in prompt
    assert "우유 | 200ml | 모름 → 1ml당 4원\n" in prompt             # 한쪽을 모르면 오름 · 내림을 적지 않는다
    assert "이미 있는 메뉴 이름\n(없음)" in prompt


def test_profit_change_rate_missing_with_loss_in_past():
    # 비교 시점 이익이 0 이하면 Spring 이 증감률을 비운다 (비교 자료는 있다)
    prompt = build_prompt(context_with(target={"previousGrossProfit": -100, "profitChangeRate": None}))

    assert "1개당 이익 증감률: 계산할 수 없음 (비교 시점 이익이 0원 이하)" in prompt


def test_unknown_reason_code_is_left_out():
    prompt = build_prompt(context_with(target={"reasons": ["SOMETHING_NEW", "PROFIT_DROPPED"]}))

    assert "SOMETHING_NEW" not in prompt
    assert "- 1개당 이익이 비교 시점보다 10% 이상 줄어듦" in prompt


def test_rename_feedback_only_when_a_name_was_rejected():
    assert "쓸 수 없습니다" not in build_prompt(CONTEXT)

    prompt = build_prompt(CONTEXT, rejected_name="아메리카노")

    assert '새 이름 "아메리카노" → 지금 이름이나 이미 있는 메뉴 이름과 같아서 쓸 수 없습니다' in prompt


# ---------- LLM 호출 ----------


class _FakeChatModel:
    """LlmImproveWriter 가 쓰는 with_structured_output(...).invoke(...) 만 흉내 낸다."""

    def __init__(self, result):
        self._result = result
        self.prompts: list[str] = []

    def with_structured_output(self, schema, method=None):
        self.schema, self.method = schema, method
        return self

    def invoke(self, prompt):
        self.prompts.append(prompt)
        if isinstance(self._result, Exception):
            raise self._result
        return self._result


class _CutOffError(Exception):
    """회사 SDK 가 따로 던지는 형식 실패 오류 (예: OpenAI 출력 잘림) 대신."""


def test_llm_writer_returns_draft_with_json_schema():
    model = _FakeChatModel(DRAFT)

    assert LlmImproveWriter(model).write(CONTEXT, rejected_name="아메리카노") == DRAFT
    assert (model.schema, model.method) == (MenuImproveDraft, "json_schema")
    assert '"아메리카노"' in model.prompts[0]                  # 다시 쓸 때 겹친 이름을 알려 준다


@pytest.mark.parametrize(
    "result",
    [OutputParserException("깨진 JSON"), None, ValueError("parsed 없음"), ModelRefusalError("거절")],
)
def test_llm_writer_turns_bad_output_into_generation_error(result):
    with pytest.raises(ImproveGenerationError):
        LlmImproveWriter(_FakeChatModel(result)).write(CONTEXT)


def test_llm_writer_treats_provider_format_errors_as_generation_error():
    writer = LlmImproveWriter(_FakeChatModel(_CutOffError("max_tokens")), format_errors=(_CutOffError,))

    with pytest.raises(ImproveGenerationError):
        writer.write(CONTEXT)


def test_llm_writer_lets_network_errors_through_for_retry():
    with pytest.raises(TimeoutError):
        LlmImproveWriter(_FakeChatModel(TimeoutError("응답 없음"))).write(CONTEXT)
