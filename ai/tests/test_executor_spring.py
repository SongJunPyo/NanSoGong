"""실행기 → Spring 연결 토큰 받기 · 명령 확인 (#462 · #465 · #408). Spring 대신 httpx.MockTransport 로 응답을 정한다.
브라우저를 쓰지 않는다.

응답 본문은 계약 예시(contracts/mall-connect/executor.*.json)를 그대로 쓴다.
🚨 명령 칸(commandStoreId · commandType · commandExpiresAt)은 #408 에서 정했고 Spring 이 아직 예시에 넣지 않았다. 여기서 더해 쓴다.
"""

import asyncio
import json
import logging
from datetime import UTC
from pathlib import Path

import httpx
import pytest

from app.models.executor import COMMAND_ADAPTER, ResultErrorCode, ResultStatus
from executor.spring import (
    CommandFinished,
    CommandTokenRejected,
    LoginFailed,
    SpringUnavailable,
    fetch_mall_token,
)

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"
COMMAND_TOKEN = "command-token-secret"


def contract(name: str) -> dict:
    return json.loads((CONTRACTS / "mall-connect" / name).read_text(encoding="utf-8"))


COMMAND = COMMAND_ADAPTER.validate_python(
    json.loads((CONTRACTS / "executor" / "command.lookup-product.json").read_text(encoding="utf-8")))
TOKEN_BODY = contract("executor.mall-session.response.json") | {
    "commandId": str(COMMAND.command_id),
    "commandStoreId": COMMAND.store_id,
    "commandType": COMMAND.type.value,
    "commandExpiresAt": COMMAND.expires_at.isoformat(),
}
ACCESS_TOKEN = TOKEN_BODY["accessToken"]


def fetch(handler):
    """handler(request) → httpx.Response 인 가짜 Spring 으로 연결 토큰을 받는다."""
    async def scenario():
        async with httpx.AsyncClient(base_url="http://spring", transport=httpx.MockTransport(handler)) as spring:
            return await fetch_mall_token(spring, COMMAND.command_id, COMMAND_TOKEN)
    return asyncio.run(scenario())


def test_returns_token_and_calls_mall_session_with_command_token():
    seen = []

    def handler(request):
        seen.append(request)
        return httpx.Response(200, json=TOKEN_BODY)

    token = fetch(handler)

    assert (token.mall_key, token.access_token) == ("saebyeok", ACCESS_TOKEN)
    assert token.matches(COMMAND)
    assert seen[0].method == "GET"
    assert seen[0].url.path == f"/executor/commands/{COMMAND.command_id}/mall-session"
    assert seen[0].headers["X-Command-Token"] == COMMAND_TOKEN
    assert ACCESS_TOKEN not in repr(token)                  # 로그에 찍혀도 연결 토큰은 보이지 않는다


@pytest.mark.parametrize("change", [
    {"commandId": "00000000-0000-0000-0000-000000000000"},
    {"commandStoreId": COMMAND.store_id + 1},
    {"commandType": "CREATE_CHECKOUT"},
    {"commandExpiresAt": "2026-11-30T10:20:00+09:00"},
], ids=["command-id", "store", "type", "expires-at"])
def test_token_of_another_command_does_not_match(change):
    token = fetch(lambda request: httpx.Response(200, json=TOKEN_BODY | change))
    assert not token.matches(COMMAND)


def test_same_instant_in_other_offset_matches():
    utc = COMMAND.expires_at.astimezone(UTC).isoformat()
    token = fetch(lambda request: httpx.Response(200, json=TOKEN_BODY | {"commandExpiresAt": utc}))
    assert token.matches(COMMAND)


@pytest.mark.parametrize("example, error", [
    ("executor.mall-session.auth-required.json", ResultErrorCode.AUTH_REQUIRED),
    ("executor.mall-session.session-expired.json", ResultErrorCode.SESSION_EXPIRED),
])
def test_mall_auth_conflict_is_needs_auth(example, error):
    with pytest.raises(LoginFailed) as caught:
        fetch(lambda request: httpx.Response(409, json=contract(example)))
    assert (caught.value.status, caught.value.code) == (ResultStatus.NEEDS_AUTH, error)


def test_rejected_command_token():
    with pytest.raises(CommandTokenRejected):
        fetch(lambda request: httpx.Response(401, json=contract("executor.invalid-command-token.json")))


def test_finished_command():
    with pytest.raises(CommandFinished):
        fetch(lambda request: httpx.Response(409, json={"code": "COMMAND_FINISHED", "message": "x"}))


@pytest.mark.parametrize("response", [
    httpx.Response(500, json={"code": "INTERNAL_ERROR", "message": "x"}),
    httpx.Response(403),
    httpx.Response(409, json={"code": "OTHER_CONFLICT", "message": "x"}),
    httpx.Response(409, json={"code": ["MALL_AUTH_REQUIRED"]}),             # 코드가 글자가 아님
    httpx.Response(409, text="not json"),
    httpx.Response(200, text="not json"),
    httpx.Response(200, json=TOKEN_BODY | {"accessToken": ""}),
    httpx.Response(200, json=TOKEN_BODY | {"expiresAt": "2026-12-13T10:00:00"}),   # 오프셋 없는 시각
    httpx.Response(200, json={k: v for k, v in TOKEN_BODY.items() if k != "commandType"}),
], ids=["500", "403", "other-409", "409-code-not-str", "409-not-json", "200-not-json", "empty-token", "naive-time",
        "no-command-type"])
def test_other_responses_are_spring_unavailable(response):
    with pytest.raises(SpringUnavailable):
        fetch(lambda request: response)


def test_connection_failure_is_spring_unavailable():
    def handler(request):
        raise httpx.ConnectError("refused", request=request)

    with pytest.raises(SpringUnavailable):
        fetch(handler)


def test_tokens_are_not_logged_or_in_error(caplog):
    caplog.set_level(logging.DEBUG)
    body = json.dumps(TOKEN_BODY | {"expiresAt": "not a time"})

    with pytest.raises(SpringUnavailable) as caught:
        fetch(lambda request: httpx.Response(200, text=body))

    for secret in (COMMAND_TOKEN, ACCESS_TOKEN):
        assert secret not in caplog.text
        assert secret not in str(caught.value)
