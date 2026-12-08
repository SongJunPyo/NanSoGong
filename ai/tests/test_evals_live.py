"""실제 Spring 품질 평가 공통 틀 (evals/live.py, #472): 결과 요약 · 채점 · 집계. 실제 Spring · 모델 · LangSmith 없음."""

from types import SimpleNamespace

import pytest

from evals.live import (
    by_name, evaluator, failure_counts, result, results_in, run_job, scores, validation_issue_codes,
)
from tests.live_eval_fakes import FakeSpring, no_wait

JOB = {"jobId": 3, "status": "SUCCEEDED", "errorCode": None, "suggestionId": 9}


def summary(passed=True, checked=True, excluded=False, revisions=0, **extra):
    return result(job=JOB, passed=passed, checked=checked, excluded=excluded, revisions=revisions, trace_id="t", **extra)


# ---------- 결과 요약 ----------


def test_result_keeps_codes_and_counts_only():
    found = summary(revisions=1, status="PENDING")
    assert found == {"jobId": 3, "jobStatus": "SUCCEEDED", "errorCode": None, "suggestionId": 9,
                     "passed": True, "checked": True, "excluded": False, "revisions": 1, "traceId": "t", "status": "PENDING"}


def test_result_drops_revisions_when_not_checked():
    assert summary(passed=False, checked=False, revisions=2)["revisions"] is None


def test_result_of_timeout():
    found = result(job=None, passed=False, checked=False)
    assert (found["jobId"], found["jobStatus"], found["traceId"]) == (None, "TIMEOUT", None)


def test_run_job_returns_finished_view_or_none():
    spring = FakeSpring({"errorCode": "GENERATION_FAILED"}, None)
    assert run_job(spring, lambda: spring.store_post("/x"), 60, no_wait)["errorCode"] == "GENERATION_FAILED"
    assert run_job(spring, lambda: spring.store_post("/x"), 60, no_wait) is None


# ---------- 채점 ----------


@pytest.mark.parametrize(("found", "expected"), [
    (summary(revisions=0), {"first_pass": 1, "revisions": 0, "success": 1}),
    (summary(revisions=2), {"first_pass": 0, "revisions": 2, "success": 1}),                     # 고쳐서 통과
    (summary(passed=False, revisions=2), {"first_pass": 0, "revisions": 2, "success": 0}),       # 한도까지 고쳐도 실패
    (summary(passed=False, checked=False), {"first_pass": 0, "revisions": None, "success": 0}),  # 형식 오류 · 시간 초과
    (summary(passed=False, checked=False, excluded=True), {"first_pass": None, "revisions": None, "success": None}),
    (None, {"first_pass": None, "revisions": None, "success": None}),                            # 결과 없음 (하지 않음)
])
def test_scores(found, expected):
    assert scores(found, empty=False) == expected


def test_run_that_raised_counts_as_failure():
    assert scores(None, empty=True) == {"first_pass": 0, "revisions": None, "success": 0}


def test_evaluator_reads_field_and_prefixes_keys():
    evaluate = evaluator("initial", prefix="initial_")
    found = evaluate({"initial": summary(revisions=1), "regenerated": None})["results"]
    assert {item["key"]: item["score"] for item in found} == {"initial_first_pass": 0, "initial_revisions": 1, "initial_success": 1}
    assert evaluate.__name__ == "initial__scores"


# ---------- 집계 ----------


def test_results_in_and_failure_counts():
    outputs_list = [
        {"initial": summary(), "regenerated": summary(passed=False, status="NEEDS_FIX")},
        {"result": result(job={"jobId": 4, "status": "FAILED", "errorCode": "VALIDATION_FAILED"}, passed=False, checked=True)},
        {"result": result(job=None, passed=False, checked=False)},
        {"result": summary(passed=False, checked=False, excluded=True)},     # 뺀 결과는 세지 않는다
        {"initial": summary(), "regenerated": None},
        {},
    ]
    found = results_in(outputs_list)
    assert len(found) == 6
    assert failure_counts(found) == {"NEEDS_FIX": 1, "VALIDATION_FAILED": 1, "TIMEOUT": 1}


class FakeLangSmith:
    def __init__(self, runs_by_trace):
        self._runs, self.calls = runs_by_trace, []

    def list_runs(self, project_name, trace_id, filter):
        self.calls.append((project_name, trace_id, filter))
        return [SimpleNamespace(outputs=outputs) for outputs in self._runs.get(trace_id, [])]


def test_validation_issue_codes_from_validate_steps():
    langsmith = FakeLangSmith({"a": [{"codes": ["X"]}, {"codes": []}], "b": [{"codes": ["X", "Y"]}, None]})
    counts = validation_issue_codes(langsmith, "nansogong-local", ["a", "b"], lambda outputs: outputs.get("codes", []))

    assert counts == {"X": 2, "Y": 1}
    assert langsmith.calls[0] == ("nansogong-local", "a", 'eq(name, "validate")')


def test_by_name_finds_or_explains():
    rows = [{"name": "우유", "id": 1}]
    assert by_name(rows, "우유", "재료")["id"] == 1
    with pytest.raises(RuntimeError, match="'버터'"):
        by_name(rows, "버터", "재료")
