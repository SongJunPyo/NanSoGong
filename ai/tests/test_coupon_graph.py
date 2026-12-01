"""쿠폰 제안 그래프 흐름 테스트 (가짜 Spring · 가짜 작성기). 실제 모델 · 실제 Spring 은 부르지 않는다.

가짜 Spring 은 계약 예시(contracts/coupon-suggest/)를 그대로 돌려준다. 실제 Spring 과의 연결은 #170 에서 확인한다.
"""

import json
from datetime import date, datetime
from pathlib import Path

import pytest
from langchain_core.exceptions import ModelRefusalError, OutputParserException
from langgraph.checkpoint.memory import InMemorySaver

from app.graphs.coupon import (
    HELD_TITLE,
    MAX_REVISIONS,
    ConditionGenerationError,
    CouponOutcome,
    LlmConditionWriter,
    build_coupon_graph,
    build_prompt,
)
from app.models.coupon import CouponCondition, CouponContext, CouponValidation, WeekdaySales
from app.models.job import JobReport
from app.models.suggestion import SavedSuggestion, SuggestionSave

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "coupon-suggest"


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


CONTEXT = CouponContext.model_validate(load("context.response.json"))
CONDITION = CouponCondition.model_validate(load("validate.request.json"))
VALID = CouponValidation.model_validate(load("validate.valid.response.json"))
INVALID = CouponValidation.model_validate(load("validate.invalid.response.json"))

PRECHECK_ISSUES = [{"code": "NO_COUPON_SETTINGS", "menuId": None, "message": "쿠폰 운영 설정을 먼저 저장해 주세요"}]
BLOCKED_CONTEXT = CouponContext.model_validate(
    {**load("context.response.json"), "precheck": {"ok": False, "issues": PRECHECK_ISSUES}}
)

START_INPUT = {"job_id": 1, "workflow_key": "coupon:store:1"}


class FakeSpring:
    """validations 에 넣은 검증 결과를 차례로 돌려주고, 받은 검증 · 저장 요청을 기록한다."""

    def __init__(self, validations: list[CouponValidation], context: CouponContext = CONTEXT):
        self._context = context
        self._validations = list(validations)
        self.validated: list[CouponCondition] = []
        self.saved: list[SuggestionSave] = []
        self.reports: list[tuple[int, JobReport]] = []      # 워커 테스트용 진행 보고 기록

    def report(self, job_id: int, report: JobReport) -> None:
        self.reports.append((job_id, report))

    def get_coupon_context(self, job_id: int) -> CouponContext:
        return self._context

    def validate_coupon(self, job_id: int, condition: CouponCondition) -> CouponValidation:
        self.validated.append(condition)
        return self._validations.pop(0)

    def save_suggestion(self, job_id: int, suggestion: SuggestionSave) -> SavedSuggestion:
        self.saved.append(suggestion)
        return SavedSuggestion(suggestion_id=500, version=1)


class FakeWriter:
    """conditions 에 넣은 조건을 차례로 돌려준다. 예외를 넣어 두면 그 차례에 던진다.

    받은 수정 요청(직전 조건 · 검증 결과)을 기록한다.
    """

    def __init__(self, conditions: list[CouponCondition | Exception]):
        self._conditions = list(conditions)
        self.calls = 0
        self.feedbacks: list[tuple[CouponCondition | None, CouponValidation | None]] = []

    def write(self, context, previous=None, validation=None, today=None) -> CouponCondition:
        self.calls += 1
        self.feedbacks.append((previous, validation))
        result = self._conditions.pop(0)
        if isinstance(result, Exception):
            raise result
        return result


def run(spring: FakeSpring, writer: FakeWriter) -> dict:
    return build_coupon_graph(spring, writer).invoke(dict(START_INPUT))


