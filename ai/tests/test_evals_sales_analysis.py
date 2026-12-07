"""매출 AI 분석 평가 (#472): 대상 함수 · 채점. 가짜 작성기만 쓴다 (실제 모델 · LangSmith 없음)."""

from types import SimpleNamespace

import pytest

from app.graphs.sales_analysis import AnalysisGenerationError
from app.models.sales_analysis import SalesAnalysisContext, SalesAnalysisJobInput
from evals.sales_analysis import EVALUATORS, EXAMPLES, averages, make_target, same_inputs, workflow_request
from scripts.check_traces import find_leaks
from tests.sales_analysis_fakes import BAD_NUMBER, BAD_NUMBER_PROBLEMS, GOOD, FakeWriter

CONTRACT_EXAMPLE = EXAMPLES[0]
BY_NAME = {example["name"]: example for example in EXAMPLES}


def evaluate_once(*drafts) -> tuple[dict, dict[str, float]]:
    """가짜 작성기로 대상 함수를 한 번 돌리고 채점한다. (대상 함수 출력, 지표별 점수)"""
    outputs = make_target(lambda: FakeWriter(list(drafts)))(CONTRACT_EXAMPLE)
    scores = {result["key"]: result["score"] for result in (evaluator(outputs) for evaluator in EVALUATORS)}
    return outputs, scores


def test_examples_have_unique_names_and_cover_every_stage():
    assert len(BY_NAME) == len(EXAMPLES)
    assert {workflow_request(example["context"])["stage"] for example in EXAMPLES} == {"COMBINED", "DIAGNOSIS", "ACTIONS"}


@pytest.mark.parametrize("name", BY_NAME)
def test_example_is_a_spring_context_with_nothing_to_hide(name):
    example = BY_NAME[name]

    SalesAnalysisContext.model_validate(example["context"])
    assert list(find_leaks(example)) == []                      # 저장소 · LangSmith 데이터셋에 올라가는 값이다


@pytest.mark.parametrize("name", BY_NAME)
def test_example_is_a_job_input_spring_could_send(name):
    # 단계 정보는 맥락에서 만들어 그래프 검사와는 늘 맞는다. 실제 작업 입력 규칙(ACTIONS 는 주제 · 진단 번호 필수 등)으로 따로 본다
    sales = BY_NAME[name]["context"]["sales"]
    compare = sales.get("comparePeriod") or {}

    SalesAnalysisJobInput.model_validate({
        "scope": "SALES", "from": sales["period"]["from"], "to": sales["period"]["to"],
        "compareFrom": compare.get("from"), "compareTo": compare.get("to"),
        **workflow_request(BY_NAME[name]["context"]),
    })


def test_dataset_inputs_are_compared_regardless_of_order():
    changed = [{**EXAMPLES[0], "name": "바뀐 이름"}, *EXAMPLES[1:]]

    assert same_inputs(list(reversed(EXAMPLES)), EXAMPLES)
    assert not same_inputs(changed, EXAMPLES)
    assert not same_inputs(EXAMPLES[1:], EXAMPLES)


@pytest.mark.parametrize("name", BY_NAME)
def test_example_passes_the_stage_check_of_a_real_job(name):
    # 단계 정보가 맥락과 다르면 그래프가 모델을 부르기 전에 SpringRejected 로 멈춘다. 여기서는 모델 자리에서 형식 오류를 내 끝낸다
    outputs = make_target(lambda: FakeWriter([AnalysisGenerationError("모델을 부르는 데까지 왔다")]))(BY_NAME[name])

    assert outputs["outcome"] == "GENERATION_FAILED"


def test_first_answer_that_passes_scores_full():
    outputs, scores = evaluate_once(GOOD)

    assert outputs["outcome"] == "SAVED" and outputs["problems"] == []
    assert scores == {"first_pass": 1, "revisions": 0, "success": 1}


def test_answer_fixed_once_succeeds_but_not_first_pass_and_keeps_the_problems():
    outputs, scores = evaluate_once(BAD_NUMBER, GOOD)

    assert scores == {"first_pass": 0, "revisions": 1, "success": 1}
    assert outputs["problems"] == [BAD_NUMBER_PROBLEMS]          # 다시 쓰기 원인을 셀 수 있다


def test_answer_still_wrong_after_the_limit_fails():
    outputs, scores = evaluate_once(BAD_NUMBER, BAD_NUMBER, BAD_NUMBER)

    assert outputs["outcome"] == "VALIDATION_FAILED"
    assert scores == {"first_pass": 0, "revisions": 2, "success": 0}
    assert outputs["problems"] == [BAD_NUMBER_PROBLEMS, BAD_NUMBER_PROBLEMS]


def test_format_error_fails_without_rewriting():
    outputs, scores = evaluate_once(AnalysisGenerationError("형식 오류"))

    assert outputs["outcome"] == "GENERATION_FAILED" and outputs["draft"] is None
    assert scores == {"first_pass": 0, "revisions": None, "success": 0}       # 검사까지 가지 않아 다시 쓰기는 세지 않는다


def test_run_that_raised_counts_as_failure():
    # 대상 함수가 예외로 끝나면 LangSmith 는 빈 outputs 로 채점한다
    scores = {result["key"]: result["score"] for result in (evaluator({}) for evaluator in EVALUATORS)}

    assert scores == {"first_pass": 0, "revisions": None, "success": 0}


def test_each_run_gets_a_new_writer():
    # 같은 입력을 여러 번 돌릴 때 앞 실행의 차례 · 문제 목록이 섞이지 않는다
    target = make_target(lambda: FakeWriter([BAD_NUMBER, GOOD]))

    first, second = target(CONTRACT_EXAMPLE), target(CONTRACT_EXAMPLE)

    assert first["problems"] == second["problems"] == [BAD_NUMBER_PROBLEMS]


def test_averages_per_metric():
    def row(**scores):
        results = [SimpleNamespace(key=key, score=score) for key, score in scores.items()]
        return {"evaluation_results": {"results": results}}

    rows = [
        row(first_pass=1, revisions=0, success=1),
        row(first_pass=0, revisions=2, success=0),
        row(first_pass=0, revisions=None, success=0),       # 형식 오류 · 예외로 끝난 실행
    ]

    assert averages(rows) == {"first_pass": 1 / 3, "revisions": 1.0, "success": 1 / 3}
