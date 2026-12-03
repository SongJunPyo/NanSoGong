"""Spring 과 같은 예시 JSON 으로 홈 AI 운영 분석 계약을 확인한다 (#298 · Spring #165).

예시는 저장소 맨 위 contracts/home-analysis/ 에 있고, Java HomeAnalysisContractTest 도 같은 파일을 읽는다.
- job.input.json         Spring → Python POST /jobs 의 input
- context.response.json  GET .../home-analysis-context 응답
- result.request.json    POST .../home-analysis-result 요청
"""

import json
from pathlib import Path

import pytest
from pydantic import ValidationError

from app.models.home_analysis import (
    MAX_CONFLICTS,
    MAX_SUMMARY,
    MAX_TASKS,
    HomeAnalysisContext,
    HomeAnalysisDraft,
    HomeAnalysisJobInput,
    HomeAnalysisResult,
    HomeConflict,
    HomeFigures,
    HomePendingSuggestion,
    HomeTask,
)

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "home-analysis"

TASK = {"type": "PURCHASE", "urgency": "URGENT", "title": "우유 발주 보완", "reason": "우유가 부족합니다", "suggestionId": 124}
CONFLICT = {"kind": "STOCK_SHORTAGE", "suggestionId": 123, "relatedSuggestionId": None, "reason": "부족한 우유를 더 씁니다"}


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


def json_names(model) -> set[str]:
    """모델 칸의 JSON 이름(camelCase) 목록."""
    return {field.alias or name for name, field in model.model_fields.items()}


def draft(**changes) -> dict:
    return {"summary": ["오늘 처리할 일이 있어요"], "tasks": [], "conflicts": [], **changes}


# ---------- 작업 입력 ----------


def test_job_input_has_same_fields_as_python_model():
    example = load("job.input.json")

    job_input = HomeAnalysisJobInput.model_validate(example)

    assert set(example) == json_names(HomeAnalysisJobInput)
    assert job_input.model_dump(mode="json") == example     # 접수할 때 이 모양으로 저장 · 비교한다


@pytest.mark.parametrize("scope", ["SALES", None, "home"])
def test_job_input_of_other_scope_is_refused(scope):
    with pytest.raises(ValidationError):
        HomeAnalysisJobInput.model_validate({**load("job.input.json"), "scope": scope})


def test_job_input_needs_business_date():
    with pytest.raises(ValidationError):
        HomeAnalysisJobInput.model_validate({"scope": "HOME"})


# ---------- 맥락 ----------


def test_context_response_has_same_fields_as_python_model():
    # Python 이 모르는 칸 이름은 조용히 버려지므로, 칸 목록이 정확히 같아야 한다
    # (home 안쪽 묶음의 칸은 여기서 보지 않는다. 받은 그대로 프롬프트에 넣는다)
    example = load("context.response.json")

    HomeAnalysisContext.model_validate(example)

    assert set(example) == json_names(HomeAnalysisContext)
    assert set(example["home"]) == json_names(HomeFigures)
    for suggestion in example["pendingSuggestions"]:
        assert set(suggestion) == json_names(HomePendingSuggestion)


def test_context_is_kept_as_received():
    # 숫자가 문자열로 바뀌거나 칸이 빠지면 LLM 에 보여 주는 값 · 숫자 검사가 달라진다
    example = load("context.response.json")

    kept = HomeAnalysisContext.model_validate(example).model_dump(mode="json")

    assert kept == example
    assert kept["home"]["dataAsOf"] == "2026-12-02T10:40:00+09:00"      # offset 까지 글자 그대로


def test_context_with_unread_sources_is_readable():
    # 읽지 못한 원천은 null 이고 missing 에 코드가 온다. 0 이나 빈 목록으로 바꾸지 않는다
    example = load("context.response.json")
    home = {
        **example["home"],
        "sales": None, "inventory": None, "receiving": None, "weather": None, "upcomingHolidays": None,
        "missing": ["SALES_UNAVAILABLE", "INVENTORY_UNAVAILABLE"],
    }

    context = HomeAnalysisContext.model_validate({"home": home, "pendingSuggestions": []})

    assert context.home.sales is None and context.home.upcoming_holidays is None
    assert context.model_dump(mode="json")["home"]["upcomingHolidays"] is None
    assert context.pending_suggestions == []


