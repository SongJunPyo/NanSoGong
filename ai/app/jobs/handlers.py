"""작업 종류별로 "어떤 그래프를, 어떤 입력으로 시작하고, 결과를 어떻게 읽는지".

새 작업 종류를 붙일 때: 입력 모델을 JOB_INPUTS 에 넣고, JobHandler 를 하나 만들어 워커에 넘긴다.
JOB_INPUTS 에 없는 종류는 접수 API 가 400 UNSUPPORTED_JOB_TYPE 으로 거절한다.
작업 종류 하나가 입력의 scope 로 업무를 나누면 (운영 분석: SALES · HOME) 입력 모델은 scope 로 고르는 묶음으로,
핸들러는 ScopedHandlers 로 묶어 넘긴다.
"""

import logging
from dataclasses import dataclass
from datetime import timedelta
from typing import Annotated, Any, Protocol

import httpx
from langgraph.graph.state import CompiledStateGraph
from pydantic import BaseModel, Field, RootModel

from app.browser_loop import StepPicker
from app.clients.spring import SpringClient
from app.graphs import coupon, home_analysis, menu_improve, purchase, purchase_execute, purchase_item, sales_analysis
from app.graphs.recipe import ENTRY_NODE, GRAPH_VERSION, DraftWriter, RecipeOutcome, build_recipe_graph
from app.item_lookups import ItemLookups
from app.models.coupon import CouponJobInput
from app.models.executor import ResultErrorCode
from app.models.home_analysis import HomeAnalysisJobInput
from app.models.job import JobErrorCode, JobStatus, JobType
from app.models.menu_improve import MenuImproveJobInput
from app.models.purchase_execute import PurchaseExecuteJobInput
from app.models.purchase_item import ItemPurchaseJobInput
from app.models.recipe import NewMenuJobInput, RecipeJobInput
from app.models.sales_analysis import SalesAnalysisJobInput

logger = logging.getLogger(__name__)


class OperationsAnalysisJobInput(
    RootModel[Annotated[SalesAnalysisJobInput | HomeAnalysisJobInput, Field(discriminator="scope")]]
):
    """운영 분석 작업 입력. scope 값으로 모양이 정해진다: SALES 매출 분석(기간) · HOME 홈 분석(기준 날짜).

    scope 가 없거나 모르는 값이면, 또는 그 scope 의 칸이 맞지 않으면 검사에서 걸린다 (접수 400 INVALID_JOB_INPUT).
    """


# 작업 종류 → 입력 모델. 접수할 때 이 모델로 검사한다
JOB_INPUTS: dict[JobType, type[BaseModel]] = {
    JobType.RECIPE_DRAFT: RecipeJobInput,
    JobType.NEW_MENU_SUGGEST: NewMenuJobInput,
    JobType.MENU_IMPROVE_SUGGEST: MenuImproveJobInput,
    JobType.COUPON_SUGGEST: CouponJobInput,
    JobType.PURCHASE_SUGGEST: ItemPurchaseJobInput,
    JobType.PURCHASE_EXECUTE: PurchaseExecuteJobInput,
    JobType.OPERATIONS_ANALYSIS: OperationsAnalysisJobInput,
}


@dataclass(frozen=True)
class JobResult:
    status: JobStatus                           # SUCCEEDED · FAILED
    error_code: str | None = None
    suggestion_id: int | None = None


@dataclass(frozen=True)
class JobStart:
    """그래프를 처음 시작할 때 필요한 것."""

    job_id: int
    workflow_key: str
    input: dict[str, Any]


class JobHandler(Protocol):
    entry_node: str                             # 첫 진행 보고에 쓰는 단계
    graph_version: str                          # LangSmith 메타데이터 graphVersion
    trace_tag: str                              # LangSmith 태그 (업무 이름). 예: recipe
    # (선택) lease: timedelta. 노드 하나가 워커 기본 임대 기한(jobs/worker.py LEASE)보다 오래 걸리는 작업만 둔다.
    # 워커는 그래프를 시작할 때 이 기한으로 늘린다 (그동안 다른 워커가 같은 작업을 집지 않게)

    def build_graph(self, checkpointer) -> CompiledStateGraph: ...

    def initial_state(self, start: JobStart) -> dict[str, Any]: ...

    def result(self, state: dict[str, Any]) -> JobResult: ...