def test_valid_condition_is_saved_as_pending():
    spring, writer = FakeSpring([VALID]), FakeWriter([CONDITION])

    result = run(spring, writer)

    assert result["outcome"] == CouponOutcome.SAVED
    assert result["suggestion_id"] == 500
    assert spring.validated == [CONDITION]
    assert len(spring.saved) == 1
    saved = spring.saved[0]
    assert (saved.suggestion_type, saved.status, saved.workflow_key) == ("COUPON", "PENDING", "coupon:store:1")
    assert saved.title == CONDITION.name and saved.summary == CONDITION.reason
    assert saved.payload == load("validate.request.json")              # 검증에 보낸 조건 그대로 (camelCase)
    assert saved.evidence == {
        "stage": None,
        "issues": [],
        "validation": VALID.model_dump(mode="json"),                    # 숫자는 Spring 이 계산한 값 그대로
        "revisions": 0,
    }
    context = saved.generation_context
    assert context["jobId"] == 1 and context["graphVersion"] == "coupon-suggest/1"
    assert datetime.fromisoformat(context["generatedAt"]).tzinfo is not None   # 기준 시각은 offset 포함


def test_precheck_failure_is_held_without_calling_the_model():
    spring, writer = FakeSpring([], context=BLOCKED_CONTEXT), FakeWriter([])

    result = run(spring, writer)

    assert result["outcome"] == CouponOutcome.HELD
    assert writer.calls == 0 and spring.validated == []                 # LLM · 검증을 부르지 않는다
    saved = spring.saved[0]
    assert (saved.suggestion_type, saved.status, saved.title) == ("COUPON", "NEEDS_FIX", HELD_TITLE)
    assert saved.payload == {}
    assert saved.evidence == {"stage": "PRECHECK", "issues": PRECHECK_ISSUES, "validation": None, "revisions": 0}


FIXED = CONDITION.model_copy(update={"name": "평일 오후 라떼 300원 할인"})


def with_limit(limit: int) -> CouponContext:
    settings = CONTEXT.coupon_settings.model_copy(update={"readjust_limit": limit})
    return CONTEXT.model_copy(update={"coupon_settings": settings})


def test_invalid_condition_is_revised_with_feedback_then_saved():
    spring, writer = FakeSpring([INVALID, VALID]), FakeWriter([CONDITION, FIXED])

    result = run(spring, writer)

    assert result["outcome"] == CouponOutcome.SAVED
    assert writer.feedbacks[0] == (None, None)                          # 첫 조건은 피드백 없이
    assert writer.feedbacks[1] == (CONDITION, INVALID)                  # 수정 때는 직전 조건과 실패 사유를 받는다
    saved = spring.saved[0]
    assert saved.status == "PENDING" and saved.title == FIXED.name
    assert saved.evidence["revisions"] == 1 and saved.generation_context["revisions"] == 1


def test_held_after_using_all_revisions_and_never_pending():
    spring = FakeSpring([INVALID] * (MAX_REVISIONS + 1), context=with_limit(MAX_REVISIONS))
    writer = FakeWriter([CONDITION] * (MAX_REVISIONS + 1))

    result = run(spring, writer)

    assert result["outcome"] == CouponOutcome.HELD
    assert len(spring.validated) == MAX_REVISIONS + 1                   # 처음 1번 + 수정 2번
    saved = spring.saved[0]
    assert saved.status == "NEEDS_FIX" and saved.evidence["stage"] == "VALIDATION"
    assert saved.evidence["revisions"] == MAX_REVISIONS
    assert saved.evidence["issues"] == INVALID.model_dump(mode="json")["issues"]   # Spring 이 준 사유 그대로
    assert saved.payload["name"] == CONDITION.name                      # 마지막 조건은 남긴다
    assert saved.title == CONDITION.name                                # 검증 보류는 쿠폰 이름 (사전 점검 보류만 HELD_TITLE)


