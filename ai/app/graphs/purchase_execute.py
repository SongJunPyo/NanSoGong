"""주문서 만들기 AI 작업 그래프 (#40 · #408). 계약: contracts/purchase-execute/

Spring 이 실행기에 CREATE_CHECKOUT 을 보내고 실행기가 받으면(202) 이 작업을 시작한다. 노드 하나(browse)다.
1. 작업 입력의 명령 번호로 명령 전용 토큰과 명령 본문을 받는다 (Spring 내부 API)
2. 명령의 상품 · 옵션 · 수량으로 조작 목표를 만들고 실행기 브라우저를 조작한다 (app/browser_tasks.py · browser_loop.py)
3. 끝난 이유와 행동 기록을 상태에 남긴다. 주문서 대조 · 결과 보고는 실행기가 하고, 발주 상태는 Spring 이 실행기 결과로 바꾼다

- 토큰 · 명령 본문은 이 노드 안 지역 변수로만 쓴다. 그래프 상태 · 체크포인트 · 추적 · 로그에 토큰을 넣지 않는다
  (docs/rules/ai.md 인증 · 입력 데이터)
- 받은 명령이 주문서 명령이 아니면 SpringRejected 로 끝낸다 (다시 해도 같다)
- 토큰 받기의 일시 오류는 그대로 올려 워커가 다시 시도한다 (아직 장바구니를 건드리지 않았다)
- 조작을 시작한 뒤의 오류는 다시 시도하지 않는다. 다시 하면 처음 상품부터 또 담아 사장님 장바구니에 같은 상품이 두 번
  남는다 (실행기가 주문서는 SCOPE_MISMATCH 로 막지만 장바구니는 그대로다). 토큰 거절 · 계약 위반(BrowserToolError)은
  COMMAND_ENDED, 실행기 연결 · 모델 호출 오류는 BROWSER_ERROR 로 끝낸다
- 조작 루프는 이 노드 안에서 5분을 넘길 수 있다 → 작업 처리기가 임대 기한을 길게 잡는다 (app/jobs/handlers.py)
"""

import logging
from enum import StrEnum
from typing import TypedDict
from uuid import UUID

import httpx
from langgraph.graph import END, START, StateGraph

from app.browser_loop import LoopOutcome, StepPicker, describe
from app.browser_tasks import checkout_task, run_browser_command
from app.clients.browser import BrowserToolError
from app.clients.spring import SpringClient, SpringRejected
from app.models.executor import CreateCheckoutCommand

logger = logging.getLogger(__name__)

ENTRY_NODE = "browse"                           # 처음 실행하는 노드 (작업 실행기가 첫 진행 보고에 쓴다)
GRAPH_VERSION = "purchase-execute/1"


class ExecuteOutcome(StrEnum):
    CHECKOUT_REACHED = "CHECKOUT_REACHED"       # 주문서 화면에 도착해 실행기가 명령을 끝냈다
    STEP_LIMIT = "STEP_LIMIT"
    PAGE_ERROR = "PAGE_ERROR"
    COMMAND_ENDED = "COMMAND_ENDED"             # 실행기가 먼저 끝냄 · 토큰 거절 · 계약 위반
    PICK_FAILED = "PICK_FAILED"                 # 모델이 연달아 형식에 맞는 행동을 주지 못함
    BROWSER_ERROR = "BROWSER_ERROR"             # 조작 중 실행기 연결 · 모델 호출 오류 (다시 시도하지 않는다)
    EXECUTOR_NOT_CONFIGURED = "EXECUTOR_NOT_CONFIGURED"


LOOP_OUTCOMES = {
    LoopOutcome.FINISHED: ExecuteOutcome.CHECKOUT_REACHED,     # 주문서 명령은 finish 가 없어 주문서 도착으로만 끝난다
    LoopOutcome.STEP_LIMIT: ExecuteOutcome.STEP_LIMIT,
    LoopOutcome.COMMAND_ENDED: ExecuteOutcome.COMMAND_ENDED,
    LoopOutcome.PAGE_ERROR: ExecuteOutcome.PAGE_ERROR,
    LoopOutcome.PRIVATE_PAGE: ExecuteOutcome.PAGE_ERROR,      # 실행기가 막았어야 하는 화면. 더 조작하지 않는다
    LoopOutcome.PICK_FAILED: ExecuteOutcome.PICK_FAILED,
}


class PurchaseExecuteState(TypedDict, total=False):
    job_id: int
    command_id: str                             # CREATE_CHECKOUT 명령 번호 (명령 본문 · 토큰은 상태에 두지 않는다)
    outcome: str                                # ExecuteOutcome
    steps: int                                  # 실행기에 보낸 요청 수
    actions: list[str]                          # AI 가 한 행동 (가린 값만). 노드 출력이라 LangSmith 추적에 그대로 보인다


def build_purchase_execute_graph(spring: SpringClient, picker: StepPicker, executor_url: str, checkpointer=None,
                                 transport: httpx.BaseTransport | None = None):
    """transport 는 테스트에서 가짜 실행기(httpx.MockTransport)를 넣을 때만 쓴다."""

    def browse(state: PurchaseExecuteState) -> PurchaseExecuteState:
        if not executor_url:
            logger.error("실행기 주소(EXECUTOR_BASE_URL)가 없어 주문서를 만들 수 없습니다")
            return {"outcome": ExecuteOutcome.EXECUTOR_NOT_CONFIGURED.value, "steps": 0}
        token = spring.get_command_token(state["job_id"], UUID(state["command_id"]))   # 404 · 409 → SpringRejected
        command = token.command
        if not isinstance(command, CreateCheckoutCommand):
            raise SpringRejected(f"주문서 명령이 아님: {command.type.value}")
        try:
            result = run_browser_command(checkout_task(command.payload), picker, executor_url,
                                         str(command.command_id), token.command_token, transport=transport)
        except BrowserToolError as error:
            logger.warning("실행기가 명령을 받지 않음: %s %s", command.command_id, error.code.value)
            return {"outcome": ExecuteOutcome.COMMAND_ENDED.value, "steps": 0}
        except Exception as error:
            # 오류 글에 주소 · 화면 글이 들어갈 수 있어 종류만 남긴다
            logger.error("주문서 조작 중 오류, 다시 시도하지 않음: %s %s", command.command_id, type(error).__name__)
            return {"outcome": ExecuteOutcome.BROWSER_ERROR.value, "steps": 0}
        return {"outcome": LOOP_OUTCOMES[result.outcome].value, "steps": result.steps,
                "actions": [f"{n}. {describe(step)}" for n, step in enumerate(result.history, start=1)]}

    builder = StateGraph(PurchaseExecuteState)
    builder.add_node(ENTRY_NODE, browse)
    builder.add_edge(START, ENTRY_NODE)
    builder.add_edge(ENTRY_NODE, END)
    return builder.compile(checkpointer=checkpointer)
