"""매출 AI 원인 분석 · 운영 제안 (#297, 작업 OPERATIONS_ANALYSIS · scope SALES) 에서 주고받는 데이터 모양.

예시 JSON: contracts/sales-analysis/ (Java SalesAnalysisContractTest · Python test_sales_analysis_contracts.py 가 같은 파일을 읽는다).
- 숫자(매출 · 비용 · 증감률)는 모두 Spring 이 계산해 맥락으로 준다. Python 은 계산하지 않고 LLM 에 보여 주기만 한다
- LLM 이 쓰는 것은 causes · actions 뿐이다 (SalesAnalysisDraft). 기준 시각 · 기간 · 부족한 자료는 코드가 채운다
- 결과는 제안(suggestion)이 아니라 ai_job.result 에 저장된다 (POST …/analysis-result)
"""

from datetime import date
from typing import Annotated, Any, Literal

from pydantic import Field, StringConstraints, model_validator

from app.models.base import CamelModel

# Spring AgentSalesAnalysisResult 와 같은 한도 (넘으면 400)
MAX_CAUSES = 5
MAX_ACTIONS = 5


def _text(max_length: int):
    """앞뒤 공백을 뗀 1 ~ max_length 자 글 (Spring @NotBlank · @Size 와 같은 조건). 홈 분석 모델(home_analysis.py)도 같이 쓴다."""
    return Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=max_length)]


class AnalysisPeriod(CamelModel):
    from_: date = Field(alias="from")           # from 은 Python 예약어라 from_ 로 쓴다
    to: date


# ---------- Spring → Python: 작업 입력 (POST /jobs 의 input) ----------


class SalesAnalysisJobInput(CamelModel):
    """예시: contracts/sales-analysis/job.input.json. 기간 규칙(시작 ≤ 끝, 최대 366일)은 Spring 시작 API 가 검사한다."""

    scope: Literal["SALES"]                     # HOME 은 HomeAnalysisJobInput 이다 (접수가 scope 로 고른다: handlers.py)
    from_: date = Field(alias="from")
    to: date
    compare_from: date | None = None            # 비교 기간이 없으면 둘 다 null
    compare_to: date | None = None
    stage: Literal["COMBINED", "DIAGNOSIS", "ACTIONS"] = "COMBINED"
    action_types: list[Literal["PURCHASE", "COUPON", "MENU"]] = Field(default_factory=list, max_length=3)
    diagnosis_job_id: int | None = Field(default=None, gt=0)

    @model_validator(mode="after")
    def _stage_input(self):
        if self.stage == "ACTIONS":
            if not self.action_types or self.diagnosis_job_id is None:
                raise ValueError("운영 제안에는 주제와 원인 진단 번호가 필요합니다")
        elif self.action_types or self.diagnosis_job_id is not None:
            raise ValueError("주제와 진단 번호는 운영 제안 단계에만 넣습니다")
        return self


# ---------- Spring → Python: GET /internal/ai-jobs/{jobId}/sales-analysis-context ----------


class SalesFigures(CamelModel):
    """맥락의 sales (매출 쪽 SalesAnalysisContextService.context 그대로).

    Python 이 직접 읽는 칸은 data_as_of · missing 뿐이다. 나머지 묶음은 프롬프트에 보여 주기만 하므로
    안쪽 모양을 다시 정의하지 않고 받은 그대로(dict) 둔다. 숫자도 받은 모양(정수 · 소수) 그대로다.
    """

    # 결과의 dataAsOf 로 글자 그대로 옮긴다. datetime 으로 바꾸면 초 아래 자릿수가 달라질 수 있어 str 로 둔다
    data_as_of: str
    period: dict[str, Any]
    compare_period: dict[str, Any] | None = None    # 비교 기간이 없으면 compare… · …Change 가 모두 null
    sales: dict[str, Any]
    compare_sales: dict[str, Any] | None = None
    sales_change: dict[str, Any] | None = None
    weekdays: list[dict[str, Any]]
    profit: dict[str, Any]
    compare_profit: dict[str, Any] | None = None
    profit_change: dict[str, Any] | None = None
    missing: list[str] = []                     # 부족한 자료 코드. 결과의 missing 으로 그대로 옮긴다


class PendingSuggestion(CamelModel):
    """이 매장의 검토 대기 제안. 운영 제안(actions)의 suggestionId 는 이 번호만 쓴다."""

    suggestion_id: int
    suggestion_type: str                        # PURCHASE · COUPON · MENU
    title: str
    summary: str | None = None
    business_date: date | None = None


