"""매출 AI 분석 그래프 흐름 · 프롬프트 테스트 (가짜 Spring · 가짜 작성기). 실제 모델 · 실제 Spring 은 부르지 않는다.

가짜 Spring · 작성기와 계약 예시 값은 tests/sales_analysis_fakes.py 에 있다.
"""

import pytest
from langchain_core.exceptions import ModelRefusalError, OutputParserException
from langgraph.checkpoint.memory import InMemorySaver

from app.clients.spring import SpringRejected
from app.graphs.sales_analysis import (
    ACTION_CATEGORIES,
    MAX_REVISIONS,
    AnalysisGenerationError,
    AnalysisOutcome,
    LlmAnalysisWriter,
    build_prompt,
    build_sales_analysis_graph,
)
from app.jobs.handlers import JobStart, SalesAnalysisHandler
from app.models.job import JobErrorCode, JobStatus
from app.models.sales_analysis import SalesAnalysisContext, SalesAnalysisDraft
from tests.sales_analysis_fakes import (
    BAD_NUMBER,
    BAD_NUMBER_PROBLEMS,
    COMPARE_PERIOD,
    CONTEXT,
    GOOD,
    PERIOD,
    START_INPUT,
    FakeSpring,
    FakeWriter,
    draft,
    load,
    run,
)


def context_with(**sales) -> SalesAnalysisContext:
    """예시 맥락에서 sales 의 일부 칸만 바꾼 맥락."""
    example = load("context.response.json")
    return SalesAnalysisContext.model_validate({**example, "sales": {**example["sales"], **sales}})


# ---------- 저장 ----------


def test_result_is_saved_with_values_from_context_and_job_input():
    spring, writer = FakeSpring(), FakeWriter([GOOD])

    state = run(spring, writer)

    assert state["outcome"] == AnalysisOutcome.SAVED
    assert writer.calls == [(None, None)]                               # 한 번에 통과하면 LLM 은 한 번만 부른다
    saved = spring.results[0].model_dump(mode="json")
    assert set(saved) == set(load("result.request.json"))               # 계약과 같은 칸
    assert saved["dataAsOf"] == "2026-11-04T09:10:00+09:00"             # 맥락 값 글자 그대로
    assert (saved["period"], saved["comparePeriod"]) == (PERIOD, COMPARE_PERIOD)   # 작업 입력의 기간
    assert (saved["causes"], saved["actions"]) == (GOOD.model_dump(mode="json")["causes"], GOOD.model_dump(mode="json")["actions"])


def test_missing_codes_are_copied_from_the_context():
    # 자료 부족: 결과를 그대로 만들고, 부족한 자료 코드를 맥락 그대로 옮긴다 (화면이 안내한다)
    spring = FakeSpring()

    run(spring, FakeWriter([GOOD]))

    assert spring.results[0].missing == ["EXPENSE_UNCONFIRMED", "COMPARE_EXPENSE_UNCONFIRMED"]


def test_nothing_missing_is_saved_as_empty_list():
    spring = FakeSpring(context_with(missing=[]))

    run(spring, FakeWriter([GOOD]))

    assert spring.results[0].missing == []


def test_result_without_compare_period_is_saved_as_null():
    spring = FakeSpring()

    run(spring, FakeWriter([GOOD]), compare_period=None)

    assert spring.results[0].model_dump(mode="json")["comparePeriod"] is None


def test_empty_analysis_is_saved():
    # 쓸 원인 · 제안이 없다는 것도 결과다 (Spring 도 빈 목록을 받는다)
    spring = FakeSpring()

    state = run(spring, FakeWriter([SalesAnalysisDraft(causes=[], actions=[])]))

    assert state["outcome"] == AnalysisOutcome.SAVED and spring.results[0].causes == []


# ---------- 출력 검사 · 다시 쓰기 ----------


