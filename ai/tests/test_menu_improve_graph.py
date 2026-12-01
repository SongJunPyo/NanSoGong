"""메뉴 개선 추천 그래프 흐름 테스트 (가짜 Spring · 가짜 작성기). 실제 모델 · 실제 Spring 은 부르지 않는다.

가짜 Spring · 작성기와 계약 예시 값은 tests/menu_improve_fakes.py 에 있다.
"""

from datetime import datetime

import pytest
from langgraph.checkpoint.memory import InMemorySaver

from app.clients.spring import SpringRejected
from app.graphs.menu_improve import (
    GRAPH_VERSION,
    ImproveGenerationError,
    ImproveOutcome,
    build_menu_improve_graph,
    improve_summary,
)
from tests.menu_improve_fakes import CONTEXT, DRAFT, START_INPUT, FakeSpring, FakeWriter, draft_named, load, run


def test_draft_is_saved_with_context_as_evidence():
    spring, writer = FakeSpring(), FakeWriter([DRAFT])

    result = run(spring, writer)

    assert result["outcome"] == ImproveOutcome.SAVED and result["suggestion_id"] == 500
    assert writer.rejected_names == [None]
    example = load("suggestion.request.json")
    saved = spring.saved[0]
    assert (saved.workflow_key, saved.suggestion_type, saved.title) == (
        example["workflowKey"], "MENU", "메뉴 개선 추천: 카페라떼",
    )
    assert saved.summary == "원가율이 목표를 넘고 1개당 이익이 줄었어요"
    assert saved.payload == example["payload"]                         # menuId 는 작업 입력 값
    assert saved.evidence == example["evidence"]                       # 맥락 값 그대로
    assert saved.status is None                                         # 메뉴 개선은 승인 대기가 없다 (Spring 기본)
    context = saved.generation_context
    assert context["jobId"] == 1 and context["graphVersion"] == GRAPH_VERSION
    assert (context["renamed"], context["nameDropped"]) == (False, False)
    assert datetime.fromisoformat(context["generatedAt"]).tzinfo is not None   # 기준 시각은 offset 포함


def test_draft_without_new_name_is_saved_as_null():
    spring = FakeSpring()

    run(spring, FakeWriter([draft_named(None)]))

    assert spring.saved[0].payload["suggestedName"] is None


def test_first_format_error_fails_without_saving():
    spring = FakeSpring()

    result = run(spring, FakeWriter([ImproveGenerationError("깨진 JSON")]))

    assert result["outcome"] == ImproveOutcome.GENERATION_FAILED
    assert spring.saved == []


@pytest.mark.parametrize("taken", ["카페라떼", "아메리카노", "딸기 라떼", "  아메리카노 "])
def test_taken_name_is_written_again_once(taken):
    # 지금 이름 · 다른 메뉴 이름 · 띄어쓰기만 다른 이름 모두 겹친 것으로 본다
    spring, writer = FakeSpring(), FakeWriter([draft_named(taken), draft_named("고소한 우유 라떼")])

    run(spring, writer)

    assert writer.rejected_names == [None, taken]                       # 다시 쓸 때 겹친 이름을 알려 준다
    assert spring.saved[0].payload["suggestedName"] == "고소한 우유 라떼"
    assert spring.saved[0].generation_context["renamed"] is True
    assert spring.saved[0].generation_context["nameDropped"] is False


def test_english_name_differing_only_in_case_is_taken():
    context = CONTEXT.model_copy(update={"menu_names": [*CONTEXT.menu_names, "Vanilla Latte"]})
    spring, writer = FakeSpring(context), FakeWriter([draft_named("vanillalatte"), draft_named(None)])

    run(spring, writer)

    assert writer.rejected_names == [None, "vanillalatte"]


def test_name_still_taken_after_rewrite_is_dropped():
    spring, writer = FakeSpring(), FakeWriter([draft_named("아메리카노"), draft_named("딸기라떼")])

    result = run(spring, writer)

    assert result["outcome"] == ImproveOutcome.SAVED
    assert len(writer.rejected_names) == 2                              # LLM 은 최대 두 번만 부른다
    saved = spring.saved[0]
    assert saved.payload["suggestedName"] is None
    assert saved.payload["direction"] == DRAFT.direction                # 다시 쓴 글을 그대로 쓴다
    assert saved.generation_context["nameDropped"] is True


def test_format_error_while_rewriting_fails_without_saving():
    # 첫 글은 겹친 이름을 전제로 썼을 수 있어, 이름만 지워 저장하지 않는다
    spring = FakeSpring()

    result = run(spring, FakeWriter([draft_named("아메리카노"), ImproveGenerationError("깨진 JSON")]))

    assert result["outcome"] == ImproveOutcome.GENERATION_FAILED
    assert spring.saved == []


def test_spring_refusal_of_context_goes_up_to_the_worker():
    # 맥락 409(원가를 계산할 수 없게 됨): 작업 실행기가 SPRING_REJECTED 로 끝낸다. LLM 은 부르지 않는다
    writer = FakeWriter([])

    with pytest.raises(SpringRejected):
        run(FakeSpring(SpringRejected("GET ... → 409")), writer)

    assert writer.rejected_names == []


def test_running_the_same_job_again_saves_once():
    spring, writer = FakeSpring(), FakeWriter([DRAFT])
    graph = build_menu_improve_graph(spring, writer, checkpointer=InMemorySaver())
    config = {"configurable": {"thread_id": "1"}}

    graph.invoke(dict(START_INPUT), config)
    graph.invoke(dict(START_INPUT), config)                             # 워커가 같은 작업을 다시 받은 경우

    assert len(spring.saved) == 1 and spring.context_calls == 1


@pytest.mark.parametrize(
    ("reasons", "summary"),
    [
        (["COST_RATE_OVER_TARGET", "PROFIT_DROPPED"], "원가율이 목표를 넘고 1개당 이익이 줄었어요"),
        (["COST_RATE_OVER_TARGET"], "원가율이 목표를 넘었어요"),
        (["PROFIT_DROPPED"], "1개당 이익이 28일 전보다 줄었어요"),
        ([], None),                                                     # 작업 시작 뒤 단가가 바뀌어 후보가 아님
        (["SOMETHING_NEW"], None),
    ],
)
def test_summary_comes_from_reasons(reasons, summary):
    assert improve_summary(reasons) == summary
