"""쿠폰 제안 품질 평가 (#472): 입력 · 결과 요약 · 실행 흐름 · 채점. 가짜 Spring 만 쓴다 (실제 Spring · 모델 · LangSmith 없음)."""

import pytest

from app.models.coupon import CouponJobInput
from evals.coupon import (
    EXAMPLES, PRECHECK, initial_scores, issue_code_counts, make_target, precheck_count, regenerated_scores, run_job,
    summarize,
)
from scripts.check_traces import find_leaks

BY_NAME = {example["name"]: example for example in EXAMPLES}


def scores_of(results: list[dict]) -> dict:
    return {result["key"]: result["score"] for result in results}


def result(status="PENDING", revisions=0, stage=None, codes=(), suggestion_id=7):
    return {"jobStatus": "SUCCEEDED", "errorCode": None, "suggestionId": suggestion_id, "status": status,
            "stage": stage, "revisions": revisions, "issueCodes": list(codes)}


# ---------- 입력 ----------


def test_examples_have_unique_names():
    assert len(BY_NAME) == len(EXAMPLES)


@pytest.mark.parametrize("name", BY_NAME)
def test_example_is_a_regenerate_input_with_nothing_to_hide(name):
    example = BY_NAME[name]

    CouponJobInput.model_validate({"baseSuggestionId": 1, "request": example["request"]})   # Spring 이 넘기는 재생성 입력 (300자 안)
    assert list(find_leaks(example)) == []                      # LangSmith 데이터셋에 그대로 올라가는 값이다


# ---------- 결과 요약 ----------


def suggestion(status, stage=None, revisions=0, issues=()):
    return {"suggestionId": 7, "status": status,
            "evidence": {"stage": stage, "revisions": revisions, "issues": [{"code": code, "message": "…"} for code in issues]}}


def test_summarize_pending():
    assert summarize({"status": "SUCCEEDED"}, suggestion("PENDING", revisions=1)) == result("PENDING", revisions=1)


def test_summarize_validation_hold_keeps_codes_only():
    summary = summarize({"status": "SUCCEEDED"},
                        suggestion("NEEDS_FIX", stage="VALIDATION", revisions=2, issues=("OVER_BUDGET", "LOW_MARGIN", "LOW_MARGIN")))
    assert (summary["status"], summary["stage"], summary["revisions"]) == ("NEEDS_FIX", "VALIDATION", 2)
    assert summary["issueCodes"] == ["LOW_MARGIN", "OVER_BUDGET"]
    assert "…" not in str(summary)              # 메시지 글은 넣지 않는다


def test_summarize_precheck_without_revisions():
    summary = summarize({"status": "SUCCEEDED"}, {"suggestionId": 7, "status": "NEEDS_FIX",
                                                  "evidence": {"stage": PRECHECK, "issues": [{"code": "NO_COUPON_SETTINGS"}]}})
    assert (summary["stage"], summary["revisions"]) == (PRECHECK, 0)


def test_summarize_failed_job_without_suggestion():
    summary = summarize({"status": "FAILED", "errorCode": "GENERATION_FAILED"}, None)
    assert (summary["jobStatus"], summary["errorCode"], summary["status"], summary["revisions"]) == \
        ("FAILED", "GENERATION_FAILED", None, None)


# ---------- 실행 흐름 (가짜 Spring) ----------


class FakeSpring:
    """시작 요청마다 새 작업 · 제안을 만든다. statuses 순서대로 제안 상태를 정한다."""

    def __init__(self, *suggestions):
        self._suggestions = list(suggestions)
        self.posts: list[tuple[str, dict | None]] = []
        self.jobs: dict[int, dict] = {}
        self.saved: dict[int, dict] = {}

    def store_post(self, path, body=None, **params):
        self.posts.append((path, body))
        job_id = len(self.posts)
        made = self._suggestions.pop(0)
        if made is None:                        # 저장 없이 실패한 작업
            self.jobs[job_id] = {"jobId": job_id, "status": "FAILED", "errorCode": "GENERATION_FAILED", "suggestionId": None}
        else:
            suggestion_id = 100 + job_id
            self.saved[suggestion_id] = {**made, "suggestionId": suggestion_id}
            self.jobs[job_id] = {"jobId": job_id, "status": "SUCCEEDED", "suggestionId": suggestion_id}
        return {"jobId": job_id, "status": "PENDING"}

    def job(self, job_id):
        return self.jobs[job_id]

    def store_get(self, path, **params):
        return self.saved[int(path.rsplit("/", 1)[1])]


