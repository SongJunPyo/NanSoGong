"""Spring 과 같은 예시 JSON 으로 매출 AI 분석 계약을 확인한다 (#297 · Spring #247).

예시는 저장소 맨 위 contracts/sales-analysis/ 에 있고, Java SalesAnalysisContractTest 도 같은 파일을 읽는다.
- job.input.json         Spring → Python POST /jobs 의 input
- context.response.json  GET .../sales-analysis-context 응답
- result.request.json    POST .../analysis-result 요청
"""

import json
from pathlib import Path

import pytest
from pydantic import ValidationError

from app.models.sales_analysis import (
    MAX_ACTIONS,
    MAX_CAUSES,
    PendingSuggestion,
    SalesAction,
    SalesAnalysisContext,
    SalesAnalysisDraft,
    SalesAnalysisJobInput,
    SalesAnalysisResult,
    SalesCause,
    SalesFigures,
)

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "sales-analysis"

CAUSE = {"observed": "11월 매출이 10월보다 줄었습니다", "basis": "10월 전체 매출 대비", "kind": "OBSERVED", "category": "SALES_TREND"}
ACTION = {"type": "COUPON", "title": "검토 대기 중인 쿠폰 확인", "reason": "평일 매출이 줄었습니다", "suggestionId": 123, "category": "PROMOTION"}


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


def json_names(model) -> set[str]:
    """모델 칸의 JSON 이름(camelCase) 목록."""
    return {field.alias or name for name, field in model.model_fields.items()}


# ---------- 작업 입력 ----------


def test_job_input_has_same_fields_as_python_model():
    example = load("job.input.json")

    job_input = SalesAnalysisJobInput.model_validate(example)

    assert set(example) == json_names(SalesAnalysisJobInput) - {"stage", "actionTypes", "diagnosisJobId"}
    assert job_input.model_dump(mode="json") == {**example, "stage": "COMBINED", "actionTypes": [], "diagnosisJobId": None}


@pytest.mark.parametrize("filename", ["diagnosis-job.input.json", "actions-job.input.json"])
def test_stage_job_contracts_keep_the_selected_topics_and_parent(filename):
    example = load(filename)
    stored = SalesAnalysisJobInput.model_validate(example).model_dump(mode="json")
    assert {key: stored[key] for key in example} == example


def test_job_input_without_compare_period_is_accepted():
    body = {**load("job.input.json"), "compareFrom": None, "compareTo": None}

    assert SalesAnalysisJobInput.model_validate(body).compare_from is None


@pytest.mark.parametrize("scope", ["HOME", None, "sales"])
def test_job_input_of_other_scope_is_refused(scope):
    # 매출 분석 입력 모델은 SALES 만 받는다. HOME 은 HomeAnalysisJobInput 이 받는다 (접수가 scope 로 고른다)
    with pytest.raises(ValidationError):
        SalesAnalysisJobInput.model_validate({**load("job.input.json"), "scope": scope})


# ---------- 맥락 ----------


def test_context_response_has_same_fields_as_python_model():
    # Python 이 모르는 칸 이름은 조용히 버려지므로, 칸 목록이 정확히 같아야 한다
    # (sales 안쪽 묶음의 칸은 여기서 보지 않는다. 받은 그대로 프롬프트에 넣는다)
    example = load("context.response.json")

    SalesAnalysisContext.model_validate(example)

    assert set(example) == json_names(SalesAnalysisContext)
    assert set(example["sales"]) == json_names(SalesFigures)
    for suggestion in example["pendingSuggestions"]:
        assert set(suggestion) == json_names(PendingSuggestion)


def test_context_is_kept_as_received():
    # 숫자가 문자열로 바뀌거나 칸이 빠지면 LLM 에 보여 주는 값 · 숫자 검사가 달라진다
    example = load("context.response.json")

    kept = SalesAnalysisContext.model_validate(example).model_dump(mode="json")

    assert kept == example
    assert kept["sales"]["dataAsOf"] == "2026-11-04T09:10:00+09:00"     # offset 까지 글자 그대로


def test_context_without_compare_period_is_readable():
    example = load("context.response.json")
    sales = {
        **example["sales"],
        "comparePeriod": None, "compareSales": None, "salesChange": None, "compareProfit": None, "profitChange": None,
    }

    context = SalesAnalysisContext.model_validate({"sales": sales, "pendingSuggestions": []})

    assert context.sales.compare_period is None and context.pending_suggestions == []