def test_number_not_in_the_context_is_written_again():
    spring, writer = FakeSpring(), FakeWriter([BAD_NUMBER, GOOD])

    state = run(spring, writer)

    assert state["outcome"] == AnalysisOutcome.SAVED and state["revisions"] == 1
    assert writer.calls == [(None, None), (BAD_NUMBER, BAD_NUMBER_PROBLEMS)]    # 다시 쓸 때 앞 결과와 문제를 알려 준다
    assert spring.results[0].causes == GOOD.causes                              # 고친 결과만 저장한다


def test_direction_opposite_to_the_data_is_written_again():
    # 맥락의 매출 증감률은 -25.0 이다. 숫자는 맞아도 방향이 반대면 다시 쓰게 한다 (#346)
    reversed_ = draft("매출이 25% 늘었습니다")
    spring, writer = FakeSpring(), FakeWriter([reversed_, GOOD])

    state = run(spring, writer)

    assert state["outcome"] == AnalysisOutcome.SAVED and state["revisions"] == 1
    assert writer.calls[1] == (reversed_, ["원인 1: 증감 방향이 자료와 반대인 숫자 25(자료에서는 줄어든 값)"])
    assert spring.results[0].causes[0].observed == "매출이 25% 줄었습니다"


def test_suggestion_not_in_the_pending_list_is_written_again():
    spring, writer = FakeSpring(), FakeWriter([draft(suggestion_id=999), GOOD])

    run(spring, writer)

    assert writer.calls[1][1] == ["운영 제안 1: 검토 대기 제안 목록에 없는 suggestionId 999"]
    assert spring.results[0].actions[0].suggestion_id == 123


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
    # 없는 작업 · 진행 중인 매출 분석 작업이 아님: 작업 실행기가 SPRING_REJECTED 로 끝낸다. LLM 은 부르지 않는다
    writer = FakeWriter([])

    with pytest.raises(SpringRejected):
        run(FakeSpring(SpringRejected(f"GET ... → {status}")), writer)

    assert writer.calls == []


def test_spring_refusal_of_result_goes_up_to_the_worker():
    with pytest.raises(SpringRejected):
        run(FakeSpring(save_error=SpringRejected("POST ... → 400")), FakeWriter([GOOD]))


def test_running_the_same_job_again_saves_once():
    spring, writer = FakeSpring(), FakeWriter([GOOD])
    graph = build_sales_analysis_graph(spring, writer, checkpointer=InMemorySaver())
    config = {"configurable": {"thread_id": "1"}}

    graph.invoke(dict(START_INPUT), config)
    graph.invoke(dict(START_INPUT), config)                             # 워커가 같은 작업을 다시 받은 경우

    assert len(spring.results) == 1 and spring.context_calls == 1 and len(writer.calls) == 1


# 배포 전 버전(#304 전)이 체크포인트에 남긴 초안: 분류(category)가 없다
OLD_DRAFT = {
    "causes": [{k: v for k, v in c.items() if k != "category"} for c in GOOD.model_dump(mode="json")["causes"]],
    "actions": [{k: v for k, v in a.items() if k != "category"} for a in GOOD.model_dump(mode="json")["actions"]],
}


@pytest.mark.parametrize(
    ("stopped_after", "problems"),
    [
        ("generate", None),                     # 초안을 쓴 직후 멈춤 → 재개하면 check 부터
        ("check", []),                          # 검사를 통과한 직후 멈춤 → 재개하면 save 부터
        ("check", BAD_NUMBER_PROBLEMS),         # 검사에 걸린 직후 멈춤 → 재개하면 다시 쓰기부터
    ],
)
def test_draft_left_by_the_previous_version_is_written_again(stopped_after, problems):
    # 리뷰 #409: 이전 버전 초안을 지금 모델로 읽다가 실패해 같은 단계에서 시도 한도를 다 쓰지 않게, 버리고 새로 쓴다
    spring, writer = FakeSpring(), FakeWriter([GOOD])
    graph = build_sales_analysis_graph(spring, writer, checkpointer=InMemorySaver())
    config = {"configurable": {"thread_id": "1"}}
    left = {**START_INPUT, "context": CONTEXT.model_dump(mode="json"), "revisions": 0, "draft": OLD_DRAFT}
    if problems is not None:
        left["problems"] = problems
    graph.update_state(config, left, as_node=stopped_after)

    state = graph.invoke(None, config)                                  # 워커가 같은 작업을 다시 받아 이어 감

    assert state["outcome"] == AnalysisOutcome.SAVED
    assert writer.calls == [(None, None)]                               # 고칠 초안이 없으니 처음처럼 쓴다
    assert state["revisions"] == 0                                      # 다시 쓰기 횟수에 넣지 않는다
    assert spring.results[0].causes[0].category == "SALES_TREND"        # 새 초안으로 저장


