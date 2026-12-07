"""실행기 → Spring 호출 (#462). 명령 전용 토큰(X-Command-Token)으로 Spring 의 /executor/** 를 부른다.

    GET /executor/commands/{commandId}/mall-session      연결 토큰 (#465)
    200 { commandId, mallKey, accessToken, expiresAt } / 409 { code: MALL_AUTH_REQUIRED | MALL_SESSION_EXPIRED }

- 연결 토큰은 명령 메시지에 싣지 않고 명령마다 여기서 받는다 (docs/rules/architecture.md 미정 사항 "연결 토큰 보관")
- 실패는 결과 상태 · 오류 코드로 바꿔 LoginFailed 로 올린다 (contracts/executor 결과)
  - 쇼핑몰 연결 없음 · 끊음 → NEEDS_AUTH · AUTH_REQUIRED / 연결 만료 → NEEDS_AUTH · SESSION_EXPIRED
  - 그 밖(연결 실패 · 다른 상태 코드 · 모양이 틀린 응답) → FAILED · LOOKUP_ERROR
- 401 은 CommandTokenRejected. Spring 이 이 명령의 토큰을 받지 않으므로 명령을 처리하지 않는다
  (contracts/mall-connect/README.md 실행기 API). 같은 토큰으로는 결과도 보고할 수 없다

Playwright 를 쓰지 않는다 (CI 에서도 테스트가 돈다). 연결 토큰 · 명령 토큰은 로그 · 예외 메시지에 넣지 않는다.
"""

import logging
from uuid import UUID

import httpx
from pydantic import AwareDatetime, Field

from app.models.base import CamelModel
from app.models.executor import ResultErrorCode, ResultStatus

logger = logging.getLogger(__name__)

TOKEN_HEADER = "X-Command-Token"                # Spring CommandTokenFilter.HEADER (executor/api.py 는 Playwright 를 불러와 가져오지 않는다)

NEEDS_AUTH_CODES = {
    "MALL_AUTH_REQUIRED": ResultErrorCode.AUTH_REQUIRED,
    "MALL_SESSION_EXPIRED": ResultErrorCode.SESSION_EXPIRED,
}


class MallToken(CamelModel):
    command_id: UUID
    mall_key: str = Field(min_length=1)
    access_token: str = Field(min_length=1, repr=False)
    expires_at: AwareDatetime


class LoginFailed(Exception):
    """쇼핑몰에 로그인하지 못해 명령을 시작하지 못했다. 이 상태 · 오류 코드로 결과를 보고한다."""

    def __init__(self, status: ResultStatus, code: ResultErrorCode):
        super().__init__(f"{status.value} {code.value}")
        self.status = status
        self.code = code


class CommandTokenRejected(Exception):
    """Spring 이 명령 전용 토큰을 받지 않았다 (401: 없음 · 틀림 · 만료 · 폐기). 명령을 처리하지 않는다."""


def lookup_error(reason: str) -> LoginFailed:
    logger.warning("명령 시작 실패: %s", reason)     # 토큰 · 응답 본문은 남기지 않는다
    return LoginFailed(ResultStatus.FAILED, ResultErrorCode.LOOKUP_ERROR)


async def fetch_mall_token(spring: httpx.AsyncClient, command_id: UUID, command_token: str) -> MallToken:
    """이 명령의 연결 토큰을 받는다. spring 은 base_url 이 Spring 주소인 클라이언트다."""
    try:
        response = await spring.get(f"/executor/commands/{command_id}/mall-session",
                                    headers={TOKEN_HEADER: command_token})
    except httpx.HTTPError:
        raise lookup_error("Spring 연결 실패") from None
    if response.status_code == 401:
        logger.warning("명령 시작 실패: Spring 이 명령 토큰을 받지 않음")
        raise CommandTokenRejected()
    if response.status_code == 409 and (code := _error_code(response)) in NEEDS_AUTH_CODES:
        raise LoginFailed(ResultStatus.NEEDS_AUTH, NEEDS_AUTH_CODES[code])
    if response.status_code != 200:
        raise lookup_error(f"연결 토큰 응답 {response.status_code}")
    try:
        token = MallToken.model_validate_json(response.content)
    except ValueError:
        raise lookup_error("연결 토큰 응답 모양이 틀림") from None
    if token.command_id != command_id:
        raise lookup_error("연결 토큰 응답의 명령 번호가 다름")
    return token


def _error_code(response: httpx.Response) -> str | None:
    try:
        body = response.json()
    except ValueError:
        return None
    code = body.get("code") if isinstance(body, dict) else None
    return code if isinstance(code, str) else None
