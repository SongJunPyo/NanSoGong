"""메뉴 개선 추천 품질 평가 (#472): 입력 · 숫자 검사 · 대상 함수 · 채점. 가짜 작성기만 쓴다 (실제 모델 · LangSmith 없음)."""

import pytest

from app.graphs.menu_improve import ImproveGenerationError, build_prompt
from app.models.menu_improve import MenuImproveContext
from evals.common import leaks_in
from evals.menu_improve import EVALUATORS, EXAMPLES, make_target, report, ungrounded_numbers
from tests.menu_improve_fakes import DRAFT, FakeWriter, draft_named

BY_NAME = {example["name"]: example for example in EXAMPLES}
CONTRACT = BY_NAME["contract"]


def scores_of(outputs: dict) -> dict:
    return {result["key"]: result["score"] for result in (evaluate(outputs) for evaluate in EVALUATORS)}


def run_with(*drafts, example=CONTRACT) -> dict:
    return make_target(lambda: FakeWriter(list(drafts)))(example)


# ---------- 입력 ----------


def test_examples_have_unique_names():
    assert len(BY_NAME) == len(EXAMPLES)


@pytest.mark.parametrize("name", BY_NAME)
def test_example_is_a_spring_context_with_nothing_to_hide(name):
    MenuImproveContext.model_validate(BY_NAME[name]["context"])
    assert leaks_in([BY_NAME[name]]) == []                      # LangSmith 데이터셋에 그대로 올라가는 값이다


def test_variants_do_not_change_the_contract_example():
    assert BY_NAME["contract"]["context"]["target"]["previousCost"] == 1050.00
    assert BY_NAME["no-comparison"]["context"]["target"]["previousCost"] is None


@pytest.mark.parametrize("name", BY_NAME)
def test_cost_matches_lines(name):
    """가상 상황도 원가 = 재료 양 × 단가 합이 맞게 만들었다 (모델이 맞지 않는 숫자를 보고 헷갈리지 않게)."""
    context = BY_NAME[name]["context"]
    assert sum(line["quantity"] * line["unitCost"] for line in context["lines"]) == pytest.approx(context["target"]["cost"])


# ---------- 숫자 검사 ----------


PROMPT = build_prompt(MenuImproveContext.model_validate(CONTRACT["context"]))


@pytest.mark.parametrize("text", [
    "우유 단가가 1ML당 2.5원에서 4원으로 올라 원가가 1,370원이 됐습니다",
    "원가율 34.3% 로 목표 30% 를 넘고, 1개당 이익이 10.8% 줄었습니다",           # 음수 증감률은 부호 없이 같은 숫자
    "2026년 12월 1일 기준으로 보면",                                                # 날짜 칸의 숫자
    "원가 1370.00원",                                                                # 끝의 0 무시
    "우유 사용량을 줄이는 것을 검토해 보세요",                                        # 숫자 없음
])
def test_grounded_text(text):
    assert ungrounded_numbers(text, PROMPT) == []


@pytest.mark.parametrize(("text", "ungrounded"), [
    ("우유 단가가 60% 올랐습니다", ["60"]),                                            # 새로 계산한 상승률
    ("판매가 4,000원을 4,500원으로 올리세요", ["4000", "4500"]),                       # 프롬프트에 없는 판매가
    ("이익이 320원 줄었습니다", ["320"]),
])
def test_ungrounded_text(text, ungrounded):
    assert ungrounded_numbers(text, PROMPT) == ungrounded


def test_price_is_not_in_the_prompt():
    assert ungrounded_numbers("4000", PROMPT) == ["4000"]


# ---------- 대상 함수 · 채점 ----------


def test_saved_first_time():
    outputs = run_with(DRAFT)
    assert (outputs["outcome"], outputs["renamed"]) == ("SAVED", False)
    assert scores_of(outputs) == {"first_pass": 1, "revisions": 0, "success": 1,
                                  "numbers_grounded": int(not ungrounded_numbers(DRAFT.direction, PROMPT))}


def test_saved_after_rename():
    outputs = run_with(draft_named("아메리카노"), draft_named("카페라떼 플러스"))     # 처음 이름이 기존 메뉴와 겹침
    assert outputs["renamed"] is True
    scores = scores_of(outputs)
    assert (scores["first_pass"], scores["revisions"], scores["success"]) == (0, 1, 1)


def test_rename_still_taken_fails():
    outputs = run_with(draft_named("아메리카노"), draft_named("딸기라떼"))
    scores = scores_of(outputs)
    assert (outputs["outcome"], scores["first_pass"], scores["revisions"], scores["success"]) == ("GENERATION_FAILED", 0, 1, 0)


def test_format_error_has_no_revisions():
    outputs = run_with(ImproveGenerationError("형식 오류"))
    assert scores_of(outputs) == {"first_pass": 0, "revisions": None, "success": 0, "numbers_grounded": None}


def test_made_up_number_is_caught():
    outputs = run_with(DRAFT.model_copy(update={"direction": "우유 단가가 60% 올랐습니다. 판매가를 4,500원으로 올리세요"}))
    assert outputs["ungroundedNumbers"] == ["4500", "60"]
    assert scores_of(outputs)["numbers_grounded"] == 0


def test_run_that_raised_counts_as_failure():
    assert scores_of({}) == {"first_pass": 0, "revisions": None, "success": 0, "numbers_grounded": None}


def test_report_counts_made_up_numbers(capsys):
    report([{"ungroundedNumbers": ["60"]}, {"ungroundedNumbers": ["60", "4500"]}, {"ungroundedNumbers": []}, {}])
    assert "60 2, 4500 1" in capsys.readouterr().out