class SalesAnalysisWorkflow(CamelModel):
    stage: Literal["COMBINED", "DIAGNOSIS", "ACTIONS"] = "COMBINED"
    action_types: list[Literal["PURCHASE", "COUPON", "MENU"]] = Field(default_factory=list)
    diagnosis_job_id: int | None = None
    diagnosis_causes: list[dict[str, Any]] = Field(default_factory=list)


class SalesAnalysisContext(CamelModel):
    sales: SalesFigures
    pending_suggestions: list[PendingSuggestion] = []
    workflow: SalesAnalysisWorkflow | None = None


# ---------- LLM 이 만드는 원인 설명 · 운영 제안 (구조화 출력 스키마) ----------
# Field(description=...) 은 LLM 에게 그대로 전달되는 칸 설명이다

# 분석 분류 (#304). 계약 값은 5개다 (Java AgentSalesAnalysisResult.AnalysisCategory).
# CASH_FLOW(자금 흐름)는 맥락에 입출금 자료가 없어서 쓰면 지어낸 내용이 된다. 그래서 LLM 이 고를 수 있는 값에서 뺀다.
# 입출금 자료가 맥락에 들어오면 여기에 더한다 (contracts/sales-analysis/README.md 분석 분류)
AnalysisCategory = Literal["SALES_TREND", "COST_LABOR", "PROMOTION", "PURCHASE_INVENTORY"]
CATEGORY_DESCRIPTION = (
    "분석 분류. SALES_TREND 매출 추이 (매출 · 주문 수 · 객단가 · 요일별 변화, 메뉴) · COST_LABOR 비용 · 인건비 (원가 · 운영 비용 · 예상 이익) · "
    "PROMOTION 프로모션 (쿠폰) · PURCHASE_INVENTORY 발주 · 재고"
)


class SalesCause(CamelModel):
    observed: _text(200) = Field(description="화면에 보일 한 문장 (200자 이내). 숫자는 받은 자료의 값만 쓴다")
    basis: _text(200) = Field(description="무엇과 비교했는지 · 어느 자료인지 (200자 이내)")
    kind: Literal["OBSERVED", "POSSIBLE"] = Field(
        description="OBSERVED 는 받은 수치로 확인한 변화, POSSIBLE 은 함께 나타난 요인 (원인으로 단정하지 않는다)"
    )
    category: AnalysisCategory = Field(description=CATEGORY_DESCRIPTION)


class SalesAction(CamelModel):
    type: Literal["PURCHASE", "COUPON", "MENU", "REVIEW"] = Field(
        description="PURCHASE 발주 · COUPON 쿠폰 · MENU 메뉴 · REVIEW 자료 확인 · 보완"
    )
    title: _text(100) = Field(description="운영 제안 제목 (100자 이내)")
    reason: _text(300) = Field(description="이 제안을 하는 이유 (300자 이내). 효과 수치를 지어내지 않는다")
    suggestion_id: int | None = Field(
        default=None, description="가리키는 검토 대기 제안의 suggestionId. 목록에 맞는 제안이 없으면 null. REVIEW 는 항상 null"
    )
    category: AnalysisCategory = Field(description=CATEGORY_DESCRIPTION)

    @model_validator(mode="after")
    def _review_points_to_no_suggestion(self):
        if self.type == "REVIEW" and self.suggestion_id is not None:
            raise ValueError("REVIEW 는 제안을 가리킬 수 없습니다")
        return self


class SalesAnalysisDraft(CamelModel):
    causes: list[SalesCause] = Field(max_length=MAX_CAUSES, description="원인 설명 (최대 5개)")
    actions: list[SalesAction] = Field(max_length=MAX_ACTIONS, description="운영 제안 (최대 5개)")


# ---------- Python → Spring: POST /internal/ai-jobs/{jobId}/analysis-result ----------


class SalesAnalysisResult(SalesAnalysisDraft):
    """예시: contracts/sales-analysis/result.request.json. causes · actions 밖의 칸은 LLM 이 아니라 코드가 채운다."""

    data_as_of: str                             # 맥락 sales.dataAsOf 그대로
    period: AnalysisPeriod                      # 작업 입력의 기간과 같아야 한다 (다르면 Spring 400)
    compare_period: AnalysisPeriod | None = None
    missing: list[str] = []                     # 맥락 sales.missing 그대로