class ScopedHandlers:
    """작업 종류 하나가 입력의 scope 로 업무를 나눌 때 쓰는 묶음: scope → 핸들러 (운영 분석: SALES · HOME).

    접수가 scope 를 이미 검사했으므로 (JOB_INPUTS) 여기서 모르는 scope 가 오는 일은 없다. 온다면 KeyError 로 드러난다.
    """

    def __init__(self, by_scope: dict[str, JobHandler]):
        self._by_scope = dict(by_scope)

    def for_input(self, job_input: dict[str, Any]) -> JobHandler:
        return self._by_scope[job_input["scope"]]


def select_handler(entry: "JobHandler | ScopedHandlers", job_input: dict[str, Any]) -> JobHandler:
    """작업 종류에 연결된 것이 묶음이면 입력의 scope 로 핸들러를 고른다. 아니면 그 핸들러 그대로."""
    return entry.for_input(job_input) if isinstance(entry, ScopedHandlers) else entry


class RecipeDraftHandler:
    entry_node = ENTRY_NODE
    graph_version = GRAPH_VERSION
    trace_tag = "recipe"

    def __init__(self, spring: SpringClient, writer: DraftWriter):
        self._spring = spring
        self._writer = writer

    def build_graph(self, checkpointer) -> CompiledStateGraph:
        return build_recipe_graph(self._spring, self._writer, checkpointer=checkpointer)

    def initial_state(self, start: JobStart) -> dict[str, Any]:
        job_input = RecipeJobInput.model_validate(start.input)
        return {
            "job_id": start.job_id, "workflow_key": start.workflow_key, "menu_name": job_input.menu_name,
            "base_menu_name": job_input.base_menu_name,     # 있으면 옵션 메뉴 초안 (#220)
        }

    def result(self, state: dict[str, Any]) -> JobResult:
        outcome = state.get("outcome")
        if outcome == RecipeOutcome.SAVED:
            return JobResult(JobStatus.SUCCEEDED, suggestion_id=state["suggestion_id"])
        if outcome == RecipeOutcome.VALIDATION_FAILED:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.VALIDATION_FAILED.value)
        if outcome == RecipeOutcome.GENERATION_FAILED:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.GENERATION_FAILED.value)
        if outcome == RecipeOutcome.INSUFFICIENT_DATA:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.INSUFFICIENT_DATA.value)
        if outcome == RecipeOutcome.FOCUS_OFF_TOPIC:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.FOCUS_OFF_TOPIC.value)
        if outcome == RecipeOutcome.FOCUS_UNKNOWN_ITEM:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.FOCUS_UNKNOWN_ITEM.value)
        if outcome == RecipeOutcome.SELECTED_ITEM_UNAVAILABLE:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.SELECTED_ITEM_UNAVAILABLE.value)
        if outcome == RecipeOutcome.SELECTED_ITEMS_MISMATCH:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.SELECTED_ITEMS_MISMATCH.value)
        if outcome == RecipeOutcome.BASE_MENU_NOT_FOUND:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.BASE_MENU_NOT_FOUND.value)
        raise ValueError(f"레시피 그래프가 결과 없이 끝났습니다: {outcome!r}")


class NewMenuSuggestHandler(RecipeDraftHandler):
    """신메뉴 추천: 레시피 그래프를 menu_name 없이 시작한다 (신메뉴 모드). 그래프 · 결과 읽기는 레시피와 같다."""

    trace_tag = "new-menu"

    def initial_state(self, start: JobStart) -> dict[str, Any]:
        job_input = NewMenuJobInput.model_validate(start.input)
        return {
            "job_id": start.job_id, "workflow_key": start.workflow_key, "focus": job_input.focus,
            # 화면에서 고른 조건 (#481). 없으면 None 이고 그래프는 이전 방식으로 돈다
            "direction": job_input.direction, "menu_group": job_input.menu_group,
            "item_ids": job_input.item_ids, "keyword": job_input.keyword or None,
        }


