"""홈 AI 운영 분석 그래프 흐름 테스트 (가짜 Spring · 가짜 작성기). 실제 모델 · 실제 Spring 은 부르지 않는다.

가짜 Spring · 작성기와 계약 예시 값은 tests/home_analysis_fakes.py 에 있다.
출력 검사 규칙 자체는 test_home_analysis_check.py 가 확인한다. 여기서는 그래프가 그 결과로 어디로 가는지를 본다.
"""

import pytest
from langgraph.checkpoint.memory import InMemorySaver

from app.clients.spring import SpringRejected
from app.graphs.home_analysis import MAX_REVISIONS, build_home_analysis_graph
from app.graphs.sales_analysis import AnalysisGenerationError, AnalysisOutcome
from tests.home_analysis_fakes import (
    BAD_NUMBER,
    BAD_NUMBER_PROBLEMS,
    BUSINESS_DATE,
    GOOD,
    START_INPUT,
    FakeSpring,
    FakeWriter,
    conflict,
    context_with,
    draft,
    load,
    run,
)

# ---------- 저장 ----------


def test_result_is_saved_like_the_contract_example():
    spring, writer = FakeSpring(), FakeWriter([GOOD])

    state = run(spring, writer)

    assert state["outcome"] == AnalysisOutcome.SAVED
    assert writer.calls == [(None, None)]                               # 한 번에 통과하면 쓰는 쪽은 한 번만 부른다
    # 요약 · 처리할 일 · 제안 충돌은 쓴 그대로, 기준 시각 · 부족한 자료는 맥락 값, 기준 날짜는 작업 입력 값
    assert spring.results[0].model_dump(mode="json") == load("result.request.json")


def test_business_date_comes_from_the_job_input():
    # 자정을 넘겨 끝나도 시작한 날짜를 쓴다 (Spring 이 작업 입력의 날짜와 대조한다)
    spring = FakeSpring()

    run(spring, FakeWriter([GOOD]), business_date="2026-12-01")

    saved = spring.results[0].model_dump(mode="json")
    assert saved["businessDate"] == "2026-12-01" and BUSINESS_DATE != "2026-12-01"
    assert saved["dataAsOf"] == "2026-12-02T10:40:00+09:00"             # 맥락 값 글자 그대로


def test_unreadable_data_is_passed_as_null_and_missing_codes_are_copied():
    # 데이터 미수신: 매출을 읽지 못해도 분석을 만들고, 부족한 자료 코드를 맥락 그대로 옮긴다 (화면이 안내한다)
    missing = ["SALES_UNAVAILABLE", "INVENTORY_NOT_INITIALIZED"]
    spring, writer = FakeSpring(context_with(sales=None, missing=missing)), FakeWriter([GOOD])

    state = run(spring, writer)

    assert state["outcome"] == AnalysisOutcome.SAVED
    assert writer.contexts[0].home.sales is None                        # null 을 0 으로 바꾸지 않는다
    assert spring.results[0].missing == missing


def test_nothing_missing_is_saved_as_empty_list():
    spring = FakeSpring(context_with(missing=[]))

    run(spring, FakeWriter([GOOD]))

    assert spring.results[0].missing == []


def test_summary_without_tasks_or_conflicts_is_saved():
    # 처리할 일 · 충돌이 없다는 것도 결과다 (Spring 도 빈 목록을 받는다)
    spring = FakeSpring()

    state = run(spring, FakeWriter([draft()]))

    assert state["outcome"] == AnalysisOutcome.SAVED
    assert (spring.results[0].tasks, spring.results[0].conflicts) == ([], [])


# ---------- 제안 충돌 ----------


def test_conflict_between_pending_suggestions_is_saved():
    # 충돌 표시는 승인을 막지 않는다. 결정 대기 제안 번호만 가리키면 그대로 저장한다
    duplicate = conflict("DUPLICATE", suggestion_id=123, related=124)
    spring = FakeSpring()

    state = run(spring, FakeWriter([draft(conflicts=[conflict(), duplicate])]))

    assert state["outcome"] == AnalysisOutcome.SAVED
    saved = spring.results[0].model_dump(mode="json")["conflicts"]
    assert saved == [conflict(), duplicate]


