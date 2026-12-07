"""발주 제안의 쇼핑몰 상품 확인 (#580). contracts/purchase-suggest/README.md "실행기 조회 (BROWSER)".

그래프는 lookup · search 에 요청을 넣고 실행기 결과 모양(LookupProductResult · SearchProductsResult)만 받는다.
- Spring 이 바로 답하면(200: API 거래처 · 쇼핑몰 미연결 · 실행기 없음) 그 결과를 그대로 돌려준다
- BROWSER 쇼핑몰(202 + 명령 토큰)은 실행기 브라우저 도구에 열기 → 끝내기를 고정으로 보내고(모델을 부르지 않는다),
  1초 간격으로 최대 30초 Spring 에 결과를 묻는다. 열 화면은 app/browser_tasks.py 의 조회 · 검색 시작 화면이다
- 실행기가 먼저 끝냄(409 COMMAND_FINISHED, 로그인 실패 등) → 바로 결과를 묻는다 (그 결과는 Spring 이 받아 둔다)
- PAGE_ERROR 는 같은 요청을 두 번까지 다시 보낸다 (열기 · 끝내기는 다시 보내도 같다, app/browser_loop.py 와 같은 규칙).
  그래도 안 되면 결과를 묻는다 (실행기가 로그인에 실패해 NEEDS_AUTH 를 보고했을 수 있다)
- 화면이 답이 아님(NOT_ANSWER_PAGE) · 그 밖의 도구 오류 · 연결 오류 · 30초 안에 결과 없음 · 실행기 주소 없음
  → FAILED · LOOKUP_ERROR 결과를 만든다. 그래프는 조회 오류면 작업을 멈춘다
- Spring 에 결과를 묻다 난 오류(SpringRejected · 연결 오류)는 다른 Spring 호출처럼 그대로 올린다
- 조작이 거절돼 그만둘 때 · 30초 동안 결과가 없어 그만둘 때는 그만두기(abort)를 보내 실행기 명령을 바로 끝낸다.
  실행기는 브라우저가 하나라 그만둔 명령을 열어 두면 다른 매장 명령이 EXECUTOR_BUSY 로 막힌다 (PR #599 리뷰).
  실행기가 먼저 끝냈거나(COMMAND_FINISHED) 실행기에 닿지 못했으면 보내지 않는다

명령 전용 토큰은 이 안의 메모리에서만 쓴다 (로그 · 결과 · 그래프 상태에 넣지 않는다). 로그에는 명령 번호 · 오류 코드만 남긴다.
"""

import logging
import time
from collections.abc import Callable
from datetime import UTC, datetime

import httpx

from app.browser_loop import MAX_PAGE_ERRORS
from app.browser_tasks import abort_quietly, lookup_task, search_task
from app.clients.browser import BrowserToolClient, BrowserToolError
from app.clients.spring import SpringClient
from app.models.browser import BrowserErrorCode, BrowserResponse
from app.models.executor import (
    RESULT_ADAPTER,
    LookupProductResult,
    ResultErrorCode,
    ResultStatus,
    SearchProductsResult,
)
from app.models.purchase_execute import CommandToken
from app.models.purchase_item import ItemLookupRequest, ItemSearchRequest

logger = logging.getLogger(__name__)

POLL_INTERVAL_SECONDS = 1.0                     # 결과를 묻는 간격
POLL_LIMIT_SECONDS = 30.0                       # 결과를 기다리는 최대 시간 (계약 "실행기 조회" 5)