class MenuImproveSuggestHandler:
    """메뉴 개선 추천: 원가 · 이익이 나빠진 메뉴 1개의 개선 방향 (#137). 주로 Spring 정기 작업이 요청자 없이 시작한다."""

    entry_node = menu_improve.ENTRY_NODE
    graph_version = menu_improve.GRAPH_VERSION
    trace_tag = "menu-improve"

    def __init__(self, spring: SpringClient, writer: menu_improve.ImproveWriter):
        self._spring = spring
        self._writer = writer

    def build_graph(self, checkpointer) -> CompiledStateGraph:
        return menu_improve.build_menu_improve_graph(self._spring, self._writer, checkpointer=checkpointer)

    def initial_state(self, start: JobStart) -> dict[str, Any]:
        job_input = MenuImproveJobInput.model_validate(start.input)
        return {"job_id": start.job_id, "workflow_key": start.workflow_key, "menu_id": job_input.menu_id}

    def result(self, state: dict[str, Any]) -> JobResult:
        outcome = state.get("outcome")
        if outcome == menu_improve.ImproveOutcome.SAVED:
            return JobResult(JobStatus.SUCCEEDED, suggestion_id=state["suggestion_id"])
        if outcome == menu_improve.ImproveOutcome.GENERATION_FAILED:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.GENERATION_FAILED.value)
        raise ValueError(f"메뉴 개선 그래프가 결과 없이 끝났습니다: {outcome!r}")


class CouponSuggestHandler:
    entry_node = coupon.ENTRY_NODE
    graph_version = coupon.GRAPH_VERSION
    trace_tag = "coupon-suggest"

    def __init__(self, spring: SpringClient, writer: coupon.ConditionWriter):
        self._spring = spring
        self._writer = writer

    def build_graph(self, checkpointer) -> CompiledStateGraph:
        return coupon.build_coupon_graph(self._spring, self._writer, checkpointer=checkpointer)

    def initial_state(self, start: JobStart) -> dict[str, Any]:
        job_input = CouponJobInput.model_validate(start.input)
        state = {"job_id": start.job_id, "workflow_key": start.workflow_key}
        if job_input.request is not None:       # 재생성(#195). 기준 제안 내용은 맥락(baseSuggestion)에서 읽는다
            state["regenerate_request"] = job_input.request
        return state

    def result(self, state: dict[str, Any]) -> JobResult:
        outcome = state.get("outcome")
        # 보류(HELD)도 NEEDS_FIX 제안을 저장했으니 성공이다. 사장님이 보류 사유를 본다
        if outcome in (coupon.CouponOutcome.SAVED, coupon.CouponOutcome.HELD):
            return JobResult(JobStatus.SUCCEEDED, suggestion_id=state["suggestion_id"])
        if outcome == coupon.CouponOutcome.GENERATION_FAILED:
            # Spring 은 제안 없는 SUCCEEDED 를 409 로 막는다 (#187 리뷰)
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.GENERATION_FAILED.value)
        raise ValueError(f"쿠폰 그래프가 결과 없이 끝났습니다: {outcome!r}")


# 발주 제안 조회 중단 이유(실행기 결과 오류 코드) 중 쇼핑몰 로그인이 필요한 것. 그 밖(LOOKUP_ERROR 등)은 조회 오류
AUTH_STOP_REASONS = {ResultErrorCode.AUTH_REQUIRED.value, ResultErrorCode.SESSION_EXPIRED.value}