def test_conflict_pointing_outside_the_pending_list_is_written_again():
    spring, writer = FakeSpring(), FakeWriter([draft(conflicts=[conflict(suggestion_id=999)]), GOOD])

    state = run(spring, writer)

    assert state["outcome"] == AnalysisOutcome.SAVED and state["revisions"] == 1
    assert writer.calls[1][1] == ["제안 충돌 1: 결정 대기 제안 목록에 없는 suggestionId 999"]
    assert spring.results[0].conflicts[0].suggestion_id == 123         # 고친 결과만 저장한다


# ---------- 출력 검사 · 다시 쓰기 ----------


def test_number_not_in_the_context_is_written_again():
    spring, writer = FakeSpring(), FakeWriter([BAD_NUMBER, GOOD])

    state = run(spring, writer)

    assert state["outcome"] == AnalysisOutcome.SAVED and state["revisions"] == 1
    assert writer.calls == [(None, None), (BAD_NUMBER, BAD_NUMBER_PROBLEMS)]    # 다시 쓸 때 앞 결과와 문제를 알려 준다
    assert spring.results[0].summary == GOOD.summary


def test_output_still_wrong_after_the_limit_fails_without_saving():
    spring, writer = FakeSpring(), FakeWriter([BAD_NUMBER] * (MAX_REVISIONS + 1))

    state = run(spring, writer)

    assert state["outcome"] == AnalysisOutcome.VALIDATION_FAILED
    assert len(writer.calls) == MAX_REVISIONS + 1                       # 처음 1번 + 다시 쓰기 한도. 더 부르지 않는다
    assert spring.results == []                                         # 맥락에 없는 숫자가 있는 결과는 저장하지 않는다


def test_first_format_error_fails_without_saving():
    spring = FakeSpring()

    state = run(spring, FakeWriter([AnalysisGenerationError("깨진 JSON")]))

    assert state["outcome"] == AnalysisOutcome.GENERATION_FAILED
    assert spring.results == []


def test_format_error_while_rewriting_fails_without_saving():
    # 앞 결과는 검사에 걸린 것이라 대신 저장하지 않는다
    spring = FakeSpring()

    state = run(spring, FakeWriter([BAD_NUMBER, AnalysisGenerationError("깨진 JSON")]))

    assert state["outcome"] == AnalysisOutcome.GENERATION_FAILED
    assert spring.results == []


# ---------- Spring 거절 · 다시 실행 ----------


@pytest.mark.parametrize("status", [404, 409])
def test_spring_refusal_of_context_goes_up_to_the_worker(status):
    # 없는 작업 · 진행 중인 홈 분석 작업이 아님: 작업 실행기가 SPRING_REJECTED 로 끝낸다. 쓰는 쪽은 부르지 않는다
    writer = FakeWriter([])

    with pytest.raises(SpringRejected):
        run(FakeSpring(SpringRejected(f"GET ... → {status}")), writer)

    assert writer.calls == []


def test_spring_refusal_of_result_goes_up_to_the_worker():
    with pytest.raises(SpringRejected):
        run(FakeSpring(save_error=SpringRejected("POST ... → 400")), FakeWriter([GOOD]))


def test_running_the_same_job_again_saves_once():
    spring, writer = FakeSpring(), FakeWriter([GOOD])
    graph = build_home_analysis_graph(spring, writer, checkpointer=InMemorySaver())
    config = {"configurable": {"thread_id": "1"}}

    graph.invoke(dict(START_INPUT), config)
    graph.invoke(dict(START_INPUT), config)                             # 워커가 같은 작업을 다시 받은 경우

    assert len(spring.results) == 1 and spring.context_calls == 1 and len(writer.calls) == 1