def no_wait(read, timeout):
    return read()


def test_target_runs_initial_then_regenerates_that_suggestion():
    spring = FakeSpring(suggestion("PENDING"), suggestion("NEEDS_FIX", stage="VALIDATION", revisions=2, issues=("LOW_MARGIN",)))
    outputs = make_target(spring, 60, no_wait)(BY_NAME["bigger-discount"])

    assert spring.posts == [("/coupons/suggestion-jobs", None),
                            ("/coupons/suggestions/101/regenerations", {"request": "할인을 더 크게 해 주세요"})]
    assert outputs["initial"]["status"] == "PENDING"
    assert outputs["regenerated"]["issueCodes"] == ["LOW_MARGIN"]


@pytest.mark.parametrize("initial", [
    None,                                                   # 처음 추천이 저장 없이 실패
    suggestion("NEEDS_FIX", stage=PRECHECK),                # 사전 점검 보류 (모델을 부르지 않음)
])
def test_target_skips_regeneration_without_usable_initial(initial):
    spring = FakeSpring(initial)
    outputs = make_target(spring, 60, no_wait)(BY_NAME["dessert"])

    assert len(spring.posts) == 1
    assert outputs["regenerated"] is None


def test_run_job_timeout():
    spring = FakeSpring(suggestion("PENDING"))
    summary = run_job(spring, lambda: spring.store_post("/coupons/suggestion-jobs"), 60, lambda read, timeout: None)
    assert (summary["jobStatus"], summary["suggestionId"]) == ("TIMEOUT", None)


# ---------- 채점 ----------


@pytest.mark.parametrize(("regenerated", "expected"), [
    (result("PENDING", 0), {"first_pass": 1, "revisions": 0, "success": 1}),
    (result("PENDING", 2), {"first_pass": 0, "revisions": 2, "success": 1}),               # 고쳐서 통과
    (result("NEEDS_FIX", 2, stage="VALIDATION"), {"first_pass": 0, "revisions": 2, "success": 0}),   # 한도까지 고쳐도 실패
    (result(None, None, suggestion_id=None), {"first_pass": 0, "revisions": None, "success": 0}),   # 형식 오류 · 시간 초과
    (result("NEEDS_FIX", 0, stage=PRECHECK), {"first_pass": None, "revisions": None, "success": None}),   # 모델을 부르지 않음
    (None, {"first_pass": None, "revisions": None, "success": None}),                      # 재생성을 하지 않음
])
def test_regenerated_scores(regenerated, expected):
    assert scores_of(regenerated_scores({"initial": result(), "regenerated": regenerated})) == expected


def test_initial_scores_are_prefixed():
    scores = scores_of(initial_scores({"initial": result("PENDING", 1), "regenerated": None}))
    assert scores == {"initial_first_pass": 0, "initial_revisions": 1, "initial_success": 1}


def test_run_that_raised_counts_as_failure():
    assert scores_of(regenerated_scores({})) == {"first_pass": 0, "revisions": None, "success": 0}
    assert scores_of(initial_scores({})) == {"initial_first_pass": 0, "initial_revisions": None, "initial_success": 0}


def test_issue_code_counts_only_validation_holds():
    outputs_list = [
        {"initial": result("NEEDS_FIX", 2, stage="VALIDATION", codes=("LOW_MARGIN", "OVER_BUDGET")),
         "regenerated": result("NEEDS_FIX", 2, stage="VALIDATION", codes=("LOW_MARGIN",))},
        {"initial": result("NEEDS_FIX", 0, stage=PRECHECK, codes=("NO_COUPON_SETTINGS",)), "regenerated": None},
        {"initial": result("PENDING"), "regenerated": result("PENDING")},
        {},
    ]
    assert issue_code_counts(outputs_list) == {"LOW_MARGIN": 2, "OVER_BUDGET": 1}
    assert precheck_count(outputs_list) == 1
