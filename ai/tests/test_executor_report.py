"""실행기 → Spring 결과 보고 (#462 · #408). Spring 대신 httpx.MockTransport, 기다림은 가짜 시계로 센다. 브라우저를 쓰지 않는다.

보고 본문은 계약 예시(contracts/executor/result.*.json)를 그대로 쓴다.
"""

import asyncio
import json
import logging
from datetime import UTC, datetime, timedelta
from pathlib import Path

import httpx
import pytest

from app.models.executor import RESULT_ADAPTER
from executor.spring import DEADLINE_MARGIN, TOKEN_GRACE, report_result

EXAMPLE = json.loads((Path(__file__).resolve().parents[2] / "contracts" / "executor" /
                      "result.create-checkout.succeeded.json").read_text(encoding="utf-8"))
RESULT = RESULT_ADAPTER.validate_python(EXAMPLE)
COMMAND_TOKEN = "command-token-secret"
START = datetime(2026, 12, 7, 10, 0, tzinfo=UTC)


class Clock:
    """sleep 하면 그만큼 시간이 간다. 실제로 기다리지 않는다."""

    def __init__(self) -> None:
        self.now = START
        self.slept: list[float] = []

    async def sleep(self, seconds: float) -> None:
        self.slept.append(seconds)
        self.now += timedelta(seconds=seconds)


def report(responses, expires_at=START + timedelta(minutes=10)):
    """responses 를 차례로 답하는 가짜 Spring 에 보고한다 (마지막 것은 계속 답한다). (결과, 받은 요청들, 시계)"""
    clock, seen = Clock(), []

    def handler(request):
        seen.append(request)
        answer = responses[min(len(seen), len(responses)) - 1]
        if isinstance(answer, Exception):
            raise answer
        return answer

    async def scenario():
        async with httpx.AsyncClient(base_url="http://spring", transport=httpx.MockTransport(handler)) as spring:
            return await report_result(spring, COMMAND_TOKEN, RESULT, expires_at, sleep=clock.sleep,
                                       now=lambda: clock.now)
    return asyncio.run(scenario()), seen, clock


def test_posts_result_as_contract_with_command_token():
    accepted, seen, clock = report([httpx.Response(200)])

    assert accepted is True
    assert seen[0].method == "POST"
    assert seen[0].url.path == f"/executor/commands/{EXAMPLE['commandId']}/result"
    assert seen[0].headers["X-Command-Token"] == COMMAND_TOKEN
    assert json.loads(seen[0].content) == EXAMPLE               # 계약 예시와 칸 · 값이 같다 (camelCase)
    assert clock.slept == []


@pytest.mark.parametrize("status, code", [
    (400, "VALIDATION_ERROR"), (401, "INVALID_COMMAND_TOKEN"), (409, "RESULT_CONFLICT"), (404, "NOT_FOUND"),
])
def test_client_errors_are_not_retried(status, code):
    accepted, seen, clock = report([httpx.Response(status, json={"code": code, "message": "x"})])

    assert accepted is False
    assert len(seen) == 1
    assert clock.slept == []


def test_server_errors_and_connection_failures_are_retried_with_growing_delay():
    def refused():
        return httpx.ConnectError("refused")

    accepted, seen, clock = report([httpx.Response(503), refused(), httpx.Response(500), httpx.Response(200)])

    assert accepted is True
    assert len(seen) == 4
    assert clock.slept == [5, 10, 20]


def test_delay_stops_growing_at_60_seconds():
    accepted, seen, clock = report([httpx.Response(503)] * 7 + [httpx.Response(200)],
                                   expires_at=START + timedelta(hours=1))

    assert accepted is True
    assert clock.slept == [5, 10, 20, 40, 60, 60, 60]


@pytest.mark.parametrize("status", [408, 429])
def test_temporary_client_errors_are_retried(status):
    accepted, seen, clock = report([httpx.Response(status), httpx.Response(200)])

    assert accepted is True
    assert clock.slept == [5]


def test_last_try_is_10_seconds_before_command_token_expires():
    expires_at = START + timedelta(minutes=1)                   # 토큰은 expiresAt + 10분 = 11분 뒤에 만료된다

    accepted, seen, clock = report([httpx.Response(503)], expires_at=expires_at)

    assert accepted is False
    # 마지막 기다림을 줄여 만료 10초 전에 한 번 더 보내고 멈춘다 (그 뒤에는 보내지 않는다)
    assert clock.now == expires_at + TOKEN_GRACE - DEADLINE_MARGIN
    assert clock.slept[-1] < 60
    assert len(seen) == len(clock.slept) + 1


def test_token_and_result_body_are_not_logged(caplog):
    caplog.set_level(logging.DEBUG)

    report([httpx.Response(503), httpx.Response(409, json={"code": "RESULT_CONFLICT", "message": "x"})])

    assert caplog.text                                          # 실패는 남긴다
    assert COMMAND_TOKEN not in caplog.text
    assert EXAMPLE["data"]["checkoutUrl"] not in caplog.text
