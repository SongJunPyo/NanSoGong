"""실행기 → Spring 호출 (#462). 명령 전용 토큰(X-Command-Token)으로 Spring 의 /executor/** 를 부른다.

    GET /executor/commands/{commandId}/mall-session      연결 토큰 · 명령 확인 (#465 · #408)
    200 { commandId, mallKey, accessToken, expiresAt, commandStoreId, commandType, commandExpiresAt }
    409 { code: MALL_AUTH_REQUIRED | MALL_SESSION_EXPIRED | COMMAND_FINISHED }

- 연결 토큰은 명령 메시지에 싣지 않고 명령마다 여기서 받는다 (docs/rules/architecture.md 미정 사항 "연결 토큰 보관")
- 받은 명령이 진짜인지도 이 응답으로 확인한다 (contracts/executor/README.md 명령 받기). 응답에 따라 올리는 것
  - 401 → CommandTokenRejected (가짜 명령. 같은 토큰으로는 결과도 보고할 수 없다)
  - 409 COMMAND_FINISHED → CommandFinished (Spring 이 이미 결과를 받았다)
  - 409 쇼핑몰 연결 없음 · 끊음 → LoginFailed(NEEDS_AUTH · AUTH_REQUIRED) / 연결 만료 → LoginFailed(NEEDS_AUTH · SESSION_EXPIRED)
  - 그 밖(연결 실패 · 다른 상태 코드 · 모양이 틀린 응답) → SpringUnavailable (확인하지 못했다)

    POST /executor/commands/{commandId}/result           결과 보고 (contracts/executor/README.md 결과 보고)
    2xx 끝 / 4xx 다시 보내지 않음 / 5xx · 408 · 429 · 연결 실패 → 5초부터 두 배씩(최대 60초) 토큰 만료 10초 전까지 다시 보냄

Playwright 를 쓰지 않는다 (Chromium 없이도 테스트가 돈다). 연결 토큰 · 명령 토큰은 로그 · 예외 메시지에 넣지 않는다.
결과 본문도 로그에 넣지 않는다 (주문서 링크가 들어 있다).
"""

import asyncio
import logging
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime, timedelta
from uuid import UUID

import httpx
from pydantic import AwareDatetime, Field

from app.models.base import CamelModel
from app.models.executor import CommandType, Count, ExecutorCommand, ExecutorResult, ResultErrorCode, ResultStatus

logger = logging.getLogger(__name__)

TOKEN_HEADER = "X-Command-Token"                # Spring CommandTokenFilter.HEADER (executor/api.py 는 Playwright 를 불러와 가져오지 않는다)
TOKEN_GRACE = timedelta(minutes=10)             # 명령 전용 토큰은 명령 expiresAt + 10분까지 유효하다
FIRST_RETRY_SECONDS = 5.0
MAX_RETRY_SECONDS = 60.0
DEADLINE_MARGIN = timedelta(seconds=10)         # 요청 시간 · Spring 과의 시계 차이. 토큰 만료 이만큼 전까지만 보낸다
RETRY_STATUSES = {408, 429}                     # 4xx 중 잠시 뒤 다시 보내면 되는 것 (5xx 와 같이 다룬다)

NEEDS_AUTH_CODES = {
    "MALL_AUTH_REQUIRED": ResultErrorCode.AUTH_REQUIRED,
    "MALL_SESSION_EXPIRED": ResultErrorCode.SESSION_EXPIRED,
}


class MallToken(CamelModel):
    command_id: UUID
    mall_key: str = Field(min_length=1)
    access_token: str = Field(min_length=1, repr=False)
    expires_at: AwareDatetime                   # 연결 토큰의 만료 시각
    command_store_id: Count                     # 아래 셋은 Spring 이 발급한 명령의 값 (받은 명령 본문과 비교한다)
    command_type: CommandType
    command_expires_at: AwareDatetime

    def matches(self, command: ExecutorCommand) -> bool:
        """받은 명령 본문이 Spring 이 이 토큰으로 발급한 명령과 같은지."""
        return (self.command_id, self.command_store_id, self.command_type, self.command_expires_at) == (
            command.command_id, command.store_id, command.type, command.expires_at)


class LoginFailed(Exception):
    """쇼핑몰에 로그인하지 못해 명령을 시작하지 못했다. 이 상태 · 오류 코드로 결과를 보고한다."""

    def __init__(self, status: ResultStatus, code: ResultErrorCode):
        super().__init__(f"{status.value} {code.value}")
        self.status = status
        self.code = code