class ItemLookups:
    def __init__(
        self,
        spring: SpringClient,
        executor_url: str,
        transport: httpx.BaseTransport | None = None,
        sleep: Callable[[float], None] = time.sleep,
        clock: Callable[[], float] = time.monotonic,
        now: Callable[[], datetime] = lambda: datetime.now(UTC),
    ):
        """transport 는 테스트에서 가짜 실행기를 넣을 때만 쓴다. sleep · clock · now 도 테스트에서 바꾼다."""
        self._spring = spring
        self._executor_url = executor_url
        self._transport = transport
        self._sleep = sleep
        self._clock = clock
        self._now = now

    def lookup(self, job_id: int, request: ItemLookupRequest) -> LookupProductResult:
        return self._run(job_id, request, lookup_task(request.payload).start_path)

    def search(self, job_id: int, request: ItemSearchRequest) -> SearchProductsResult:
        return self._run(job_id, request, search_task(request.payload).start_path)

    def _run(self, job_id: int, request: ItemLookupRequest | ItemSearchRequest, path: str):
        started = self._spring.start_item_lookup(job_id, request)
        if not isinstance(started, CommandToken):
            return started
        if not self._executor_url:
            logger.error("실행기 주소(EXECUTOR_BASE_URL)가 없어 쇼핑몰 조회를 할 수 없습니다: %s", started.command_id)
            return self._lookup_error(started)
        if not self._browse(started, path):
            return self._lookup_error(started)
        return self._wait_for_result(job_id, started)

    def _browse(self, token: CommandToken, path: str) -> bool:
        """열기 → 끝내기. 결과를 물을 만하면 True (끝냄 · 실행기가 먼저 끝냄 · 화면 오류가 계속됨), 조회 오류면 False."""
        client = BrowserToolClient(self._executor_url, str(token.command_id), token.command_token, transport=self._transport)
        try:
            _with_page_retries(lambda: client.open(path))
            _with_page_retries(client.finish)
        except BrowserToolError as error:
            if error.code in (BrowserErrorCode.COMMAND_FINISHED, BrowserErrorCode.PAGE_ERROR):
                return True
            logger.warning("쇼핑몰 조회 조작이 거절되어 LOOKUP_ERROR 로 봅니다: %s %s", token.command_id, error.code.value)
            abort_quietly(client, str(token.command_id))
            return False
        except httpx.HTTPError as error:            # 연결 오류 · 시간 초과 · 계약에 없는 응답. 오류 글에는 주소가 들어간다
            logger.warning("실행기에 닿지 못해 LOOKUP_ERROR 로 봅니다: %s %s", token.command_id, type(error).__name__)
            return False
        finally:
            client.close()
        return True

    def _wait_for_result(self, job_id: int, token: CommandToken):
        deadline = self._clock() + POLL_LIMIT_SECONDS
        while True:
            result = self._spring.get_item_lookup_result(job_id, token.command_id)
            if result is not None:
                if result.type != token.command.type:
                    logger.warning("명령과 다른 종류의 결과라 LOOKUP_ERROR 로 봅니다: %s", token.command_id)
                    return self._lookup_error(token)
                return result
            if self._clock() >= deadline:
                logger.warning("%s초 안에 조회 결과를 받지 못해 LOOKUP_ERROR 로 봅니다: %s", POLL_LIMIT_SECONDS, token.command_id)
                self._abort(token)
                return self._lookup_error(token)
            self._sleep(POLL_INTERVAL_SECONDS)

    def _abort(self, token: CommandToken) -> None:
        client = BrowserToolClient(self._executor_url, str(token.command_id), token.command_token, transport=self._transport)
        try:
            abort_quietly(client, str(token.command_id))
        finally:
            client.close()

    def _lookup_error(self, token: CommandToken):
        """실행기 결과와 같은 모양의 FAILED · LOOKUP_ERROR (명령 번호 · 매장 · 종류는 토큰의 명령)."""
        command = token.command
        return RESULT_ADAPTER.validate_python({
            "commandId": command.command_id,
            "storeId": command.store_id,
            "type": command.type,
            "status": ResultStatus.FAILED,
            "errorCode": ResultErrorCode.LOOKUP_ERROR,
            "finishedAt": self._now(),
            "data": None,
        })


def _with_page_retries(send: Callable[[], BrowserResponse]) -> BrowserResponse:
    """PAGE_ERROR 면 같은 요청을 MAX_PAGE_ERRORS 번까지 다시 보낸다. 그 밖의 오류 · 마지막 PAGE_ERROR 는 그대로 올린다."""
    for attempt in range(MAX_PAGE_ERRORS + 1):
        try:
            return send()
        except BrowserToolError as error:
            if error.code != BrowserErrorCode.PAGE_ERROR or attempt == MAX_PAGE_ERRORS:
                raise
    raise AssertionError("도달하지 않는다")
