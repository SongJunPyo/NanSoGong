"""홈 AI 운영 분석 그래프 흐름 · 프롬프트 테스트 (가짜 Spring · 가짜 작성기). 실제 모델 · 실제 Spring 은 부르지 않는다.

가짜 Spring · 작성기와 계약 예시 값은 tests/home_analysis_fakes.py 에 있다.
출력 검사 규칙 자체는 test_home_analysis_check.py 가 확인한다. 여기서는 그래프가 그 결과로 어디로 가는지를 본다.
"""

import re

import pytest
from langchain_core.exceptions import ModelRefusalError, OutputParserException
from langgraph.checkpoint.memory import InMemorySaver

from app.clients.spring import SpringRejected
from app.graphs.home_analysis import (
    MAX_REVISIONS,
    MISSING_LABELS,
    LlmHomeAnalysisWriter,
    build_home_analysis_graph,
    build_prompt,
)
from app.graphs.sales_analysis import AnalysisGenerationError, AnalysisOutcome
from app.jobs.handlers import HomeAnalysisHandler, JobStart
from app.models.home_analysis import HomeAnalysisDraft
from app.models.job import JobErrorCode, JobStatus
from tests.home_analysis_fakes import (
    BAD_NUMBER,
    BAD_NUMBER_PROBLEMS,
    BUSINESS_DATE,
    CONTEXT,
    CONTRACTS,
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


def test_repeated_conflict_is_saved_once_without_writing_again():
    # 같은 충돌이 두 번 나와도 다시 쓰게 하지 않는다 (하루 한 번 자동 분석이 이것 때문에 실패하지 않게). 앞의 것만 저장한다
    duplicate = conflict("DUPLICATE", suggestion_id=123, related=124)
    swapped = {**conflict("DUPLICATE", suggestion_id=124, related=123), "reason": "같은 겹침을 다르게 쓴 문장"}
    spring, writer = FakeSpring(), FakeWriter([draft(conflicts=[duplicate, swapped, conflict(), conflict()])])

    state = run(spring, writer)

    assert state["outcome"] == AnalysisOutcome.SAVED and state["revisions"] == 0
    assert writer.calls == [(None, None)]
    assert spring.results[0].model_dump(mode="json")["conflicts"] == [duplicate, conflict()]


def test_repeated_conflict_is_removed_from_the_draft_shown_when_writing_again():
    # 다른 문제로 다시 쓸 때 앞 결과에도 같은 충돌은 한 번만 보인다
    repeated = draft(["오늘 매출이 37% 줄었어요"], conflicts=[conflict(), conflict()])
    spring, writer = FakeSpring(), FakeWriter([repeated, GOOD])

    state = run(spring, writer)

    assert state["outcome"] == AnalysisOutcome.SAVED and state["revisions"] == 1
    assert len(writer.calls[1][0].conflicts) == 1 and writer.calls[1][1] == BAD_NUMBER_PROBLEMS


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


# ---------- 작업 입력 → 그래프, 그래프 → 작업 결과 ----------


def test_handler_starts_the_graph_with_the_business_date_of_the_job_input():
    handler = HomeAnalysisHandler(FakeSpring(), FakeWriter([]))

    state = handler.initial_state(JobStart(job_id=7, workflow_key="home-analysis:20261202", input=load("job.input.json")))

    assert state == {"job_id": 7, "business_date": "2026-12-02"}


def test_handler_state_runs_the_graph_to_the_contract_result():
    # 핸들러가 만든 시작 값으로 그래프를 돌리면 계약 예시와 같은 결과가 저장된다 (그래프가 읽는 칸 이름이 맞는지)
    spring = FakeSpring()
    handler = HomeAnalysisHandler(spring, FakeWriter([GOOD]))

    state = handler.build_graph(None).invoke(handler.initial_state(JobStart(1, "home-analysis:20261202", load("job.input.json"))))

    assert handler.result(state).status == JobStatus.SUCCEEDED
    assert spring.results[0].model_dump(mode="json") == load("result.request.json")


@pytest.mark.parametrize(
    ("outcome", "status", "error_code"),
    [
        (AnalysisOutcome.SAVED, JobStatus.SUCCEEDED, None),
        (AnalysisOutcome.GENERATION_FAILED, JobStatus.FAILED, JobErrorCode.GENERATION_FAILED),
        (AnalysisOutcome.VALIDATION_FAILED, JobStatus.FAILED, JobErrorCode.VALIDATION_FAILED),
    ],
)
def test_handler_turns_outcome_into_job_result(outcome, status, error_code):
    result = HomeAnalysisHandler(FakeSpring(), FakeWriter([])).result({"outcome": outcome.value})

    assert (result.status, result.error_code) == (status, error_code)
    assert result.suggestion_id is None                                 # 분석은 제안을 만들지 않는다


def test_handler_refuses_a_graph_that_ended_without_outcome():
    with pytest.raises(ValueError):
        HomeAnalysisHandler(FakeSpring(), FakeWriter([])).result({})


# ---------- 프롬프트 ----------


def test_prompt_shows_todays_data_as_received():
    prompt = build_prompt(CONTEXT)

    assert 'businessDate: "2026-12-02"' in prompt
    assert '"salesChange": {"amount": -458000, "rate": -71.6}' in prompt       # 받은 숫자 · 부호 그대로
    assert '"name": "바닐라 시럽", "status": "NOT_INITIALIZED", "unit": "ML", "estimatedQty": null' in prompt   # 모르는 값은 null
    assert '"supplierName": "서울유업", "status": "SHIPPING", "expectedArrival": "2026-12-03"' in prompt
    assert '"mock": true' in prompt                                     # 목업 날씨인지 알 수 있게
    assert 'upcomingHolidays: [{"date": "2026-12-06", "name": "예시 공휴일"}]' in prompt


def test_prompt_hides_what_must_not_be_written():
    # 문장에 쓰면 출력 검사에 걸리는 것: 번호 칸 · 기준 시각 · 매출 수집 시각(UTC)
    prompt = build_prompt(CONTEXT)

    assert "itemId" not in prompt and "purchaseOrderId" not in prompt and "501" not in prompt
    assert "dataAsOf" not in prompt and "10:40" not in prompt
    assert "syncedUntil" not in prompt and "01:40" not in prompt


def test_prompt_shows_unreadable_data_as_null():
    prompt = build_prompt(context_with(sales=None, weather=None, missing=["SALES_UNAVAILABLE", "WEATHER_UNAVAILABLE"]))

    assert "\nsales: null\n" in prompt and "\nweather: null\n" in prompt
    assert "- SALES_UNAVAILABLE: 매출을 읽지 못함" in prompt


def test_prompt_explains_missing_codes():
    prompt = build_prompt(context_with(missing=["SALES_NOT_RECEIVED", "INVENTORY_NOT_INITIALIZED", "SOMETHING_NEW"]))

    assert "- SALES_NOT_RECEIVED: 오늘 판매 자료를 아직 받지 못함" in prompt
    assert "- INVENTORY_NOT_INITIALIZED: 초기 재고가 없는 품목이 있음" in prompt
    assert "- SOMETHING_NEW\n" in prompt                                # 모르는 코드는 뜻을 짐작하지 않는다


def test_every_missing_code_in_the_contract_has_a_label():
    readme = (CONTRACTS / "README.md").read_text(encoding="utf-8")
    section = readme.split("## 부족한 자료 코드")[1].split("\n## ")[0]

    codes = re.findall(r"^\| `([A-Z_]+)` \|", section, flags=re.MULTILINE)

    assert len(codes) == 8 and set(codes) == set(MISSING_LABELS)


def test_prompt_lists_pending_suggestions_with_status():
    prompt = build_prompt(CONTEXT)

    assert "123 | COUPON | PENDING | 라떼 평일 할인 쿠폰 | 평일 오후 라떼 10% 할인 | 2026-12-01" in prompt
    assert "124 | PURCHASE | NEEDS_FIX | 우유 발주 | 서울유업 우유 12L | 2026-12-02" in prompt


def test_prompt_keeps_each_pending_suggestion_on_one_line():
    suggestion = CONTEXT.pending_suggestions[0].model_copy(update={"title": "라떼\n할인", "summary": None})

    prompt = build_prompt(CONTEXT.model_copy(update={"pending_suggestions": [suggestion]}))

    assert "123 | COUPON | PENDING | 라떼 할인 |  | 2026-12-01" in prompt


def test_prompt_says_none_when_nothing_is_missing_or_pending():
    context = context_with(missing=[]).model_copy(update={"pending_suggestions": []})

    prompt = build_prompt(context)

    assert "부족한 자료\n(없음)" in prompt
    assert prompt.rstrip().endswith("(없음)")                           # 결정 대기 제안


def test_prompt_for_rewriting_shows_previous_output_and_problems():
    first = build_prompt(CONTEXT)
    again = build_prompt(CONTEXT, BAD_NUMBER, BAD_NUMBER_PROBLEMS)

    assert "검사를 통과하지 못했습니다" not in first
    assert "오늘 매출이 37% 줄었어요" in again                          # 방금 쓴 결과
    assert "- 요약 1: 받은 자료에 없는 숫자 37" in again


# ---------- LLM 호출 ----------


class _FakeChatModel:
    """LlmHomeAnalysisWriter 가 쓰는 with_structured_output(...).invoke(...) 만 흉내 낸다."""

    def __init__(self, result):
        self._result = result
        self.prompts: list[str] = []

    def with_structured_output(self, schema, method=None):
        self.schema, self.method = schema, method
        return self

    def invoke(self, prompt):
        self.prompts.append(prompt)
        if isinstance(self._result, Exception):
            raise self._result
        return self._result


class _CutOffError(Exception):
    """회사 SDK 가 따로 던지는 형식 실패 오류 (예: OpenAI 출력 잘림) 대신."""


def test_llm_writer_returns_draft_with_json_schema():
    model = _FakeChatModel(GOOD)

    assert LlmHomeAnalysisWriter(model).write(CONTEXT, BAD_NUMBER, BAD_NUMBER_PROBLEMS) == GOOD
    assert (model.schema, model.method) == (HomeAnalysisDraft, "json_schema")
    assert "받은 자료에 없는 숫자 37" in model.prompts[0]               # 다시 쓸 때 문제를 알려 준다


@pytest.mark.parametrize(
    "result",
    [OutputParserException("깨진 JSON"), None, ValueError("parsed 없음"), ModelRefusalError("거절")],
)
def test_llm_writer_turns_bad_output_into_generation_error(result):
    with pytest.raises(AnalysisGenerationError):
        LlmHomeAnalysisWriter(_FakeChatModel(result)).write(CONTEXT)


def test_llm_writer_treats_provider_format_errors_as_generation_error():
    writer = LlmHomeAnalysisWriter(_FakeChatModel(_CutOffError("max_tokens")), format_errors=(_CutOffError,))

    with pytest.raises(AnalysisGenerationError):
        writer.write(CONTEXT)


def test_llm_writer_lets_network_errors_through_for_retry():
    with pytest.raises(TimeoutError):
        LlmHomeAnalysisWriter(_FakeChatModel(TimeoutError("응답 없음"))).write(CONTEXT)