# ---------- 결과 ----------


def test_result_request_has_same_fields_as_python_model():
    example = load("result.request.json")

    result = SalesAnalysisResult.model_validate(example)

    assert set(example) == json_names(SalesAnalysisResult)
    for cause in example["causes"]:
        assert set(cause) == json_names(SalesCause)
    for action in example["actions"]:
        assert set(action) == json_names(SalesAction)
    assert result.model_dump(mode="json") == example        # Spring 에 보내는 모양


def test_result_without_compare_period_sends_null():
    body = {**load("result.request.json"), "comparePeriod": None}

    assert SalesAnalysisResult.model_validate(body).model_dump(mode="json")["comparePeriod"] is None


def test_llm_writes_only_causes_and_actions():
    # 기준 시각 · 기간 · 부족한 자료는 LLM 이 정하지 않는다. 맥락 · 작업 입력 값을 코드가 넣는다
    assert json_names(SalesAnalysisDraft) == {"causes", "actions"}


# ---------- LLM 출력 검사 (Spring 400 보다 먼저 형식 오류로 잡는다) ----------


def test_output_at_the_limits_is_accepted():
    draft = SalesAnalysisDraft.model_validate({
        "causes": [{**CAUSE, "observed": "가" * 200, "basis": "나" * 200}] * MAX_CAUSES,
        "actions": [{**ACTION, "title": "가" * 100, "reason": "나" * 300}] * MAX_ACTIONS,
    })

    assert len(draft.causes) == MAX_CAUSES and len(draft.actions) == MAX_ACTIONS


def test_empty_lists_are_accepted():
    # 쓸 원인 · 제안이 없으면 빈 목록이다 (Spring 도 받는다)
    assert SalesAnalysisDraft.model_validate({"causes": [], "actions": []}).causes == []


def test_text_is_trimmed():
    assert SalesCause.model_validate({**CAUSE, "observed": "  매출이 줄었습니다 "}).observed == "매출이 줄었습니다"


@pytest.mark.parametrize(
    "body",
    [
        {"causes": [CAUSE] * (MAX_CAUSES + 1), "actions": []},
        {"causes": [], "actions": [ACTION] * (MAX_ACTIONS + 1)},
        {"causes": [{**CAUSE, "observed": "가" * 201}], "actions": []},
        {"causes": [{**CAUSE, "basis": "   "}], "actions": []},
        {"causes": [{**CAUSE, "kind": "CAUSED"}], "actions": []},
        {"causes": [], "actions": [{**ACTION, "title": "가" * 101}]},
        {"causes": [], "actions": [{**ACTION, "reason": "가" * 301}]},
        {"causes": [], "actions": [{**ACTION, "type": "SALES"}]},
        {"causes": [], "actions": [{**ACTION, "type": "REVIEW"}]},     # REVIEW 는 제안을 가리키지 않는다
        {"causes": [{**CAUSE, "category": "WEATHER"}], "actions": []},     # 계약에 없는 분류
        {"causes": [{k: v for k, v in CAUSE.items() if k != "category"}], "actions": []},     # 분류는 꼭 쓴다
        {"causes": [], "actions": [{k: v for k, v in ACTION.items() if k != "category"}]},
        {"causes": []},
    ],
)
def test_out_of_range_output_is_a_format_error(body):
    with pytest.raises(ValidationError):
        SalesAnalysisDraft.model_validate(body)


@pytest.mark.parametrize("body", [{"causes": [{**CAUSE, "category": "CASH_FLOW"}], "actions": []},
                                  {"causes": [], "actions": [{**ACTION, "category": "CASH_FLOW"}]}])
def test_cash_flow_category_is_not_written_yet(body):
    # #304: 맥락에 입출금 자료가 없어 자금 흐름(CASH_FLOW)은 계약에 있어도 LLM 이 고를 수 없다
    with pytest.raises(ValidationError):
        SalesAnalysisDraft.model_validate(body)


def test_review_without_suggestion_is_accepted():
    action = SalesAction.model_validate({**ACTION, "type": "REVIEW", "suggestionId": None})

    assert action.suggestion_id is None
