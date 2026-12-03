"""쿠폰 제안 테스트용 가짜 Spring · 가짜 작성기와 계약 예시 값. 네트워크 · 과금 없이 그래프를 돌린다.

가짜 Spring 은 계약 예시(contracts/coupon-suggest/)를 그대로 돌려준다.
"""

import json
from pathlib import Path

from app.graphs.coupon import build_coupon_graph
from app.models.coupon import CouponCondition, CouponContext, CouponValidation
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
        self.requests: list[str | None] = []     # 재생성 요청 문구 (#195). 처음 추천이면 None

    def write(self, context, previous=None, validation=None, today=None, request=None) -> CouponCondition:
        self.calls += 1
        self.feedbacks.append((previous, validation))
        self.requests.append(request)
        result = self._conditions.pop(0)
        if isinstance(result, Exception):
            raise result
        return result


def run(spring: FakeSpring, writer: FakeWriter) -> dict:
    return build_coupon_graph(spring, writer).invoke(dict(START_INPUT))
