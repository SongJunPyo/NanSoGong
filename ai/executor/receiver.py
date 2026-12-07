"""명령 받기 · 처리 (#462 · #408). contracts/executor/README.md "주고받기".

POST /commands(executor/api.py)가 receive() 를 부른다. 명령이 진짜인지 확인해 HTTP 응답을 정하고, 처리할 명령은 뒤에서 처리한다.

받기 (contracts/executor/README.md 명령 받기 1 ~ 8. 1 본문 모양은 api 가 본다)
- 받은 토큰으로 Spring mall-session 을 불러 확인한다: 401 · 명령 값이 다름 → 401, 이미 결과를 받음 → 202 (아무것도 안 함),
  Spring 에 묻지 못함 → 503, 쇼핑몰 연결 필요 → 202 + NEEDS_AUTH 결과
- 같은 명령을 처리 중 → 202, 다른 명령을 처리 중 → 409 EXECUTOR_BUSY (한 번에 브라우저 하나)
- 그 뒤는 명령 기록(executor/commands.py)이 정한다: 만료 → EXPIRED 결과, 성공한 주문서의 재전송 → 같은 결과, 새 명령 → 처리
- 같은 commandId 에 다른 내용 → 400 COMMAND_CONFLICT
- 새 명령이 브라우저 도구 명령이면 202 전에 브라우저 도구 표에 "로그인 전"으로 올린다. 202 를 받은 Spring 이 워커를
  바로 시작하므로, 로그인 중에 온 워커 요청은 401 이 아니라 로그인을 기다린다
확인 · 결정은 한 번에 하나씩 한다 (잠금). 두 명령이 동시에 와도 하나만 처리한다.

처리 (뒤에서)
1. 연결 토큰으로 그 쇼핑몰에 로그인한다 (executor/login.py, 25초까지). 실패하면 그 결과 (기다리던 워커 요청은 409 COMMAND_FINISHED)
2. AI 워커가 브라우저 도구로 조작하는 명령이면 끝나기를 기다린다. 시간 상한이 지나면 STEP_LIMIT 으로 끝낸다
   (워커가 오지 않거나 멈춰도 끝난다). 상한 초과 → FAILED · STEP_LIMIT, 로그인 풀림 → NEEDS_AUTH · SESSION_EXPIRED,
   워커가 그만둠(abort) → FAILED · LOOKUP_ERROR
3. 그 밖의 끝(답 화면 · 주문서 도착)과 LIST_ORDERS 는 read_result 가 화면을 읽어 결과를 만든다
4. 브라우저를 닫고, 결과를 명령 기록에 남기고, Spring 에 보고한다
예상하지 못한 오류(브라우저가 죽음 · 화면을 읽지 못함 등)는 FAILED · LOOKUP_ERROR 로 보고한다.
🚨 주문서를 만든 뒤 화면을 읽지 못해도 LOOKUP_ERROR 다 (계약에 "만들었지만 읽지 못함"이 없다). 다시 보낸 명령이 주문서를
새로 만들면, 쇼핑몰이 결제되지 않은 이전 주문서를 만료시켜 결제할 수 있는 링크는 하나만 남는다 (#516 · #578).

read_result(화면에서 결과 읽기)는 부르는 쪽이 넣는다: 실행기는 executor/serve.py 의 read_result(executor/reading.py), 테스트는 가짜.
"""

import asyncio
import logging
from collections.abc import Awaitable, Callable, Coroutine
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path
from uuid import UUID

import httpx

from app.models.executor import (
    ExecutorCommand,
    ExecutorResult,
    ListOrdersCommand,
    ResultErrorCode,
    ResultStatus,
)
from executor.api import RunningCommands
from executor.commands import CommandLog, Receipt, failed_result
from executor.limits import limits_for
from executor.login import log_in, new_session
from executor.running import Ending, RunningCommand
from executor.session import MallSession
from executor.spring import (
    CommandFinished,
    CommandTokenRejected,
    LoginFailed,
    MallToken,
    SpringUnavailable,
    fetch_mall_token,
    report_result,
)

logger = logging.getLogger(__name__)

