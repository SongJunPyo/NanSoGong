"""실행 중인 명령 (#462). AI 워커가 보낸 브라우저 도구 요청 하나를 계약대로 처리한다 (contracts/browser-tools/README.md).

명령 하나가 처리되는 동안의 상태를 묶는다: 명령 · 명령 전용 토큰 · 브라우저 세션 · 행동 · 상한 · 끝난 이유.
HTTP(주소 · 헤더 · 상태 코드를 JSON 으로 내보내기)는 executor/api 쪽에서 하고, 여기는 요청 → 응답 또는 ToolError 만 정한다.

요청 하나의 처리 순서
1. 이미 끝난 명령이면 409 COMMAND_FINISHED
2. 횟수 · 시간 상한을 넘었으면 명령을 끝내고 409 STEP_LIMIT (모든 요청이 한 번이다. 모양이 틀린 요청도 센다)
3. 행동을 한다. 막히거나 실패하면 그 오류 코드로 답하고 명령은 계속된다
4. 바뀐 화면 글을 읽어 답한다

명령이 끝나는 때 (ending 에 이유를 남긴다. 결과를 만들어 Spring 에 보내는 것은 명령 받기 쪽이 한다)
- ANSWER: 조회 · 검색 명령에서 finish 를 받았고 지금 화면이 답이다
- CHECKOUT_CREATED: 주문서 명령에서 [주문하기]로 주문서 화면에 도착했다. 화면 글은 주지 않는다
- STEP_LIMIT: 상한을 넘었다
- LOGGED_OUT: 쇼핑몰 로그인이 풀렸다
- CANCELED: 워커가 그만뒀다 (abort, #580). 명령 받기가 FAILED · LOOKUP_ERROR 로 보고한다. 로그인을 기다리지 않고 바로 끝낸다

명령 전용 토큰은 명령과 함께 X-Command-Token 헤더로 받는다 (contracts/executor/README.md 주고받기). 여기서는 확인만 한다.
토큰 원문은 두지 않고 해시만 기억한다.
"""

import asyncio
import hashlib
import hmac
import time
from collections.abc import Callable
from enum import StrEnum
from urllib.parse import urlsplit

from app.models.browser import BrowserAction, BrowserErrorCode, BrowserRequest, BrowserResponse
from app.models.executor import ExecutorCommand
from app.page_text import mask_value
from executor.actions import ActionError, BrowserActions, LoggedOutError, Outcome
from executor.limits import StepBudget, limits_for
from executor.pages import PageKind, classify, is_answer_page, is_read_only, navigation_error
from executor.session import MallSession, PageError, PrivatePageError

# 오류 코드 → HTTP 상태 (계약 README 오류 표)
STATUS = {
    BrowserErrorCode.INVALID_ACTION: 400,
    BrowserErrorCode.NOT_ANSWER_PAGE: 400,
    BrowserErrorCode.INVALID_COMMAND_TOKEN: 401,
    BrowserErrorCode.OUTSIDE_MALL: 403,
    BrowserErrorCode.ACTION_NOT_ALLOWED: 403,
    BrowserErrorCode.REF_NOT_FOUND: 404,
    BrowserErrorCode.STEP_LIMIT: 409,
    BrowserErrorCode.COMMAND_FINISHED: 409,
    BrowserErrorCode.PAGE_ERROR: 502,
}
# 개발자용 한 줄. 화면 글 · 개인정보를 담지 않는다
MESSAGES = {
    BrowserErrorCode.INVALID_ACTION: "요청 모양이 틀렸습니다",
    BrowserErrorCode.NOT_ANSWER_PAGE: "지금 화면은 이 명령의 답이 아닙니다",
    BrowserErrorCode.INVALID_COMMAND_TOKEN: "명령 토큰을 확인할 수 없습니다",
    BrowserErrorCode.OUTSIDE_MALL: "갈 수 없는 화면입니다",
    BrowserErrorCode.ACTION_NOT_ALLOWED: "이 명령에서는 장바구니 · 주문을 바꿀 수 없습니다",
    BrowserErrorCode.REF_NOT_FOUND: "지금 화면에 그 ref 가 없거나 그 요소로는 할 수 없는 행동입니다",
    BrowserErrorCode.STEP_LIMIT: "상한을 넘어 명령을 끝냈습니다",
    BrowserErrorCode.COMMAND_FINISHED: "이미 끝난 명령입니다",
    BrowserErrorCode.PAGE_ERROR: "쇼핑몰 화면을 열거나 읽지 못했습니다",
}
# 로그인 전에 온 요청이 기다리는 시간. 워커는 요청 하나를 30초 기다린다 (app/clients/browser.py BROWSER_TIMEOUT):
# 이만큼 기다리고 행동(화면 하나 최대 15초)까지 해도 그 안에 답한다. 그래도 로그인 중이면 PAGE_ERROR (워커가 다시 보낸다)
LOGIN_WAIT_SECONDS = 10.0


