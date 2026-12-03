"""홈 AI 운영 분석 (#298, 작업 OPERATIONS_ANALYSIS · scope HOME) 에서 주고받는 데이터 모양.

예시 JSON: contracts/home-analysis/ (Java HomeAnalysisContractTest · Python test_home_analysis_contracts.py 가 같은 파일을 읽는다).
- 숫자(매출 · 재고 · 증감률)는 모두 Spring 이 계산해 맥락으로 준다. Python 은 계산하지 않고 LLM 에 보여 주기만 한다
- LLM 이 쓰는 것은 summary · tasks · conflicts 뿐이다 (HomeAnalysisDraft). 기준 시각 · 기준 날짜 · 부족한 자료는 코드가 채운다
- 결과는 제안(suggestion)이 아니라 ai_job.result 에 저장된다 (POST …/home-analysis-result)
- 여기서는 Spring 이 형식으로 거절하는 것(개수 · 글자 수 · 선택지 값)만 검사한다.
  제안 번호 규칙(유형이 맞는지, 겹치는 제안의 상대 번호)은 그래프의 출력 검사가 본다 (걸리면 LLM 에 다시 쓰게 한다)
"""

from datetime import date
from typing import Any, Literal

from pydantic import Field

from app.models.base import CamelModel
from app.models.sales_analysis import PendingSuggestion, _text

# Spring AgentHomeAnalysisResult 와 같은 한도 (넘으면 400)
MAX_SUMMARY = 3
MAX_TASKS = 5
MAX_CONFLICTS = 5


# ---------- Spring → Python: 작업 입력 (POST /jobs 의 input) ----------


class HomeAnalysisJobInput(CamelModel):
    """예시: contracts/home-analysis/job.input.json."""

    scope: Literal["HOME"]
    business_date: date                         # 시작한 한국 날짜. 자정을 넘겨 끝나도 바뀌지 않는다


# ---------- Spring → Python: GET /internal/ai-jobs/{jobId}/home-analysis-context ----------


class HomeFigures(CamelModel):
    """맥락의 home (홈 쪽 HomeAnalysisContextService.context 그대로).

    Python 이 직접 읽는 칸은 data_as_of · missing 뿐이다. 나머지 묶음은 프롬프트에 보여 주기만 하므로
    안쪽 모양을 다시 정의하지 않고 받은 그대로(dict) 둔다. 읽지 못한 묶음은 null 이고 missing 에 코드가 있다.
    """

    business_date: date
    timezone: str
    # 결과의 dataAsOf 로 글자 그대로 옮긴다. datetime 으로 바꾸면 초 아래 자릿수가 달라질 수 있어 str 로 둔다
    data_as_of: str
    sales: dict[str, Any] | None = None
    inventory: dict[str, Any] | None = None
    receiving: dict[str, Any] | None = None
    weather: dict[str, Any] | None = None
    upcoming_holidays: list[dict[str, Any]] | None = None
    missing: list[str] = []                     # 부족한 자료 코드. 결과의 missing 으로 그대로 옮긴다


class HomePendingSuggestion(PendingSuggestion):
    """이 매장의 결정 대기 제안. tasks · conflicts 의 suggestionId 는 이 번호만 쓴다."""

    status: str                                 # PENDING · NEEDS_FIX


class HomeAnalysisContext(CamelModel):
    home: HomeFigures
    pending_suggestions: list[HomePendingSuggestion] = []


# ---------- LLM 이 만드는 요약 · 처리할 일 · 제안 충돌 (구조화 출력 스키마) ----------
# Field(description=...) 은 LLM 에게 그대로 전달되는 칸 설명이다


class HomeTask(CamelModel):
    type: Literal["PURCHASE", "COUPON", "MENU", "RECEIVING", "INVENTORY", "REVIEW"] = Field(
        description="PURCHASE 발주 · COUPON 쿠폰 · MENU 메뉴 · RECEIVING 입고 확인 · INVENTORY 재고 기록 확인 · REVIEW 자료 확인 · 보완"
    )
    urgency: Literal["URGENT", "NORMAL"] = Field(description="URGENT 는 오늘 처리할 일, NORMAL 은 그 밖")
    title: _text(100) = Field(description="처리할 일 제목 (100자 이내)")
    reason: _text(300) = Field(description="이 일을 해야 하는 이유 (300자 이내). 숫자는 받은 자료의 값만 쓴다")
    suggestion_id: int | None = Field(
        default=None,
        description="가리키는 결정 대기 제안의 suggestionId (PURCHASE · COUPON · MENU 만). 맞는 제안이 없거나 다른 유형이면 null",
    )


class HomeConflict(CamelModel):
    kind: Literal["STOCK_SHORTAGE", "DUPLICATE"] = Field(
        description="STOCK_SHORTAGE 는 부족 · 확인 대상 재료를 더 쓰는 제안, DUPLICATE 는 목적 · 대상이 겹치는 두 제안"
    )
    suggestion_id: int = Field(description="충돌이 있는 결정 대기 제안의 suggestionId")
    related_suggestion_id: int | None = Field(
        default=None, description="DUPLICATE 일 때 겹치는 다른 제안의 suggestionId. STOCK_SHORTAGE 는 null"
    )
    reason: _text(300) = Field(description="화면에 보일 이유 (300자 이내). 숫자는 받은 자료의 값만 쓴다")


class HomeAnalysisDraft(CamelModel):
    summary: list[_text(100)] = Field(
        min_length=1, max_length=MAX_SUMMARY, description="오늘의 요약 1 ~ 3줄 (줄마다 100자 이내)"
    )
    tasks: list[HomeTask] = Field(max_length=MAX_TASKS, description="처리할 일 (최대 5개)")
    conflicts: list[HomeConflict] = Field(max_length=MAX_CONFLICTS, description="제안 충돌 (최대 5개)")


# ---------- Python → Spring: POST /internal/ai-jobs/{jobId}/home-analysis-result ----------


class HomeAnalysisResult(HomeAnalysisDraft):
    """예시: contracts/home-analysis/result.request.json. summary · tasks · conflicts 밖의 칸은 LLM 이 아니라 코드가 채운다."""

    data_as_of: str                             # 맥락 home.dataAsOf 그대로
    business_date: date                         # 작업 입력의 날짜와 같아야 한다 (다르면 Spring 400)
    missing: list[str]                          # 맥락 home.missing 그대로. 빠뜨리면 "부족한 자료 없음" 으로 저장되므로 기본값을 두지 않는다