def test_owner_limit_lower_than_code_max_is_used():
    spring = FakeSpring([INVALID, INVALID], context=with_limit(1))
    writer = FakeWriter([CONDITION, CONDITION])

    run(spring, writer)

    assert len(spring.validated) == 2                                   # 설정 한도 1 → 한 번만 고친다
    assert spring.saved[0].evidence["revisions"] == 1


def issues_only(*codes: str) -> CouponValidation:
    issues = [{"code": code, "menuId": None, "message": f"{code} 문장"} for code in codes]
    return CouponValidation.model_validate({"valid": False, "issues": issues, "calculated": None})


def test_unfixable_failure_is_held_without_revising():
    spring, writer = FakeSpring([issues_only("NO_COUPON_SETTINGS")]), FakeWriter([CONDITION])

    result = run(spring, writer)

    assert result["outcome"] == CouponOutcome.HELD
    assert writer.calls == 1 and len(spring.validated) == 1                 # 설정이 없는 건 AI 가 고칠 수 없다
    assert spring.saved[0].evidence["revisions"] == 0


def test_budget_unknown_is_still_revised():
    # 예산 확인은 운영 시작 달 기준이라, 시작일을 다음 달로 옮기면 풀릴 수 있다
    spring = FakeSpring([issues_only("BUDGET_UNKNOWN"), VALID])
    writer = FakeWriter([CONDITION, FIXED])

    assert run(spring, writer)["outcome"] == CouponOutcome.SAVED
    assert writer.calls == 2


def test_fixable_issue_next_to_unfixable_one_is_revised():
    spring = FakeSpring([issues_only("NO_COUPON_SETTINGS", "LOW_MARGIN"), VALID])
    writer = FakeWriter([CONDITION, FIXED])

    run(spring, writer)

    assert writer.calls == 2


def test_code_max_caps_a_higher_setting():
    spring = FakeSpring([INVALID] * 3, context=with_limit(5))           # Spring 이 잘못 줘도 코드 최대값까지만
    writer = FakeWriter([CONDITION] * 3)

    run(spring, writer)

    assert len(spring.validated) == MAX_REVISIONS + 1


def test_first_format_error_fails_without_saving():
    spring, writer = FakeSpring([]), FakeWriter([ConditionGenerationError("형식 오류")])

    result = run(spring, writer)

    assert result["outcome"] == CouponOutcome.GENERATION_FAILED
    assert spring.validated == [] and spring.saved == []


def test_format_error_while_revising_holds_last_condition():
    spring = FakeSpring([INVALID])
    writer = FakeWriter([CONDITION, ConditionGenerationError("형식 오류")])

    result = run(spring, writer)

    assert result["outcome"] == CouponOutcome.HELD
    saved = spring.saved[0]
    assert saved.status == "NEEDS_FIX" and saved.evidence["stage"] == "VALIDATION"
    assert saved.payload == CONDITION.model_dump(mode="json")           # 직전에 검증한 조건과 사유를 남긴다
    assert saved.evidence["validation"] == INVALID.model_dump(mode="json")
    assert saved.evidence["revisions"] == 0


def test_running_the_same_job_again_saves_once():
    spring, writer = FakeSpring([VALID]), FakeWriter([CONDITION])
    graph = build_coupon_graph(spring, writer, checkpointer=InMemorySaver())
    config = {"configurable": {"thread_id": "1"}}

    graph.invoke(dict(START_INPUT), config)
    graph.invoke(dict(START_INPUT), config)                             # 워커가 같은 작업을 다시 받은 경우

    assert len(spring.saved) == 1 and writer.calls == 1


def test_status_is_left_out_of_json_unless_set():
    recipe = SuggestionSave(workflow_key="MENU:1", suggestion_type="MENU", title="딸기라떼 레시피 초안", payload={}, evidence={})

    assert "status" not in recipe.model_dump(mode="json")               # 레시피 · 신메뉴 저장 요청은 그대로다
    assert recipe.model_copy(update={"status": "NEEDS_FIX"}).model_dump(mode="json")["status"] == "NEEDS_FIX"


