"""레시피 초안 품질 평가 (#472): 입력 · 결과 요약 · 실행 흐름 · 실패 사유. 가짜 Spring 만 쓴다 (실제 Spring · 모델 · LangSmith 없음)."""

import pytest

from app.graphs.recipe import MAX_REVISIONS
from app.models.recipe import RecipeJobInput
from evals.recipe import EXAMPLES, codes_of, make_target, summarize
from scripts.check_traces import find_leaks
from tests.live_eval_fakes import FakeDb, FakeSpring, no_wait

BY_NAME = {example["name"]: example for example in EXAMPLES}
MENUS = [{"id": 11, "name": "아메리카노(L)", "deletedAt": None},
         {"id": 12, "name": "크로플", "deletedAt": None},
         {"id": 13, "name": "크로플", "deletedAt": "2026-12-01T00:00:00Z"}]    # 삭제된 같은 이름 메뉴는 고르지 않는다


def job(status="SUCCEEDED", code=None, suggestion_id=7):
    return {"jobId": 1, "status": status, "errorCode": code, "suggestionId": suggestion_id}


def test_examples_have_unique_names():
    assert len(BY_NAME) == len(EXAMPLES)


@pytest.mark.parametrize("name", BY_NAME)
def test_example_is_a_job_input_with_nothing_to_hide(name):
    example = BY_NAME[name]

    RecipeJobInput.model_validate({"menuName": example["menuName"]})
    assert list(find_leaks(example)) == []


@pytest.mark.parametrize(("finished", "revisions", "expected"), [
    (job(), 1, (True, True, False, 1)),
    (job(), None, (True, True, False, 0)),                                          # 고친 횟수 칸이 없으면 0
    (job("FAILED", "VALIDATION_FAILED", None), None, (False, True, False, MAX_REVISIONS)),   # 한도까지 고쳐도 실패
    (job("FAILED", "GENERATION_FAILED", None), None, (False, False, False, None)),
    (job("FAILED", "INSUFFICIENT_DATA", None), None, (False, False, True, None)),   # 매장 자료 부족은 뺀다 (신메뉴)
    (job("FAILED", "SELECTED_ITEM_UNAVAILABLE", None), None, (False, False, True, None)),
    (None, None, (False, False, False, None)),                                      # 시간 초과
])
def test_summarize(finished, revisions, expected):
    summary = summarize(finished, "t" if finished else None, revisions)
    assert (summary["passed"], summary["checked"], summary["excluded"], summary["revisions"]) == expected


def test_target_starts_draft_for_menu_by_name():
    spring = FakeSpring({"suggestion": {"status": "PENDING"}}, menus=MENUS)
    outputs = make_target(spring, FakeDb({1: 1}), 60, no_wait)(BY_NAME["croffle"])

    assert spring.posts == [("/menus/12/recipe-drafts", None)]
    assert (outputs["result"]["passed"], outputs["result"]["revisions"], outputs["result"]["traceId"]) == (True, 1, "trace-1")


def test_target_unknown_menu_raises():
    with pytest.raises(RuntimeError, match="아이스티"):
        make_target(FakeSpring(menus=MENUS), FakeDb(), 60, no_wait)(BY_NAME["iced-tea"])


def test_codes_of_lines_and_reasons():
    failed = {"validation": {"valid": False, "reasons": ["NAME_DUPLICATE"], "lines": [
        {"ok": True, "reason": None}, {"ok": False, "reason": "UNIT_MISMATCH"}, {"ok": False, "reason": "ITEM_NOT_FOUND"}]}}
    assert codes_of(failed) == ["UNIT_MISMATCH", "ITEM_NOT_FOUND", "NAME_DUPLICATE"]
    assert codes_of({"validation": {"valid": True, "lines": [], "reasons": []}}) == []
    assert codes_of({}) == []
