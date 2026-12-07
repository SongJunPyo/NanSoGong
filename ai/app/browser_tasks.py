"""실행기 명령 → 브라우저 조작 루프의 목표 · 시작 화면 · 상한 (#461). 그리고 명령 하나를 처리하는 함수.

contracts/browser-tools/README.md "명령 끝내기" 와 맞춘다.
- CREATE_CHECKOUT: 명령의 상품만 담고 [주문하기]로 주문서를 만든다. 주문서 화면에 가면 실행기가 명령을 끝낸다
- LOOKUP_PRODUCT: 그 상품 상세 화면에서 finish
- SEARCH_PRODUCTS: 그 검색어의 결과 화면에서 finish
- 조회 · 검색은 장바구니 · 주문을 바꾸지 않는다 (실행기가 ACTION_NOT_ALLOWED 로 막고, 목표에도 적는다)
상품 번호를 아는 화면은 바로 연다 (검색하지 않는다). 결과(상품 정보 · 주문서)는 실행기가 고정 코드로 만든다.

- AI 워커가 명령 번호 · 명령 전용 토큰을 받는 방법은 contracts/browser-tools/README.md "흐름" (#408).
  주문서 명령은 app/graphs/purchase_execute.py 가 run_browser_command 를 부른다. 조회 · 검색은 모델 없이 시작 화면을
  열고 끝낸다 (app/item_lookups.py, #580)
"""

import logging
from dataclasses import dataclass
from urllib.parse import quote

import httpx

from app.browser_loop import (
    CHECKOUT_LIMITS,
    LOOKUP_LIMITS,
    LoopLimits,
    LoopOutcome,
    LoopResult,
    StepPicker,
    describe,
    run_browser_loop,
)
from app.clients.browser import BrowserToolClient, BrowserToolError
from app.models.executor import CreateCheckoutPayload, LookupProductPayload, SearchProductsPayload

logger = logging.getLogger(__name__)


# 조회 · 검색 명령은 쇼핑몰 상태를 바꾸지 않는다. 실행기도 막지만(ACTION_NOT_ALLOWED) 모델이 처음부터 고르지 않게 적는다
READ_ONLY = "장바구니에 담거나 수량을 바꾸거나 주문하지 않는다 (이 명령에서는 막혀 있다)."


# 실행기가 이미 명령을 끝낸 끝. 그 밖의 끝(워커 쪽 상한 · 화면 오류 · 선택기 실패 · 예외)은 그만두기를 보낸다
ENDED_BY_EXECUTOR = frozenset({LoopOutcome.FINISHED, LoopOutcome.COMMAND_ENDED})


def abort_quietly(client: BrowserToolClient, command_id: str) -> None:
    """그만두기(abort)를 보낸다 (#580). 그만둔 명령을 상한까지 열어 두면, 브라우저가 하나인 실행기에서 다른 매장 명령이
    EXECUTOR_BUSY 로 막힌다. 해 보고 안 되면(이미 끝남 · 연결 오류) 넘어간다. 로그에는 명령 번호 · 오류 종류만 남긴다."""
    try:
        client.abort()
    except BrowserToolError as error:
        logger.info("그만두기를 보냈지만 실행기가 받지 않았습니다: %s %s", command_id, error.code.value)
    except httpx.HTTPError as error:
        logger.warning("그만두기를 보내지 못했습니다 (실행기 상한 · 만료로 끝난다): %s %s", command_id, type(error).__name__)


@dataclass(frozen=True)
class BrowserTask:
    goal: str
    start_path: str
    limits: LoopLimits


def goods_path(product_id: str) -> str:
    return f"/goods/{quote(product_id, safe='')}"


def search_path(keyword: str) -> str:
    return f"/search?sword={quote(keyword, safe='')}"


def checkout_task(payload: CreateCheckoutPayload) -> BrowserTask:
    """명령의 상품마다 상세 화면을 열어 옵션 · 수량을 맞추고 한 번만 담은 뒤, 장바구니에서 [주문하기].

    판매자 이름은 목표 글에 넣지 않는다 (#564). 개인 판매자는 실명일 수 있는데, 목표 글은 모델 입력 · 추적에 그대로 남고
    추적 가리기(app/tracing.py)는 sellerName 칸만 지운다. 상품 번호로 그 판매자의 상품 화면을 바로 열고,
    판매자가 다르면 실행기의 주문서 대조(executor/scope_check.py, SELLER_CHANGED)가 막는다.
    """
    lines = [
        f"{n}. 상품 화면 {goods_path(item.product_id)} · 옵션 '{item.option_name}' · 수량 {item.qty}개"
        for n, item in enumerate(payload.items, start=1)
    ]
    goal = (
        "아래 상품만 장바구니에 담고, 장바구니에서 [주문하기]를 눌러 주문서를 만든다. "
        "상품마다 상품 화면을 열어 옵션과 수량을 맞춘 뒤 한 번만 담는다. "
        "상품 화면 주소의 상품만 담고 다른 상품으로 바꾸지 않는다.\n" + "\n".join(lines)
    )
    return BrowserTask(goal, goods_path(payload.items[0].product_id), CHECKOUT_LIMITS)


def lookup_task(payload: LookupProductPayload) -> BrowserTask:
    path = goods_path(payload.product_id)
    goal = f"상품 화면 {path} 가 열려 있으면 finish 한다. 다른 화면이면 {path} 를 연다. {READ_ONLY}"
    return BrowserTask(goal, path, LOOKUP_LIMITS)


def search_task(payload: SearchProductsPayload) -> BrowserTask:
    path = search_path(payload.keyword)
    goal = f"검색어 '{payload.keyword}' 의 검색 결과 화면이 열려 있으면 finish 한다. 다른 화면이면 {path} 를 연다. {READ_ONLY}"
    return BrowserTask(goal, path, LOOKUP_LIMITS)


def run_browser_command(
    task: BrowserTask,
    picker: StepPicker,
    executor_url: str,
    command_id: str,
    command_token: str,
    transport: httpx.BaseTransport | None = None,
) -> LoopResult:
    """명령 하나의 브라우저 조작. 클라이언트는 이 안에서 만들고 닫는다 (토큰은 밖으로 나가지 않는다).

    transport 는 테스트에서 가짜 실행기(httpx.MockTransport)를 넣을 때만 쓴다.
    """
    client = BrowserToolClient(executor_url, command_id, command_token, transport=transport)
    result: LoopResult | None = None
    try:
        result = run_browser_loop(client, picker, task.goal, task.start_path, task.limits)
    finally:
        if result is None or result.outcome not in ENDED_BY_EXECUTOR:     # 주문서까지 가지 못하고 끝났다
            abort_quietly(client, command_id)
        client.close()
    # 상한에 걸린 이유를 나중에 볼 수 있게 행동 기록을 한 줄로 남긴다. 기록은 이미 가린 값(행동 · 요소 이름 · 결과 코드)이다
    logger.info("브라우저 조작 끝: %s · 요청 %s번 · 기록: %s", result.outcome.value, result.steps,
                " / ".join(f"{n}. {describe(step)}" for n, step in enumerate(result.history, start=1)))
    return result