# ---------- 프롬프트 ----------


def test_prompt_shows_caps_and_unknowns_instead_of_zero():
    prompt = build_prompt(CONTEXT, today=date(2026, 12, 1))

    assert "기준 날짜: 2026-12-01" in prompt
    assert "OFF_PEAK_SALES" in prompt and "한가한 시간대 매출" in prompt
    assert "10 | 카페라떼 | 커피 | 4,500원 | 1,575원 | 240개 | " in prompt     # 할인 상한은 Spring 이 준 값 그대로
    assert "13 | 딸기라떼 | 커피 | 5,500원 | 모름 | 모름 | " in prompt         # 원가 · 판매를 모르면 0 이 아니라 모름
    assert "12 | 아메리카노 | 커피 | 4,000원 | 1,550원 | 610개 | 제외" in prompt
    assert "월 예산: 100,000원 (이번 달 2026-12 남은 예산: 70,000원)" in prompt
    assert "제외 시간대: 12:00~13:00" in prompt
    assert "14시 | 18 | 81,000원" in prompt
    assert "요일별 판매 (2026-11-03 ~ 2026-11-30, 요일 | 주문 수 | 매출)\n(자료 없음)" in prompt   # 첫 버전은 요일별이 null
    assert "일만 받은 일부 자료" not in prompt                               # 28일을 모두 받았다
    assert "주말 아침 아메리카노 | 2026-12-05 ~ 2026-12-06 | 아메리카노 | SAT, SUN | 08:00~11:00" in prompt
    assert "1350" not in prompt and "1,350" not in prompt                   # 원가 원본은 보내지 않는다
    assert "이전 조건" not in prompt                                         # 첫 조건에는 수정 요청이 없다


def test_prompt_says_no_data_when_breakdown_is_missing():
    context = CONTEXT.model_copy(update={"sales_by_hour": None, "sales_by_weekday": None})

    prompt = build_prompt(context, today=date(2026, 12, 1))

    assert "시간대별 판매 (2026-11-03 ~ 2026-11-30, 시 | 주문 수 | 매출)\n(자료 없음)" in prompt
    assert "요일별 판매 (2026-11-03 ~ 2026-11-30, 요일 | 주문 수 | 매출)\n(자료 없음)" in prompt


def test_prompt_shows_weekday_sales_when_provided():
    rows = [WeekdaySales(day_of_week="SAT", orders=192, sales_amount=873600)]

    prompt = build_prompt(CONTEXT.model_copy(update={"sales_by_weekday": rows}), today=date(2026, 12, 1))

    assert "SAT | 192 | 873,600원" in prompt


def test_prompt_treats_empty_coupon_menus_as_whole_store():
    coupon = CONTEXT.active_coupons[0].model_copy(update={"menu_ids": [], "days_of_week": [], "time_ranges": []})
    context = CONTEXT.model_copy(update={"active_coupons": [coupon]})

    assert "| 전체 메뉴 | 매일 | 종일" in build_prompt(context, today=date(2026, 12, 1))


def test_prompt_marks_coupon_with_unknown_menus():
    coupon = CONTEXT.active_coupons[0].model_copy(update={"menu_ids": None})   # 예전 쿠폰이 "디저트 전체"처럼 글로만 적음
    context = CONTEXT.model_copy(update={"active_coupons": [coupon]})

    assert "| 대상 불명 | SAT, SUN |" in build_prompt(context, today=date(2026, 12, 1))


def test_prompt_marks_coupon_menu_missing_from_menu_list():
    coupon = CONTEXT.active_coupons[0].model_copy(update={"menu_ids": [15]})   # 판매 중지 등으로 메뉴 목록에 없음
    context = CONTEXT.model_copy(update={"active_coupons": [coupon]})

    assert "| 메뉴 15(목록에 없음) |" in build_prompt(context, today=date(2026, 12, 1))


