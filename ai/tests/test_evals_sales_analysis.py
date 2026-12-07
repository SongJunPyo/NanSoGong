"""매출 AI 분석 평가 (#472): 대상 함수 · 채점. 가짜 작성기만 쓴다 (실제 모델 · LangSmith 없음)."""

from types import SimpleNamespace

from app.graphs.sales_analysis import AnalysisGenerationError
from app.models.sales_analysis import SalesAnalysisContext
from evals.sales_analysis import EVALUATORS, EXAMPLES, averages, make_target
from tests.sales_analysis_fakes import BAD_NUMBER, BAD_NUMBER_PROBLEMS, GOOD, FakeWriter

CONTRACT_EXAMPLE = EXAMPLES[0]


def evaluate_once(*drafts) -> tuple[dict, dict[str, float]]:
    """가짜 작성기로 대상 함수를 한 번 돌리고 채점한다. (대상 함수 출력, 지표별 점수)"""
    outputs = make_target(lambda: FakeWriter(list(drafts)))(CONTRACT_EXAMPLE)
    scores = {result["key"]: result["score"] for result in (evaluator(outputs) for evaluator in EVALUATORS)}
    return outputs, scores


def test_examples_are_spring_context_responses():
    for example in EXAMPLES:
        SalesAnalysisContext.model_validate(example["context"])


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