# 로그인(브라우저 띄우기 + 토큰 로그인)에 쓰는 최대 시간. 넘으면 FAILED · LOOKUP_ERROR.
# 로그인 중 워커 요청은 10초씩(running.LOGIN_WAIT_SECONDS) 기다리고 PAGE_ERROR 를 받으면 두 번까지 다시 보내므로 30초 안에 끝낸다
LOGIN_TIMEOUT_SECONDS = 25.0

# 화면을 읽어 결과를 만든다. ending 은 브라우저 도구 명령이 끝난 이유(ANSWER · CHECKOUT_CREATED), LIST_ORDERS 는 None
ResultReader = Callable[[ExecutorCommand, MallSession, Ending | None], Awaitable[ExecutorResult]]


@dataclass(frozen=True)
class Reply:
    """POST /commands 응답. 202 가 아니면 오류 코드가 있다."""

    status: int
    code: str | None = None


ACCEPTED = Reply(202)
INVALID_TOKEN = Reply(401, "INVALID_COMMAND_TOKEN")


class CommandReceiver:
    def __init__(self, spring: httpx.AsyncClient, mall_urls: dict[str, str], work_dir: Path,
                 read_result: ResultReader, now: Callable[[], datetime] = lambda: datetime.now(UTC)):
        self.running = RunningCommands()        # 브라우저 도구 API(executor/api.py)가 같이 쓴다
        self.log = CommandLog()
        self._spring = spring
        self._mall_urls = mall_urls
        self._work_dir = work_dir
        self._read_result = read_result
        self._now = now
        self._current: UUID | None = None       # 처리 중인 명령 (한 번에 하나)
        self._lock = asyncio.Lock()
        self._tasks: set[asyncio.Task] = set()

    async def receive(self, command: ExecutorCommand, token: str) -> Reply:
        """받은 명령을 확인하고 응답을 정한다. 202 면 필요한 처리 · 보고를 뒤에서 시작해 둔다."""
        async with self._lock:
            needs_auth: LoginFailed | None = None
            mall_token: MallToken | None = None
            try:
                mall_token = await fetch_mall_token(self._spring, command.command_id, token)
            except CommandTokenRejected:
                return INVALID_TOKEN
            except SpringUnavailable:
                return Reply(503, "SPRING_UNAVAILABLE")
            except CommandFinished:
                return ACCEPTED
            except LoginFailed as failure:
                needs_auth = failure            # 진짜 명령이다. 409 응답에는 명령 값이 없어 비교하지 않는다
            if mall_token is not None and not mall_token.matches(command):
                logger.warning("명령 확인 실패: 본문이 Spring 이 발급한 명령과 다름 %s", command.command_id)
                return INVALID_TOKEN

            if self._current not in (None, command.command_id):
                return Reply(409, "EXECUTOR_BUSY")
            decision = self.log.receive(command, self._now())     # 처리 중인 같은 명령이면 IN_PROGRESS · CONFLICT
            if decision.receipt == Receipt.CONFLICT:
                return Reply(400, "COMMAND_CONFLICT")
            if decision.receipt == Receipt.IN_PROGRESS:
                return ACCEPTED
            if decision.result is not None:                 # 만료 · 성공한 주문서의 재전송
                self._spawn(self._report(command, token, decision.result))
                return ACCEPTED
            try:
                if needs_auth is not None:
                    raise needs_auth
                session = new_session(mall_token, self._mall_urls, self._work_dir)
            except LoginFailed as failure:              # 쇼핑몰 연결 필요 · 모르는 쇼핑몰: 브라우저 없이 보고한다
                result = failed_result(command, failure.code, self._now(), failure.status)
                self.log.finish(result)
                self._spawn(self._report(command, token, result))
                return ACCEPTED
            running = None
            if not isinstance(command, ListOrdersCommand):
                # 202 전에 표에 올린다: 202 를 받은 Spring 이 워커를 바로 시작하므로, 로그인 전에 온 요청이
                # 401 이 아니라 로그인을 기다리게 한다 (워커는 401 을 고칠 수 없는 오류로 보고 멈춘다)
                running = RunningCommand(command, token, session, logged_in=False)
                self.running.add(running)
            self._current = command.command_id
            self._spawn(self._process(command, token, mall_token, session, running))
            return ACCEPTED

    async def drain(self) -> None:
        """뒤에서 하는 처리 · 보고가 모두 끝나기를 기다린다 (테스트 · 종료).

        아직 안 끝난 작업만 기다린다. 끝난 작업은 목록에서 빼는 처리(done 콜백)가 다음 차례로 예약되어 잠깐 남아 있을 수 있다.
        Python 3.12 의 gather 는 끝난 작업만 받으면 차례를 넘기지 않고 바로 돌아오므로, 목록 전체를 기다리면 그 처리가
        돌 기회가 없어 끝없이 돈다.
        """
        while pending := [task for task in self._tasks if not task.done()]:
            await asyncio.gather(*pending, return_exceptions=True)

    # ---------- 뒤에서 ----------

    def _spawn(self, work: Coroutine) -> None:
        task = asyncio.create_task(work)
        self._tasks.add(task)                   # 참조를 들고 있어야 도중에 사라지지 않는다
        task.add_done_callback(self._tasks.discard)

    async def _process(self, command: ExecutorCommand, token: str, mall_token: MallToken, session: MallSession,
                       running: RunningCommand | None) -> None:
        result = failed_result(command, ResultErrorCode.LOOKUP_ERROR, self._now())    # 예상하지 못한 오류일 때
        try:
            result = await self._run(command, mall_token, session, running)
        except Exception as error:
            # 오류 글에는 쇼핑몰 주소 · 화면 글이 들어갈 수 있어 종류만 남긴다
            logger.error("명령 처리 중 오류: %s %s", command.command_id, type(error).__name__)
        finally:
            # 결과를 만들 때까지는 워커의 늦은 요청에 409 COMMAND_FINISHED 로 답한다. 보고(최대 10분) 중에는
            # 같은 명령이 다시 와서 새로 처리할 수 있어야 하므로 그 전에 지운다
            self.running.remove(command.command_id)
            self.log.finish(result)
            self._current = None
        await self._report(command, token, result)

    async def _run(self, command: ExecutorCommand, mall_token: MallToken, session: MallSession,
                   running: RunningCommand | None) -> ExecutorResult:
        try:
            try:
                await asyncio.wait_for(log_in(session, mall_token), LOGIN_TIMEOUT_SECONDS)
            except TimeoutError:
                return failed_result(command, ResultErrorCode.LOOKUP_ERROR, self._now())
            except LoginFailed as failure:
                return failed_result(command, failure.code, self._now(), failure.status)
            ending = None
            if running is not None:
                running.mark_logged_in()
                ending = await self._wait_for_worker(command, running)
                if ending == Ending.STEP_LIMIT:
                    return failed_result(command, ResultErrorCode.STEP_LIMIT, self._now())
                if ending == Ending.LOGGED_OUT:
                    return failed_result(command, ResultErrorCode.SESSION_EXPIRED, self._now(), ResultStatus.NEEDS_AUTH)
                if ending == Ending.CANCELED:             # 워커가 그만뒀다 (abort). 읽을 답 화면이 없고 주문서도 만들지 않았다
                    return failed_result(command, ResultErrorCode.LOOKUP_ERROR, self._now())
            result = await self._read_result(command, session, ending)
            if (result.command_id, result.store_id, result.type) != (command.command_id, command.store_id, command.type):
                raise ValueError("결과가 처리한 명령과 다릅니다")
            return result
        finally:
            if running is not None and running.ending is None:
                running.end(Ending.ABORTED)     # 로그인을 기다리던 워커 요청은 409 COMMAND_FINISHED 를 받는다
            try:
                await session.close()
            except Exception as error:          # 닫다 난 오류가 보고할 결과(예: 쇼핑몰 재연결 필요)를 가리지 않게
                logger.warning("브라우저를 닫지 못했습니다: %s %s", command.command_id, type(error).__name__)

    async def _wait_for_worker(self, command: ExecutorCommand, running: RunningCommand) -> Ending:
        try:
            await asyncio.wait_for(running.wait_ended(), limits_for(command).max_seconds)
        except TimeoutError:
            running.end(Ending.STEP_LIMIT)
        await running.settle()                  # 처리 중이던 요청이 끝난 뒤 화면을 읽고 브라우저를 닫는다
        return running.ending

    async def _report(self, command: ExecutorCommand, token: str, result: ExecutorResult) -> None:
        await report_result(self._spring, token, result, command.expires_at)