def test_prompt_suggests_next_month_when_this_month_budget_is_unknown():
    budget = CONTEXT.budget.model_copy(update={"used_amount": None, "remaining_amount": None})

    prompt = build_prompt(CONTEXT.model_copy(update={"budget": budget}), today=date(2026, 12, 1))

    assert "이번 달 2026-12 남은 예산: 계산 불가 (" in prompt and "다음 달 시작을 고려" in prompt


def test_prompt_marks_zero_cap_and_partial_sales():
    menus = [CONTEXT.menus[0].model_copy(update={"max_unit_discount": 0}), *CONTEXT.menus[1:]]   # 마진이 없는 메뉴
    period = CONTEXT.sales_period.model_copy(update={"received_days": 20})
    context = CONTEXT.model_copy(update={"menus": menus, "sales_period": period})

    prompt = build_prompt(context, today=date(2026, 12, 1))

    assert "10 | 카페라떼 | 커피 | 4,500원 | 0원 (할인 불가) | " in prompt
    assert "메뉴 (판매 수량 기간: 2026-11-03 ~ 2026-11-30, 28일 중 20일만 받은 일부 자료 /" in prompt   # 판매 수량 옆에서도 보인다


def test_revise_prompt_includes_previous_condition_and_spring_messages():
    prompt = build_prompt(CONTEXT, previous=CONDITION, validation=INVALID, today=date(2026, 12, 1))

    assert "이전 조건" in prompt and CONDITION.name in prompt
    assert "- LOW_MARGIN (카페라떼): 카페라떼는 1개에 1575원까지만 할인할 수 있어요 (마진의 절반)" in prompt
    assert "- OVER_BUDGET: " in prompt                                      # 메뉴와 무관한 사유는 메뉴 이름 없이
    assert "- 휘낭시에: 1개 할인액 3,500원" in prompt                        # Spring 이 계산한 숫자로 고칠 방향을 잡는다
    assert "- 최대 할인 부담: 105,000원" in prompt
    assert "- 예산에서 최대 할인 부담을 뺀 금액: -35,000원" in prompt


# ---------- 실제 LLM 연결부 (모델은 가짜) ----------


class _FakeChatModel:
    """LlmConditionWriter 가 쓰는 with_structured_output(...).invoke(...) 만 흉내 낸다."""

    def __init__(self, result):
        self._result = result

    def with_structured_output(self, schema, method=None):
        self.schema, self.method = schema, method
        return self

    def invoke(self, prompt):
        if isinstance(self._result, Exception):
            raise self._result
        return self._result


class _CutOffError(Exception):
    """회사 SDK 가 따로 던지는 형식 실패 오류 (예: OpenAI 출력 잘림) 대신."""


def test_llm_writer_returns_condition_with_json_schema():
    model = _FakeChatModel(CONDITION)

    assert LlmConditionWriter(model).write(CONTEXT, today=date(2026, 12, 1)) == CONDITION
    assert (model.schema, model.method) == (CouponCondition, "json_schema")


@pytest.mark.parametrize(
    "result",
    [OutputParserException("깨진 JSON"), None, ValueError("parsed 없음"), ModelRefusalError("거절")],
)
def test_llm_writer_turns_bad_output_into_generation_error(result):
    with pytest.raises(ConditionGenerationError):
        LlmConditionWriter(_FakeChatModel(result)).write(CONTEXT)


def test_llm_writer_treats_provider_format_errors_as_generation_error():
    writer = LlmConditionWriter(_FakeChatModel(_CutOffError("max_tokens")), format_errors=(_CutOffError,))

    with pytest.raises(ConditionGenerationError):
        writer.write(CONTEXT)


def test_llm_writer_lets_network_errors_through_for_retry():
    with pytest.raises(TimeoutError):
        LlmConditionWriter(_FakeChatModel(TimeoutError("응답 없음"))).write(CONTEXT)