class PurchaseSuggestHandler:
    """발주 제안: 품목 하나의 후보 목록 (#460). 품목 · 거래처는 그래프가 맥락에서 읽는다.

    입력이 빈 객체면 그 품목의 발주 제안, { suggestionId, baseVersion } 이면 단골 가게 "대안 탐색"이다.
    """

    entry_node = purchase_item.ENTRY_NODE
    graph_version = purchase_item.GRAPH_VERSION
    trace_tag = "purchase-suggest"

    def __init__(self, spring: SpringClient, picker: purchase.CandidatePicker, executor_url: str = "",
                 transport: httpx.BaseTransport | None = None):
        """executor_url: BROWSER 쇼핑몰 상품 확인에 쓰는 실행기 주소 (#580). 없으면 그 조회만 LOOKUP_ERROR 로 작업이 멈춘다.
        transport 는 테스트에서 가짜 실행기를 넣을 때만 쓴다."""
        self._spring = spring
        self._picker = picker
        self._lookups = ItemLookups(spring, executor_url, transport=transport)

    def build_graph(self, checkpointer) -> CompiledStateGraph:
        return purchase_item.build_item_purchase_graph(self._spring, self._picker, checkpointer=checkpointer,
                                                       lookups=self._lookups)

    def initial_state(self, start: JobStart) -> dict[str, Any]:
        alternatives_for = ItemPurchaseJobInput.model_validate(start.input).model_dump(mode="json")
        return {
            "job_id": start.job_id, "workflow_key": start.workflow_key,
            "alternatives_for": alternatives_for or None,      # 빈 객체면 발주 제안, 두 칸이 있으면 "대안 탐색"
        }

    def result(self, state: dict[str, Any]) -> JobResult:
        outcome = state.get("outcome")
        if outcome == purchase.PurchaseOutcome.SAVED:
            return JobResult(JobStatus.SUCCEEDED, suggestion_id=state["suggestion_id"])
        if outcome == purchase.PurchaseOutcome.VALIDATION_FAILED:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.VALIDATION_FAILED.value)
        # 조회 중단은 로그인 필요와 조회 오류를 나눠 보고한다 (화면이 "쇼핑몰 다시 연결" · "잠시 뒤 다시"를 안내). 후보 없음은 GENERATION_FAILED
        if outcome == purchase.PurchaseOutcome.LOOKUP_STOPPED:
            reason = state.get("stop_reason")
            logger.warning("작업 %s: 상품 조회가 멈춰 발주 제안을 만들지 못함 (%s)", state["job_id"], reason)
            code = JobErrorCode.MALL_AUTH_REQUIRED if reason in AUTH_STOP_REASONS else JobErrorCode.LOOKUP_FAILED
            return JobResult(JobStatus.FAILED, error_code=code.value)
        if outcome == purchase.PurchaseOutcome.NO_PLAN:
            designated = (state.get("designated") or {}).get("outcome")
            dropped = [candidate["code"] for candidate in state.get("dropped", [])]
            logger.warning(
                "작업 %s: 발주 제안에 넣을 후보가 없음 (지정 상품 확인 결과: %s, 검증에서 떨어진 후보의 코드: %s)",
                state["job_id"], designated, dropped,
            )
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.GENERATION_FAILED.value)
        raise ValueError(f"발주 제안 그래프가 결과 없이 끝났습니다: {outcome!r}")


# 주문서 만들기 끝난 이유 → 작업 실패 코드. 업무 결과(주문서 · 발주 상태)는 실행기 보고가 기준이고 이 코드는 기록용이다
EXECUTE_ERRORS = {
    purchase_execute.ExecuteOutcome.STEP_LIMIT: JobErrorCode.STEP_LIMIT,
    purchase_execute.ExecuteOutcome.PAGE_ERROR: JobErrorCode.PAGE_ERROR,
    purchase_execute.ExecuteOutcome.COMMAND_ENDED: JobErrorCode.COMMAND_ENDED,
    purchase_execute.ExecuteOutcome.PICK_FAILED: JobErrorCode.GENERATION_FAILED,
    purchase_execute.ExecuteOutcome.BROWSER_ERROR: JobErrorCode.BROWSER_ERROR,
    purchase_execute.ExecuteOutcome.EXECUTOR_NOT_CONFIGURED: JobErrorCode.EXECUTOR_NOT_CONFIGURED,
}


class PurchaseExecuteHandler:
    """주문서 만들기 (#40): 실행기 브라우저를 조작해 주문서까지 간다. 입력은 실행기에 보낸 CREATE_CHECKOUT 명령의 번호다."""

    entry_node = purchase_execute.ENTRY_NODE
    graph_version = purchase_execute.GRAPH_VERSION
    trace_tag = "purchase-execute"
    # 조작 루프(상한 300초) + 마지막 모델 호출(재시도 포함) · 브라우저 요청이 노드 하나 안에서 5분을 넘길 수 있다.
    # 워커가 죽으면 이어받기까지 이만큼 걸린다. 그때는 조작이 다시 돌지 않는다 (같은 상품을 또 담지 않는다):
    # 실행기가 명령을 시간 상한(300초) 안에 끝내 결과를 보고하므로 토큰 API 가 409 이거나 실행기가 요청을 거절하고,
    # Spring 도 15분이 지나면 이 작업을 TIMED_OUT 으로 닫아 토큰 API 가 404 다 (#408)
    lease = timedelta(minutes=15)

    def __init__(self, spring: SpringClient, picker: StepPicker, executor_url: str,
                 transport: httpx.BaseTransport | None = None):
        self._spring = spring
        self._picker = picker
        self._executor_url = executor_url
        self._transport = transport             # 테스트에서 가짜 실행기를 넣을 때만

    def build_graph(self, checkpointer) -> CompiledStateGraph:
        return purchase_execute.build_purchase_execute_graph(
            self._spring, self._picker, self._executor_url, checkpointer=checkpointer, transport=self._transport)

    def initial_state(self, start: JobStart) -> dict[str, Any]:
        command_id = PurchaseExecuteJobInput.model_validate(start.input).command_id
        return {"job_id": start.job_id, "command_id": str(command_id)}

    def result(self, state: dict[str, Any]) -> JobResult:
        outcome = purchase_execute.ExecuteOutcome(state["outcome"])
        if outcome == purchase_execute.ExecuteOutcome.CHECKOUT_REACHED:
            return JobResult(JobStatus.SUCCEEDED)
        logger.warning("작업 %s: 주문서까지 가지 못함 (%s, 요청 %s번)", state["job_id"], outcome.value, state.get("steps"))
        return JobResult(JobStatus.FAILED, error_code=EXECUTE_ERRORS[outcome].value)