# ---------- 작업 입력 → 그래프, 그래프 → 작업 결과 ----------


def test_handler_starts_the_graph_with_periods_from_the_job_input():
    handler = SalesAnalysisHandler(FakeSpring(), FakeWriter([]))
    job_input = load("job.input.json")

    state = handler.initial_state(JobStart(job_id=7, workflow_key="sales-analysis:…", input=job_input))

    assert state == {
        "job_id": 7,
        "period": {"from": "2026-11-01", "to": "2026-11-30"},
        "compare_period": {"from": "2026-10-01", "to": "2026-10-31"},
        "workflow_request": {"stage": "COMBINED", "actionTypes": [], "diagnosisJobId": None},
    }
    no_compare = handler.initial_state(JobStart(7, "sales-analysis:…", {**job_input, "compareFrom": None, "compareTo": None}))
    assert no_compare["compare_period"] is None


@pytest.mark.parametrize(
    ("outcome", "status", "error_code"),
    [
        (AnalysisOutcome.SAVED, JobStatus.SUCCEEDED, None),
        (AnalysisOutcome.GENERATION_FAILED, JobStatus.FAILED, JobErrorCode.GENERATION_FAILED),
        (AnalysisOutcome.VALIDATION_FAILED, JobStatus.FAILED, JobErrorCode.VALIDATION_FAILED),
    ],
)
def test_handler_turns_outcome_into_job_result(outcome, status, error_code):
    result = SalesAnalysisHandler(FakeSpring(), FakeWriter([])).result({"outcome": outcome.value})

    assert (result.status, result.error_code) == (status, error_code)
    assert result.suggestion_id is None                                 # 분석은 제안을 만들지 않는다


# ---------- 프롬프트 ----------


def test_prompt_shows_figures_as_received():
    prompt = build_prompt(CONTEXT)

    assert 'salesChange: {"salesAmount": {"amount": -5000, "rate": -25.0}' in prompt   # 받은 숫자 · 부호 그대로
    assert '"notReceivedDates": []' in prompt
    assert '"averageOrders": 2.0' in prompt
    assert "09:10" not in prompt                                        # 기준 시각은 보여 주지 않는다 (시 · 분은 검사에 걸린다)


def test_prompt_explains_missing_codes():
    prompt = build_prompt(context_with(missing=["SALES_NOT_RECEIVED", "COMPARE_EXPENSE_UNCONFIRMED", "SOMETHING_NEW"]))

    assert "- SALES_NOT_RECEIVED: 분석 기간에 판매 자료를 받지 못한 날이 있음" in prompt
    assert "- COMPARE_EXPENSE_UNCONFIRMED: 비교 기간에 비용 입력을 확인하지 않은 분류가 있음" in prompt
    assert "- SOMETHING_NEW\n" in prompt                                # 모르는 코드는 뜻을 짐작하지 않는다


def test_prompt_lists_pending_suggestions():
    prompt = build_prompt(CONTEXT)

    assert "123 | COUPON | 평일 오후 라떼 500원 할인 | 한가한 오후 방문을 늘립니다 | 2026-11-04" in prompt


def test_prompt_keeps_each_pending_suggestion_on_one_line():
    suggestion = CONTEXT.pending_suggestions[0].model_copy(update={"title": "라떼\n할인", "summary": None})

    prompt = build_prompt(CONTEXT.model_copy(update={"pending_suggestions": [suggestion]}))

    assert "123 | COUPON | 라떼 할인 |  | 2026-11-04" in prompt