class CommandTokenRejected(Exception):
    """Spring 이 명령 전용 토큰을 받지 않았다 (401: 없음 · 틀림 · 만료 · 폐기). 명령을 처리하지 않는다."""


class CommandFinished(Exception):
    """Spring 이 이 명령의 결과를 이미 받았다 (409 COMMAND_FINISHED). 다시 처리하지 않는다."""


class SpringUnavailable(Exception):
    """Spring 에 물어보지 못했다 (연결 실패 · 예상하지 못한 응답). 명령이 진짜인지 모른다."""


def lookup_error(reason: str) -> LoginFailed:
    logger.warning("명령 시작 실패: %s", reason)     # 토큰 · 응답 본문은 남기지 않는다
    return LoginFailed(ResultStatus.FAILED, ResultErrorCode.LOOKUP_ERROR)


async def fetch_mall_token(spring: httpx.AsyncClient, command_id: UUID, command_token: str) -> MallToken:
    """이 명령의 연결 토큰을 받는다. spring 은 base_url 이 Spring 주소인 클라이언트다."""
    try:
        response = await spring.get(f"/executor/commands/{command_id}/mall-session",
                                    headers={TOKEN_HEADER: command_token})
    except httpx.HTTPError:
        raise _unavailable("연결 실패") from None
    if response.status_code == 401:
        logger.warning("명령 확인 실패: Spring 이 명령 토큰을 받지 않음 %s", command_id)
        raise CommandTokenRejected()
    code = _error_code(response) if response.status_code == 409 else None
    if code == "COMMAND_FINISHED":
        raise CommandFinished()
    if code in NEEDS_AUTH_CODES:
        raise LoginFailed(ResultStatus.NEEDS_AUTH, NEEDS_AUTH_CODES[code])
    if response.status_code != 200:
        raise _unavailable(f"응답 {response.status_code}")
    try:
        return MallToken.model_validate_json(response.content)
    except ValueError:
        raise _unavailable("응답 모양이 틀림") from None


def _unavailable(reason: str) -> SpringUnavailable:
    logger.warning("명령 확인 실패: Spring mall-session %s", reason)     # 토큰 · 응답 본문은 남기지 않는다
    return SpringUnavailable()


async def report_result(spring: httpx.AsyncClient, command_token: str, result: ExecutorResult,
                        command_expires_at: datetime,
                        sleep: Callable[[float], Awaitable[None]] = asyncio.sleep,
                        now: Callable[[], datetime] = lambda: datetime.now(UTC)) -> bool:
    """결과를 Spring 에 보고한다. Spring 이 받았으면 True, 받지 않았거나 토큰 만료 전까지 보내지 못했으면 False."""
    path = f"/executor/commands/{result.command_id}/result"
    body = result.model_dump(mode="json")
    deadline = command_expires_at + TOKEN_GRACE - DEADLINE_MARGIN
    delay = FIRST_RETRY_SECONDS
    while True:
        try:
            response = await spring.post(path, json=body, headers={TOKEN_HEADER: command_token})
            if response.is_success:
                return True
            if response.status_code < 500 and response.status_code not in RETRY_STATUSES:
                # 400 모양 · 401 토큰 · 409 다른 결과가 이미 있음. 같은 결과를 다시 보내도 달라지지 않는다
                logger.warning("결과 보고 거절: %s %s %s", result.command_id, response.status_code, _error_code(response))
                return False
            reason = f"응답 {response.status_code}"
        except httpx.HTTPError:
            reason = "연결 실패"
        left = (deadline - now()).total_seconds()
        if left <= 0:
            logger.error("결과 보고 포기 (토큰 만료 전 마지막 시도 실패): %s %s", result.command_id, reason)
            return False
        wait = min(delay, left)                 # 남은 시간이 짧으면 덜 기다리고 마지막으로 한 번 더 보낸다
        logger.warning("결과 보고 실패, %g초 뒤 다시: %s %s", wait, result.command_id, reason)
        await sleep(wait)
        delay = min(delay * 2, MAX_RETRY_SECONDS)


def _error_code(response: httpx.Response) -> str | None:
    try:
        body = response.json()
    except ValueError:
        return None
    code = body.get("code") if isinstance(body, dict) else None
    return code if isinstance(code, str) else None
