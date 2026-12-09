"""AI 작업 접수 · 보고 (Spring ↔ Python, #34 ② · ⑥, #35 4)).

- Spring → Python: POST /jobs 로 작업을 넘긴다 (JobAccept). jobId 는 Spring ai_job.ai_job_id 다.
- Python → Spring: POST /internal/ai-jobs/{jobId}/reports 로 진행 · 결과를 알린다 (JobReport).
  Spring 은 seq 를 ai_job.last_report_seq 와 비교해 중복 · 순서 역전을 거른다.
"""

from datetime import datetime
from enum import StrEnum
from typing import Any

from pydantic import Field

from app.models.base import CamelModel


class JobType(StrEnum):
    """Spring ai_job.job_type 과 같은 값."""

    RECIPE_DRAFT = "RECIPE_DRAFT"
    NEW_MENU_SUGGEST = "NEW_MENU_SUGGEST"
    MENU_IMPROVE_SUGGEST = "MENU_IMPROVE_SUGGEST"
    PURCHASE_SUGGEST = "PURCHASE_SUGGEST"
    PURCHASE_EXECUTE = "PURCHASE_EXECUTE"
    COUPON_SUGGEST = "COUPON_SUGGEST"
    OPERATIONS_ANALYSIS = "OPERATIONS_ANALYSIS"


class JobStatus(StrEnum):
    """등록부 API의 상태. 버전별 내부 대기열 표시는 JobRecord가 이 이름으로 변환한다."""

    PENDING = "PENDING"                         # 접수됨. 워커가 아직 받지 않음
    RUNNING = "RUNNING"                         # 워커가 처리 중 (또는 재시도 대기)
    SUCCEEDED = "SUCCEEDED"
    FAILED = "FAILED"
    CANCELED = "CANCELED"


ACTIVE_STATUSES = (JobStatus.PENDING, JobStatus.RUNNING)


class JobErrorCode(StrEnum):
    """작업 실패 코드 (Spring ai_job.error_code 로 보고된다)."""

    VALIDATION_FAILED = "VALIDATION_FAILED"     # 수정 한도까지 고쳐도 Spring 검증 실패
    GENERATION_FAILED = "GENERATION_FAILED"     # LLM 이 형식에 맞는 결과를 주지 못함. 발주 제안은 넣을 후보 없음도
    # 발주 제안(PURCHASE_SUGGEST): 상품 조회가 멈춤. 후보 없음(GENERATION_FAILED)과 나눠 화면이 원인별로 안내한다
    MALL_AUTH_REQUIRED = "MALL_AUTH_REQUIRED"   # 쇼핑몰 로그인 필요 · 세션 만료 (쇼핑몰 다시 연결 안내)
    LOOKUP_FAILED = "LOOKUP_FAILED"             # 쇼핑몰 조회 오류 (잠시 뒤 다시)
    INSUFFICIENT_DATA = "INSUFFICIENT_DATA"     # 신메뉴 추천에 필요한 매장 품목이 부족함 (품목 등록 안내)
    FOCUS_OFF_TOPIC = "FOCUS_OFF_TOPIC"         # 신메뉴: 사장님 조건이 카페 메뉴와 관계없음 (조건을 다시 적게 안내)
    FOCUS_UNKNOWN_ITEM = "FOCUS_UNKNOWN_ITEM"   # 신메뉴: 사장님 조건의 핵심 재료를 알 수 없음 (품목 등록 · 다시 적기 안내)
    SELECTED_ITEM_UNAVAILABLE = "SELECTED_ITEM_UNAVAILABLE"   # 신메뉴: 고른 재료가 추천 중 사용 중지 등으로 사용 중 품목에 없음 (재료 다시 고르기 안내)
    SELECTED_ITEMS_MISMATCH = "SELECTED_ITEMS_MISMATCH"       # 신메뉴: 고른 재료로 메뉴 종류에 맞는 한 메뉴를 만들 수 없음 (재료 다시 고르기 안내)
    BASE_MENU_NOT_FOUND = "BASE_MENU_NOT_FOUND" # 옵션 레시피 초안인데 Spring 맥락에 기본 메뉴(baseMenu)가 없음
    # 주문서 만들기(PURCHASE_EXECUTE, #40): 브라우저 조작이 주문서까지 가지 못함. 업무 결과는 실행기 보고가 기준이다
    STEP_LIMIT = "STEP_LIMIT"                   # 행동 횟수 · 시간 상한
    PAGE_ERROR = "PAGE_ERROR"                   # 쇼핑몰 화면을 연달아 열지 못함
    COMMAND_ENDED = "COMMAND_ENDED"             # 실행기가 먼저 명령을 끝냄 (만료 · 로그인 실패 · 토큰 거절)
    BROWSER_ERROR = "BROWSER_ERROR"             # 조작 중 실행기 연결 · 모델 호출 오류. 장바구니 중복을 막으려고 다시 시도하지 않음
    EXECUTOR_NOT_CONFIGURED = "EXECUTOR_NOT_CONFIGURED"   # 워커에 실행기 주소(EXECUTOR_BASE_URL)가 없음
    RETRY_EXHAUSTED = "RETRY_EXHAUSTED"         # 오류 · 워커 중단이 반복돼 시도 한도(MAX_ATTEMPTS)를 다 씀
    SPRING_REJECTED = "SPRING_REJECTED"         # Spring 이 400 · 404 · 409 로 거절 (끝난 작업 등). 재시도하지 않음


class ReportStatus(StrEnum):
    RUNNING = "RUNNING"
    SUCCEEDED = "SUCCEEDED"
    FAILED = "FAILED"


class JobAccept(CamelModel):
    """POST /jobs 요청. input 의 모양은 작업 종류마다 다르다 (app/jobs/handlers.py JOB_INPUTS)."""

    job_id: int = Field(gt=0)
    job_type: JobType
    workflow_key: str = Field(min_length=1, max_length=64)
    input: dict[str, Any] = {}


class JobView(CamelModel):
    """작업 조회 응답. 화면은 이 값을 보지 않는다 (화면은 Spring ai_job 만 본다)."""

    job_id: int
    job_type: JobType
    workflow_key: str
    status: JobStatus
    attempts: int                               # 워커가 받아 간 횟수
    cancel_requested: bool
    error_code: str | None = None
    created_at: datetime
    updated_at: datetime
    finished_at: datetime | None = None


class JobReport(CamelModel):
    """POST /internal/ai-jobs/{jobId}/reports 요청."""

    seq: int = Field(gt=0)
    step: str                                   # 지금 하고 있는(끝나면 마지막) 단계. 예: VALIDATE
    status: ReportStatus
    error_code: str | None = None
    suggestion_id: int | None = None
    langsmith_trace_id: str | None = None
