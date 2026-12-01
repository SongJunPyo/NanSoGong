"""쿠폰 제안 그래프 흐름 테스트 (가짜 Spring · 가짜 작성기). 실제 모델 · 실제 Spring 은 부르지 않는다.

가짜 Spring 은 계약 예시(contracts/coupon-suggest/)를 그대로 돌려준다. 실제 Spring 과의 연결은 #170 에서 확인한다.
"""

import json
from datetime import datetime
from pathlib import Path

from app.graphs.coupon import HELD_TITLE, CouponOutcome, build_coupon_graph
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
    """conditions 에 넣은 조건을 차례로 돌려주고, 불린 횟수를 센다."""

    def __init__(self, conditions: list[CouponCondition]):
        self._conditions = list(conditions)
        self.calls = 0

    def write(self, context, previous=None, validation=None) -> CouponCondition:
        self.calls += 1
        return self._conditions.pop(0)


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


def test_invalid_condition_is_never_saved_as_pending():
    spring, writer = FakeSpring([INVALID]), FakeWriter([CONDITION])

    result = run(spring, writer)

    assert result["outcome"] == CouponOutcome.HELD
    saved = spring.saved[0]
    assert saved.status == "NEEDS_FIX"
    assert saved.evidence["stage"] == "VALIDATION"
    assert saved.evidence["issues"] == INVALID.model_dump(mode="json")["issues"]   # Spring 이 준 사유 그대로
    assert saved.payload["name"] == CONDITION.name                      # 마지막 조건은 남긴다


def test_status_is_left_out_of_json_unless_set():
    recipe = SuggestionSave(workflow_key="MENU:1", suggestion_type="MENU", title="딸기라떼 레시피 초안", payload={}, evidence={})

    assert "status" not in recipe.model_dump(mode="json")               # 레시피 · 신메뉴 저장 요청은 그대로다
    assert recipe.model_copy(update={"status": "NEEDS_FIX"}).model_dump(mode="json")["status"] == "NEEDS_FIX"
