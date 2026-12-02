"""Spring 과 같은 예시 JSON 으로 메뉴 개선 추천 계약을 확인한다 (#137 · Spring #185).

예시는 저장소 맨 위 contracts/menu-improve/ 에 있고, Java MenuImproveContractTest 도 같은 파일을 읽는다.
- job.input.json          Spring → Python POST /jobs 의 input
- context.response.json   GET .../menu-improve-context 응답
- suggestion.request.json POST .../suggestions 요청 (메뉴 개선의 payload · evidence 모양)
"""

import json
from pathlib import Path

import pytest
from pydantic import ValidationError

from app.graphs.menu_improve import improve_evidence
from app.models.menu_improve import (
    DIRECTION_MAX_LENGTH,
    MenuImproveContext,
    MenuImproveDraft,
    MenuImproveJobInput,
    MenuImproveLine,
    MenuImprovePayload,
    MenuImproveTarget,
)
from app.models.suggestion import SuggestionSave

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "menu-improve"


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


def json_names(model) -> set[str]:
    """모델 칸의 JSON 이름(camelCase) 목록."""
    return {field.alias or name for name, field in model.model_fields.items()}


def test_job_input_has_same_fields_as_python_model():
    example = load("job.input.json")

    assert set(example) == json_names(MenuImproveJobInput)
    assert MenuImproveJobInput.model_validate(example).menu_id == example["menuId"]


@pytest.mark.parametrize("body", [{}, {"menuId": 0}, {"menuId": None}])
def test_job_input_without_menu_is_refused(body):
    with pytest.raises(ValidationError):
        MenuImproveJobInput.model_validate(body)


def test_context_response_has_same_fields_as_python_model():
    # Python 이 모르는 칸 이름은 조용히 버려지므로, 칸 목록이 정확히 같아야 한다 (일부러 안 받는 칸이 없다)
    example = load("context.response.json")

    MenuImproveContext.model_validate(example)

    assert set(example) == json_names(MenuImproveContext)
    assert set(example["target"]) == json_names(MenuImproveTarget)
    for line in example["lines"]:
        assert set(line) == json_names(MenuImproveLine)


def test_context_goes_back_out_unchanged():
    # target · lines 는 근거(evidence)로 받은 그대로 다시 보낸다. 숫자가 문자열로 바뀌거나 칸이 빠지면 안 된다
    example = load("context.response.json")

    sent = MenuImproveContext.model_validate(example).model_dump(mode="json")

    assert sent == example
    assert isinstance(sent["target"]["cost"], float) and isinstance(sent["target"]["price"], int)


def test_context_without_comparison_is_readable():
    # 비교 시점 단가가 없거나 그 뒤에 만든 메뉴: previous* 는 null, 후보 이유가 빈 목록일 수도 있다
    example = load("context.response.json")
    target = {
        **example["target"],
        "previousPrice": None, "previousCost": None, "previousGrossProfit": None, "profitChangeRate": None, "reasons": [],
    }
    lines = [{**line, "previousUnitCost": None} for line in example["lines"]]

    context = MenuImproveContext.model_validate({**example, "target": target, "lines": lines})

    assert context.target.previous_cost is None and context.target.reasons == []
    assert context.model_dump(mode="json")["target"] == target


def test_python_builds_the_same_evidence_as_the_example():
    # evidence = 맥락의 baseDate · comparedDate · target · lines 그대로 (AI 가 만들지 않는다).
    # 맥락을 그래프 상태(실제와 같이 모델을 거친 모양)로 넣으면 예시의 evidence 와 같아야 한다
    evidence = load("suggestion.request.json")["evidence"]
    context = MenuImproveContext.model_validate(load("context.response.json")).model_dump(mode="json")

    assert improve_evidence(context) == evidence


def test_suggestion_payload_has_same_fields_as_python_model():
    example = load("suggestion.request.json")

    payload = MenuImprovePayload.model_validate(example["payload"])

    assert set(example["payload"]) == json_names(MenuImprovePayload)
    assert payload.model_dump(mode="json") == example["payload"]
    # 예시의 칸은 Python 이 모두 보낸다. 예시에 없는 generationContext · langsmithTraceId 는 다른 작업처럼 더 보낸다
    # (status 는 쿠폰 보류에서만 보내므로 여기엔 없다)
    sent = set(SuggestionSave.model_validate(example).model_dump(mode="json"))
    assert sent - set(example) == {"generationContext", "langsmithTraceId"}


def test_llm_output_has_no_menu_id():
    # menuId 는 LLM 이 정하지 않는다. 작업 입력 값을 코드가 넣는다
    assert json_names(MenuImproveDraft) == {"direction", "suggestedName"}


# ---------- LLM 출력 검사 (Spring 400 보다 먼저 형식 오류로 잡는다) ----------


@pytest.mark.parametrize("name", [None, "", "   "])
def test_missing_or_blank_name_means_no_rename(name):
    draft = MenuImproveDraft.model_validate({"direction": "우유 단가가 올랐어요", "suggestedName": name})

    assert draft.suggested_name is None


def test_name_is_trimmed():
    draft = MenuImproveDraft.model_validate({"direction": "우유 단가가 올랐어요", "suggestedName": "  고소한 라떼 "})

    assert draft.suggested_name == "고소한 라떼"


@pytest.mark.parametrize(
    "body",
    [
        {"direction": ""},
        {"direction": "   "},
        {"direction": "가" * (DIRECTION_MAX_LENGTH + 1)},
        {"direction": "우유 단가가 올랐어요", "suggestedName": "가" * 101},
    ],
)
def test_out_of_range_output_is_a_format_error(body):
    with pytest.raises(ValidationError):
        MenuImproveDraft.model_validate(body)


def test_direction_at_the_limit_is_accepted():
    draft = MenuImproveDraft.model_validate({"direction": "가" * DIRECTION_MAX_LENGTH, "suggestedName": "가" * 100})

    assert len(draft.direction) == DIRECTION_MAX_LENGTH
