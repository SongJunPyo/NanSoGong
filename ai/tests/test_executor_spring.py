"""실행기 → Spring 연결 토큰 받기 (#462 · #465). Spring 대신 httpx.MockTransport 로 응답을 정한다. 브라우저를 쓰지 않는다.

응답 본문은 계약 예시(contracts/mall-connect/executor.*.json)를 그대로 쓴다. Spring 흐름 테스트가 같은 파일과 키를 비교한다.
"""

import asyncio
import json
import logging
from pathlib import Path
from uuid import UUID

import httpx
import pytest

from app.models.executor import ResultErrorCode, ResultStatus
from executor.spring import CommandTokenRejected, LoginFailed, fetch_mall_token

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "mall-connect"
COMMAND_TOKEN = "command-token-secret"


def contract(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


TOKEN_BODY = contract("executor.mall-session.response.json")
COMMAND_ID = UUID(TOKEN_BODY["commandId"])
ACCESS_TOKEN = TOKEN_BODY["accessToken"]


def fetch(handler):
    """handler(request) → httpx.Response 인 가짜 Spring 으로 연결 토큰을 받는다."""
    async def scenario():
        async with httpx.AsyncClient(base_url="http://spring", transport=httpx.MockTransport(handler)) as spring:
            return await fetch_mall_token(spring, COMMAND_ID, COMMAND_TOKEN)
    return asyncio.run(scenario())


def failed(handler) -> LoginFailed:
    with pytest.raises(LoginFailed) as caught:
        fetch(handler)
    return caught.value


def test_returns_token_and_calls_mall_session_with_command_token():
    seen = []

    def handler(request):
        seen.append(request)
        return httpx.Response(200, json=TOKEN_BODY)

    token = fetch(handler)

    assert (token.command_id, token.mall_key, token.access_token) == (COMMAND_ID, "saebyeok", ACCESS_TOKEN)
    assert seen[0].method == "GET"
    assert seen[0].url.path == f"/executor/commands/{COMMAND_ID}/mall-session"
    assert seen[0].headers["X-Command-Token"] == COMMAND_TOKEN
    assert ACCESS_TOKEN not in repr(token)                  # 로그에 찍혀도 연결 토큰은 보이지 않는다


@pytest.mark.parametrize("example, error", [
    ("executor.mall-session.auth-required.json", ResultErrorCode.AUTH_REQUIRED),
    ("executor.mall-session.session-expired.json", ResultErrorCode.SESSION_EXPIRED),
])
def test_mall_auth_conflict_is_needs_auth(example, error):
    failure = failed(lambda request: httpx.Response(409, json=contract(example)))
    assert (failure.status, failure.code) == (ResultStatus.NEEDS_AUTH, error)


def test_rejected_command_token_is_not_a_result():
    # 401 이면 명령을 처리하지 않는다. 같은 토큰으로는 결과도 보고할 수 없어 결과 코드로 바꾸지 않는다
    with pytest.raises(CommandTokenRejected):
        fetch(lambda request: httpx.Response(401, json=contract("executor.invalid-command-token.json")))


@pytest.mark.parametrize("response", [
    httpx.Response(500, json={"code": "INTERNAL_ERROR", "message": "x"}),
    httpx.Response(409, json={"code": "OTHER_CONFLICT", "message": "x"}),    # 다른 409 는 로그인 문제가 아니다
    httpx.Response(409, json={"code": ["MALL_AUTH_REQUIRED"]}),             # 코드가 글자가 아님
    httpx.Response(409, text="not json"),
    httpx.Response(200, text="not json"),
    httpx.Response(200, json={**TOKEN_BODY, "accessToken": ""}),
    httpx.Response(200, json={**TOKEN_BODY, "expiresAt": "2026-12-13T10:00:00"}),   # 오프셋 없는 시각
    httpx.Response(200, json={**TOKEN_BODY, "commandId": "00000000-0000-0000-0000-000000000000"}),
], ids=["500", "other-409", "409-code-not-str", "409-not-json", "200-not-json", "empty-token", "naive-time",
        "other-command"])
def test_other_responses_are_lookup_error(response):
    failure = failed(lambda request: response)
    assert (failure.status, failure.code) == (ResultStatus.FAILED, ResultErrorCode.LOOKUP_ERROR)


def test_connection_failure_is_lookup_error():
    def handler(request):
        raise httpx.ConnectError("refused", request=request)

    failure = failed(handler)
    assert (failure.status, failure.code) == (ResultStatus.FAILED, ResultErrorCode.LOOKUP_ERROR)


def test_tokens_are_not_logged_or_in_error(caplog):
    caplog.set_level(logging.DEBUG)
    body = json.dumps({**TOKEN_BODY, "commandId": "00000000-0000-0000-0000-000000000000"})

    failure = failed(lambda request: httpx.Response(200, text=body))

    for secret in (COMMAND_TOKEN, ACCESS_TOKEN):
        assert secret not in caplog.text
        assert secret not in str(failure)