class Ending(StrEnum):
    ANSWER = "ANSWER"
    CHECKOUT_CREATED = "CHECKOUT_CREATED"
    STEP_LIMIT = "STEP_LIMIT"
    LOGGED_OUT = "LOGGED_OUT"
    CANCELED = "CANCELED"           # 워커가 그만뒀다 (abort). 브라우저를 오래 붙잡지 않게 바로 끝낸다
    ABORTED = "ABORTED"             # 명령 받기가 처리를 멈췄다 (로그인 실패 · 예상하지 못한 오류). 보고할 결과는 명령 받기가 정한다


class ToolError(Exception):
    """계약의 오류 응답 { code, message, finished }."""

    def __init__(self, code: BrowserErrorCode, message: str | None = None, finished: bool = False):
        super().__init__(code.value)
        self.status = STATUS[code]
        self.code = code
        self.message = message or MESSAGES[code]
        self.finished = finished


def _hash(token: str) -> bytes:
    return hashlib.sha256(token.encode("utf-8")).digest()


class RunningCommand:
    def __init__(self, command: ExecutorCommand, token: str, session: MallSession,
                 clock: Callable[[], float] = time.monotonic, logged_in: bool = True):
        """session 은 쇼핑몰 브라우저다. LIST_ORDERS 는 브라우저 도구를 쓰지 않아 만들 수 없다 (ValueError).

        logged_in=False 면 아직 로그인 전이다. 그동안 온 요청은 mark_logged_in() 이나 end() 까지 기다린다
        (명령 받기가 202 를 답할 때 표에 올리므로, 워커가 로그인 전에 와도 401 이 되지 않는다).
        """
        self.command = command
        self.budget = StepBudget(limits_for(command), clock())
        self.ending: Ending | None = None
        self._token_hash = _hash(token)
        self._session = session
        self._read_only = is_read_only(command)
        self._actions: BrowserActions | None = None     # 브라우저 페이지에 붙으므로 로그인한 뒤에 만든다
        self._clock = clock
        self._lock = asyncio.Lock()                 # 같은 명령의 요청은 하나씩 차례로 처리한다
        self._ended = asyncio.Event()
        self._ready = asyncio.Event()               # 로그인을 마쳤거나 명령이 끝났다
        if logged_in:
            self.mark_logged_in()

    def mark_logged_in(self) -> None:
        """로그인을 마쳤다. 행동 횟수 · 시간 상한은 이때부터 센다."""
        self._actions = BrowserActions(self._session, self._read_only)
        self.budget = StepBudget(self.budget.limits, self._clock())
        self._ready.set()

    def token_matches(self, token: str | None) -> bool:
        """명령 전용 토큰이 맞는지. 걸리는 시간으로 값을 짐작할 수 없게 비교한다."""
        return token is not None and hmac.compare_digest(_hash(token), self._token_hash)

    def end(self, ending: Ending) -> None:
        """명령을 끝낸다. 처음 끝난 이유만 남긴다 (명령 받기 쪽도 시간 상한으로 부른다).

        다만 주문서 도착은 앞의 이유를 바꾼다: 시간 상한으로 끝낸 순간 처리 중이던 [주문하기]가 주문서를 만들었으면
        주문서가 있다는 사실이 남아야 한다 (STEP_LIMIT 으로 보고하면 다시 보낸 명령이 주문서를 또 만든다).
        """
        if self.ending is None or ending == Ending.CHECKOUT_CREATED:
            self.ending = ending
            self._ended.set()
            self._ready.set()                       # 로그인을 기다리던 요청은 409 COMMAND_FINISHED 를 받는다

    async def wait_ended(self) -> Ending:
        await self._ended.wait()
        return self.ending

    async def settle(self) -> None:
        """처리 중인 요청이 끝나기를 기다린다. 명령이 끝난 뒤 부르면, 그 뒤로는 어떤 요청도 화면을 건드리지 않는다."""
        async with self._lock:
            pass

    async def handle(self, request: BrowserRequest) -> BrowserResponse:
        """요청 하나를 처리한다. 오류 응답은 ToolError 로 올린다."""
        if request.action == BrowserAction.ABORT:
            return await self._abort()
        await self._wait_logged_in()
        async with self._lock:
            self._count()
            try:
                if request.action == BrowserAction.FINISH:
                    return self._finish()
                outcome = await self._act(request)
            except ActionError as error:
                raise ToolError(error.code, error.message[:300] if error.message else self._message(error.code, request)) from None
            except LoggedOutError:
                self.end(Ending.LOGGED_OUT)
                raise ToolError(BrowserErrorCode.COMMAND_FINISHED, finished=True) from None
            if outcome == Outcome.CHECKOUT_CREATED:
                self.end(Ending.CHECKOUT_CREATED)
                return self._response(page=None)        # 주문서 화면 글은 주지 않는다 (주문자 · 배송지가 보인다)
            return self._response(page=await self._read())

    async def reject_invalid(self) -> None:
        """모양이 틀린 요청(모르는 action, 필요한 칸 없음). 한 번으로 세고 400 INVALID_ACTION 을 올린다."""
        await self._wait_logged_in()
        async with self._lock:
            self._count()
            raise ToolError(BrowserErrorCode.INVALID_ACTION)

    # ---------- 안쪽 ----------

    async def _wait_logged_in(self) -> None:
        """로그인 전이면 LOGIN_WAIT_SECONDS 까지 기다린다. 그래도 로그인 중이면 PAGE_ERROR (세지 않는다)."""
        try:
            await asyncio.wait_for(self._ready.wait(), LOGIN_WAIT_SECONDS)
        except TimeoutError:
            raise ToolError(BrowserErrorCode.PAGE_ERROR, "쇼핑몰에 로그인하는 중입니다. 같은 요청을 다시 보내 주세요") from None

    def _count(self) -> None:
        if self.ending is not None:
            raise ToolError(BrowserErrorCode.COMMAND_FINISHED, finished=True)
        now = self._clock()
        if not self.budget.use(now):
            limits = self.budget.limits
            over = f"시간 상한({limits.max_seconds:g}초)" if self.budget.timed_out(now) else f"행동 횟수 상한({limits.max_steps}번)"
            self.end(Ending.STEP_LIMIT)
            raise ToolError(BrowserErrorCode.STEP_LIMIT, f"{over}을 넘어 명령을 끝냈습니다", finished=True)

    async def _act(self, request: BrowserRequest) -> Outcome:
        if request.action == BrowserAction.OPEN:
            return await self._actions.open(request.path)
        if request.action == BrowserAction.CLICK:
            return await self._actions.click(request.ref)
        if request.action == BrowserAction.TYPE:
            return await self._actions.type(request.ref, request.text)
        return Outcome.OK                               # read: 지금 화면을 다시 읽기만 한다

    async def _abort(self) -> BrowserResponse:
        """그만두기. 로그인을 기다리지 않고, 횟수 · 시간 상한도 세지 않고 명령을 끝낸다. 이미 끝났으면 409 COMMAND_FINISHED."""
        async with self._lock:                      # 처리 중인 요청이 끝난 뒤 끝낸다
            if self.ending is not None:
                raise ToolError(BrowserErrorCode.COMMAND_FINISHED, finished=True)
            self.end(Ending.CANCELED)
            return self._response(page=None)

    def _finish(self) -> BrowserResponse:
        if not self._read_only:
            raise ToolError(BrowserErrorCode.INVALID_ACTION, "주문서 명령에는 finish 가 없습니다")
        if not is_answer_page(self.command, classify(self._session.mall_url, self._session.page.url)):
            raise ToolError(BrowserErrorCode.NOT_ANSWER_PAGE)
        self.end(Ending.ANSWER)
        return self._response(page=None)

    async def _read(self):
        """지금 화면 글. AI 가 볼 수 없는 화면에 있으면(되돌리지 못한 경우 등) 글을 주지 않고 PAGE_ERROR 로 답한다."""
        current = classify(self._session.mall_url, self._session.page.url)
        if current.kind == PageKind.CHECKOUT or navigation_error(current, self._read_only, by_click=True) is not None:
            raise ToolError(BrowserErrorCode.PAGE_ERROR)
        try:
            return await self._session.read()
        except (PageError, PrivatePageError):
            raise ToolError(BrowserErrorCode.PAGE_ERROR) from None

    def _response(self, page) -> BrowserResponse:
        return BrowserResponse(command_id=self.command.command_id, page=page, steps=self.budget.steps(self._clock()),
                               finished=page is None)

    @staticmethod
    def _message(code: BrowserErrorCode, request: BrowserRequest) -> str:
        if code == BrowserErrorCode.OUTSIDE_MALL and request.path:
            # 경로만 싣는다 (쿼리의 검색어 등은 뺀다). 계약 예시: "갈 수 없는 화면입니다: /mypage/address"
            return f"{MESSAGES[code]}: {mask_value(urlsplit(request.path).path)[:100]}"
        return MESSAGES[code]
