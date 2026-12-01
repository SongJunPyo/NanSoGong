"""쿠폰 제안 그래프 흐름 테스트 (가짜 Spring · 가짜 작성기). 실제 모델 · 실제 Spring 은 부르지 않는다.

가짜 Spring 은 계약 예시(contracts/coupon-suggest/)를 그대로 돌려준다. 실제 Spring 과의 연결은 #170 에서 확인한다.
"""

import json
from datetime import datetime
from pathlib import Path

from langgraph.checkpoint.memory import InMemorySaver

from app.graphs.coupon import (
    HELD_TITLE,
    MAX_REVISIONS,
    ConditionGenerationError,
    CouponOutcome,
    build_coupon_graph,
)
from app.models.coupon import CouponCondition, CouponContext, CouponValidation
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

    def write(self, context, previous=None, validation=None) -> CouponCondition:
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