def test_prompt_says_none_when_nothing_is_missing_or_pending():
    context = context_with(missing=[]).model_copy(update={"pending_suggestions": []})

    prompt = build_prompt(context)

    assert "부족한 자료\n(없음)" in prompt
    assert prompt.rstrip().endswith("(없음)")                           # 검토 대기 제안


def test_prompt_limits_staff_cut_suggestions_to_payroll_evidence():
    # #304: 근거 없는 인력 감축 제안을 막는다. 문장의 뜻은 코드로 검사하지 않고 프롬프트로만 막는다
    prompt = build_prompt(CONTEXT)

    # 분류별 증감은 맥락에 없어 계산이 필요하므로 비중만, 미확인 금액은 빼고, 원인 설명(POSSIBLE)에만
    assert "확인된(confirmed: true) 인건비(PAYROLL)가 0원보다 클 때만, 그 비중(share)을 근거로 POSSIBLE 에" in prompt
    assert "줄일 인원 · 시간 · 금액을 정하지 않습니다" in prompt
    # 운영 제안에는 맞는 type 이 없다 (REVIEW 는 자료 보완 화면으로 이어진다)
    assert "인력(인원 · 근무 시간) 이야기는 운영 제안에 쓰지 않습니다" in prompt
    assert "PAYROLL 인건비" in prompt                                   # 비용 분류 코드의 뜻 (자료 읽는 법)


def test_prompt_tells_the_category_rules_the_check_uses():
    # #304: 검사(ACTION_CATEGORIES)와 프롬프트의 type → 분류 짝이 어긋나면 LLM 이 매번 다시 써야 한다
    prompt = build_prompt(CONTEXT)

    for type_, category in ACTION_CATEGORIES.items():
        assert f"{type_} → {category}" in prompt
    assert "자금 흐름(입출금)은 받은 자료가 없으므로 쓰지 않습니다" in prompt     # CASH_FLOW 는 모델도 받지 않는다


def test_prompt_without_compare_period_shows_null():
    prompt = build_prompt(context_with(comparePeriod=None, compareSales=None, salesChange=None, compareProfit=None, profitChange=None))

    assert "comparePeriod: null" in prompt and "salesChange: null" in prompt


def test_prompt_for_rewriting_shows_previous_output_and_problems():
    first = build_prompt(CONTEXT)
    again = build_prompt(CONTEXT, BAD_NUMBER, BAD_NUMBER_PROBLEMS)

    assert "검사를 통과하지 못했습니다" not in first
    assert "매출이 12% 줄었습니다" in again                             # 방금 쓴 결과
    assert "- 원인 1: 받은 자료에 없는 숫자 12" in again


# ---------- LLM 호출 ----------


class _FakeChatModel:
    """LlmAnalysisWriter 가 쓰는 with_structured_output(...).invoke(...) 만 흉내 낸다."""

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

    assert LlmAnalysisWriter(model).write(CONTEXT, BAD_NUMBER, BAD_NUMBER_PROBLEMS) == GOOD
    assert (model.schema, model.method) == (SalesAnalysisDraft, "json_schema")
    assert "받은 자료에 없는 숫자 12" in model.prompts[0]               # 다시 쓸 때 문제를 알려 준다


@pytest.mark.parametrize(
    "result",
    [OutputParserException("깨진 JSON"), None, ValueError("parsed 없음"), ModelRefusalError("거절")],
)
def test_llm_writer_turns_bad_output_into_generation_error(result):
    with pytest.raises(AnalysisGenerationError):
        LlmAnalysisWriter(_FakeChatModel(result)).write(CONTEXT)


def test_llm_writer_treats_provider_format_errors_as_generation_error():
    writer = LlmAnalysisWriter(_FakeChatModel(_CutOffError("max_tokens")), format_errors=(_CutOffError,))

    with pytest.raises(AnalysisGenerationError):
        writer.write(CONTEXT)


def test_llm_writer_lets_network_errors_through_for_retry():
    with pytest.raises(TimeoutError):
        LlmAnalysisWriter(_FakeChatModel(TimeoutError("응답 없음"))).write(CONTEXT)