class SalesAnalysisHandler:
    """운영 분석(OPERATIONS_ANALYSIS) 중 매출 분석(scope SALES, #297). 제안을 만들지 않아 suggestion_id 가 없다."""

    entry_node = sales_analysis.ENTRY_NODE
    graph_version = sales_analysis.GRAPH_VERSION
    trace_tag = "sales-analysis"

    def __init__(self, spring: SpringClient, writer: sales_analysis.AnalysisWriter):
        self._spring = spring
        self._writer = writer

    def build_graph(self, checkpointer) -> CompiledStateGraph:
        return sales_analysis.build_sales_analysis_graph(self._spring, self._writer, checkpointer=checkpointer)

    def initial_state(self, start: JobStart) -> dict[str, Any]:
        # 기간은 받은 글자 그대로 결과에 옮긴다 (Spring 이 작업 입력의 기간과 대조한다)
        job_input = SalesAnalysisJobInput.model_validate(start.input).model_dump(mode="json")
        compare = None
        if job_input["compareFrom"] and job_input["compareTo"]:
            compare = {"from": job_input["compareFrom"], "to": job_input["compareTo"]}
        return {
            "job_id": start.job_id,
            "period": {"from": job_input["from"], "to": job_input["to"]},
            "compare_period": compare,
            "workflow_request": {key: job_input[key] for key in ("stage", "actionTypes", "diagnosisJobId")},
        }

    def result(self, state: dict[str, Any]) -> JobResult:
        outcome = state.get("outcome")
        if outcome == sales_analysis.AnalysisOutcome.SAVED:
            return JobResult(JobStatus.SUCCEEDED)
        if outcome == sales_analysis.AnalysisOutcome.GENERATION_FAILED:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.GENERATION_FAILED.value)
        if outcome == sales_analysis.AnalysisOutcome.VALIDATION_FAILED:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.VALIDATION_FAILED.value)
        raise ValueError(f"매출 분석 그래프가 결과 없이 끝났습니다: {outcome!r}")


class HomeAnalysisHandler:
    """운영 분석(OPERATIONS_ANALYSIS) 중 홈 분석(scope HOME, #298). 제안을 만들지 않아 suggestion_id 가 없다."""

    entry_node = home_analysis.ENTRY_NODE
    graph_version = home_analysis.GRAPH_VERSION
    trace_tag = "home-analysis"

    def __init__(self, spring: SpringClient, writer: home_analysis.HomeAnalysisWriter):
        self._spring = spring
        self._writer = writer

    def build_graph(self, checkpointer) -> CompiledStateGraph:
        return home_analysis.build_home_analysis_graph(self._spring, self._writer, checkpointer=checkpointer)

    def initial_state(self, start: JobStart) -> dict[str, Any]:
        # 기준 날짜는 받은 글자 그대로 결과에 옮긴다 (Spring 이 작업 입력의 날짜와 대조한다)
        job_input = HomeAnalysisJobInput.model_validate(start.input).model_dump(mode="json")
        return {"job_id": start.job_id, "business_date": job_input["businessDate"]}

    def result(self, state: dict[str, Any]) -> JobResult:
        outcome = state.get("outcome")              # 결과 종류는 매출 분석과 같은 것을 쓴다
        if outcome == sales_analysis.AnalysisOutcome.SAVED:
            return JobResult(JobStatus.SUCCEEDED)
        if outcome == sales_analysis.AnalysisOutcome.GENERATION_FAILED:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.GENERATION_FAILED.value)
        if outcome == sales_analysis.AnalysisOutcome.VALIDATION_FAILED:
            return JobResult(JobStatus.FAILED, error_code=JobErrorCode.VALIDATION_FAILED.value)
        raise ValueError(f"홈 분석 그래프가 결과 없이 끝났습니다: {outcome!r}")