# ---------- 결과 ----------


def test_result_request_has_same_fields_as_python_model():
    example = load("result.request.json")

    result = HomeAnalysisResult.model_validate(example)

    assert set(example) == json_names(HomeAnalysisResult)
    for task in example["tasks"]:
        assert set(task) == json_names(HomeTask)
    for conflict in example["conflicts"]:
        assert set(conflict) == json_names(HomeConflict)
    assert result.model_dump(mode="json") == example        # Spring 에 보내는 모양


def test_result_needs_missing_even_when_empty():
    # 코드가 맥락의 missing 을 옮기는 것을 빠뜨리면 "부족한 자료 없음" 으로 저장된다. 빠뜨리면 오류가 나야 한다
    body = load("result.request.json")
    del body["missing"]

    with pytest.raises(ValidationError):
        HomeAnalysisResult.model_validate(body)
    assert HomeAnalysisResult.model_validate({**body, "missing": []}).missing == []


def test_llm_writes_only_summary_tasks_and_conflicts():
    # 기준 시각 · 기준 날짜 · 부족한 자료는 LLM 이 정하지 않는다. 맥락 · 작업 입력 값을 코드가 넣는다
    assert json_names(HomeAnalysisDraft) == {"summary", "tasks", "conflicts"}


# ---------- LLM 출력 검사 (Spring 400 보다 먼저 형식 오류로 잡는다) ----------


def test_output_at_the_limits_is_accepted():
    output = HomeAnalysisDraft.model_validate({
        "summary": ["가" * 100] * MAX_SUMMARY,
        "tasks": [{**TASK, "title": "가" * 100, "reason": "나" * 300}] * MAX_TASKS,
        "conflicts": [{**CONFLICT, "reason": "가" * 300}] * MAX_CONFLICTS,
    })

    assert len(output.summary) == MAX_SUMMARY and len(output.tasks) == MAX_TASKS and len(output.conflicts) == MAX_CONFLICTS


def test_tasks_and_conflicts_can_be_empty():
    # 처리할 일 · 충돌이 없으면 빈 목록이다 (Spring 도 받는다). 요약은 한 줄 이상 있어야 한다
    output = HomeAnalysisDraft.model_validate(draft())

    assert output.tasks == [] and output.conflicts == []


def test_text_is_trimmed():
    assert HomeAnalysisDraft.model_validate(draft(summary=["  우유가 부족해요 "])).summary == ["우유가 부족해요"]


@pytest.mark.parametrize(
    "body",
    [
        draft(summary=[]),                                              # 요약은 1줄 이상
        draft(summary=["가"] * (MAX_SUMMARY + 1)),
        draft(summary=["가" * 101]),
        draft(summary=["   "]),
        draft(tasks=[TASK] * (MAX_TASKS + 1)),
        draft(tasks=[{**TASK, "title": "가" * 101}]),
        draft(tasks=[{**TASK, "reason": "가" * 301}]),
        draft(tasks=[{**TASK, "type": "SALES"}]),
        draft(tasks=[{**TASK, "urgency": "HIGH"}]),
        draft(conflicts=[CONFLICT] * (MAX_CONFLICTS + 1)),
        draft(conflicts=[{**CONFLICT, "kind": "BUDGET"}]),
        draft(conflicts=[{**CONFLICT, "suggestionId": None}]),          # 충돌은 가리키는 제안이 꼭 있다
        draft(conflicts=[{**CONFLICT, "reason": "가" * 301}]),
        {"summary": ["요약"], "tasks": []},                             # conflicts 가 없다
    ],
)
def test_out_of_range_output_is_a_format_error(body):
    with pytest.raises(ValidationError):
        HomeAnalysisDraft.model_validate(body)


def test_suggestion_rules_are_left_to_the_graph_check():
    # 유형과 제안 번호가 맞는지는 모델이 보지 않는다. 그래프의 출력 검사가 잡아 LLM 에 다시 쓰게 한다
    output = HomeAnalysisDraft.model_validate(draft(
        tasks=[{**TASK, "type": "RECEIVING"}],
        conflicts=[{**CONFLICT, "kind": "DUPLICATE"}],
    ))

    assert output.tasks[0].suggestion_id == 124 and output.conflicts[0].related_suggestion_id is None
