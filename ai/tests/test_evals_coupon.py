"""쿠폰 제안 품질 평가 (#472): 입력 · 결과 요약 · 실행 흐름 · 실패 사유. 가짜 Spring 만 쓴다 (실제 Spring · 모델 · LangSmith 없음).
공통 채점 · 집계는 test_evals_live.py."""

import pytest

from app.models.coupon import CouponJobInput
from evals.coupon import EXAMPLES, PRECHECK, SPEC, codes_of, make_target, summarize
from scripts.check_traces import find_leaks
from tests.live_eval_fakes import FakeDb, FakeSpring, no_wait

BY_NAME = {example["name"]: example for example in EXAMPLES}
DONE = {"jobId": 1, "status": "SUCCEEDED", "suggestionId": 7}


def suggestion(status, stage=None, revisions=0):
    return {"status": status, "evidence": {"stage": stage, "revisions": revisions, "issues": []}}


# ---------- 입력 ----------


def test_examples_have_unique_names():
    assert len(BY_NAME) == len(EXAMPLES)


@pytest.mark.parametrize("name", BY_NAME)
def test_example_is_a_regenerate_input_with_nothing_to_hide(name):
    example = BY_NAME[name]

    CouponJobInput.model_validate({"baseSuggestionId": 1, "request": example["request"]})   # Spring 이 넘기는 재생성 입력 (300자 안)
    assert list(find_leaks(example)) == []                      # LangSmith 데이터셋에 그대로 올라가는 값이다


# ---------- 결과 요약 ----------


def test_pending_passes_with_db_revisions():
    summary = summarize(DONE, suggestion("PENDING", revisions=9), "t", 1)
    assert (summary["passed"], summary["checked"], summary["excluded"], summary["revisions"]) == (True, True, False, 1)
    assert (summary["status"], summary["traceId"]) == ("PENDING", "t")


def test_revisions_fall_back_to_evidence():
    assert summarize(DONE, suggestion("PENDING", revisions=2), "t", None)["revisions"] == 2


def test_validation_hold_is_checked_but_not_passed():
    summary = summarize(DONE, suggestion("NEEDS_FIX", stage="VALIDATION", revisions=2), "t", 2)
    assert (summary["passed"], summary["checked"], summary["revisions"]) == (False, True, 2)


def test_precheck_hold_is_excluded():
    summary = summarize(DONE, {"status": "NEEDS_FIX", "evidence": {"stage": PRECHECK}}, "t", 0)
    assert (summary["passed"], summary["checked"], summary["excluded"]) == (False, False, True)


def test_failed_job_without_suggestion():
    summary = summarize({"jobId": 1, "status": "FAILED", "errorCode": "GENERATION_FAILED"}, None, "t", None)
    assert (summary["passed"], summary["checked"], summary["errorCode"], summary["revisions"]) == \
        (False, False, "GENERATION_FAILED", None)


# ---------- 실행 흐름 ----------


def test_target_runs_initial_then_regenerates_that_suggestion():
    spring = FakeSpring({"suggestion": suggestion("PENDING")},
                        {"suggestion": suggestion("NEEDS_FIX", stage="VALIDATION", revisions=2)})
    outputs = make_target(spring, FakeDb({2: 2}), 60, no_wait)(BY_NAME["bigger-discount"])

    assert spring.posts == [("/coupons/suggestion-jobs", None),
                            ("/coupons/suggestions/101/regenerations", {"request": "할인을 더 크게 해 주세요"})]
    assert (outputs["initial"]["passed"], outputs["initial"]["traceId"]) == (True, "trace-1")
    assert (outputs["regenerated"]["passed"], outputs["regenerated"]["revisions"]) == (False, 2)


@pytest.mark.parametrize("initial", [
    {"errorCode": "GENERATION_FAILED"},                             # 처음 추천이 저장 없이 실패
    {"suggestion": suggestion("NEEDS_FIX", stage=PRECHECK)},        # 사전 점검 보류 (모델을 부르지 않음)
    None,                                                           # 시간 초과
])
def test_target_skips_regeneration_without_usable_initial(initial):
    spring = FakeSpring(initial)
    outputs = make_target(spring, FakeDb(), 60, no_wait)(BY_NAME["dessert"])

    assert len(spring.posts) == 1
    assert outputs["regenerated"] is None


def test_timeout_is_not_passed():
    outputs = make_target(FakeSpring(None), FakeDb(), 60, no_wait)(BY_NAME["dessert"])
    assert (outputs["initial"]["jobStatus"], outputs["initial"]["passed"], outputs["initial"]["traceId"]) == \
        ("TIMEOUT", False, None)


# ---------- 실패 사유 · 지표 ----------


def test_codes_of_failed_validation_only():
    failed = {"validation": {"valid": False, "issues": [{"code": "STOCK_CONFLICT"}, {"code": "LOW_MARGIN"}]}}
    assert codes_of(failed) == ["STOCK_CONFLICT", "LOW_MARGIN"]
    assert codes_of({"validation": {"valid": True, "issues": []}}) == []
    assert codes_of({}) == []


def test_metrics_for_regenerated_and_initial():
    outputs = {"initial": summarize(DONE, suggestion("PENDING"), "t", 1),
               "regenerated": summarize(DONE, suggestion("PENDING"), "t", 0)}
    found = {result["key"]: result["score"] for evaluate in SPEC.evaluators for result in evaluate(outputs)["results"]}
    assert found == {"first_pass": 1, "revisions": 0, "success": 1,
                     "initial_first_pass": 0, "initial_revisions": 1, "initial_success": 1}
