"""실행기 명령 받기 · 처리 흐름 (#462 · #408, contracts/executor/README.md 주고받기).

Spring 은 httpx.MockTransport(mall-session · 결과 받기), 쇼핑몰은 가짜 쇼핑몰 서버(tests/fake_mall_site.py), 브라우저는 실제 Chromium 이다.
AI 워커 대신 테스트가 브라우저 도구(POST /commands/{id}/browser)를 부른다. 화면에서 결과를 읽는 부분(#516 뒤)은 가짜 read_result 다.
Playwright 나 Chromium 이 없으면 건너뛴다.
"""

import asyncio
import json
from datetime import UTC, datetime, timedelta
from pathlib import Path
from uuid import uuid4

import httpx
import pytest

pytest.importorskip("playwright")

from app.models.executor import COMMAND_ADAPTER, RESULT_ADAPTER, ResultErrorCode, ResultStatus  # noqa: E402
from executor.api import TOKEN_HEADER, create_app  # noqa: E402
from executor.limits import Limits  # noqa: E402
from executor.receiver import CommandReceiver  # noqa: E402
from executor.running import Ending  # noqa: E402
from executor.session import PROFILE_PREFIX  # noqa: E402
from tests.fake_mall_site import GOOD_TOKEN, FakeSite, run, shop_pages  # noqa: E402

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "executor"
TOKEN = "command-token-for-test"


def example(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


def command(name="command.lookup-product.json", expires_in=timedelta(minutes=10), **change):
    """계약 예시 명령을 새 commandId · 지금 시각으로 만든다."""
    expires_at = datetime.now(UTC) + expires_in
    body = example(name) | {"commandId": str(uuid4()), "issuedAt": (expires_at - timedelta(minutes=15)).isoformat(),
                            "expiresAt": expires_at.isoformat()} | change
    return COMMAND_ADAPTER.validate_python(body)


def lookup(**change):
    return command(payload={"productId": "5100201"}, **change)


def list_orders():
    return command(type="LIST_ORDERS", payload={"orderedFrom": "2026-12-01T00:00:00+09:00"})


def token_body(cmd, access_token=GOOD_TOKEN) -> dict:
    return {"commandId": str(cmd.command_id), "mallKey": "saebyeok", "accessToken": access_token,
            "expiresAt": "2099-01-01T00:00:00Z", "commandStoreId": cmd.store_id, "commandType": cmd.type.value,
            "commandExpiresAt": cmd.expires_at.isoformat()}


def succeeded(cmd, name="result.lookup-product.succeeded.json"):
    return RESULT_ADAPTER.validate_python(example(name) | {"commandId": str(cmd.command_id), "storeId": cmd.store_id})


@pytest.fixture
def mall():
    other = FakeSite()
    site = FakeSite(shop_pages(other.url))
    yield site
    site.close()
    other.close()


class Harness:
    """가짜 Spring + 실행기 앱. spring_answers(cmd) 가 mall-session 응답을 정한다 (기본: 맞는 연결 토큰)."""

    def __init__(self, mall, work_dir, reader=None, spring_answers=None):
        self.sent = {}                              # commandId → 보낸 명령
        self.results = []                           # Spring 이 받은 결과 (JSON)
        self.reads = []                             # read_result 가 불린 (명령, 끝난 이유)
        self.spring_answers = spring_answers or (lambda cmd: httpx.Response(200, json=token_body(cmd)))
        self.reader = reader or (lambda cmd, ending: succeeded(cmd))
        self.spring = httpx.AsyncClient(base_url="http://spring", transport=httpx.MockTransport(self._spring))
        self.receiver = CommandReceiver(self.spring, {"saebyeok": mall.url}, work_dir, self._read)
        self.client = httpx.AsyncClient(transport=httpx.ASGITransport(app=create_app(self.receiver.running, self.receiver)),
                                        base_url="http://executor")
        self.work_dir = work_dir

    def _spring(self, request):
        command_id = request.url.path.split("/")[3]
        if request.url.path.endswith("/mall-session"):
            assert request.headers[TOKEN_HEADER] == TOKEN
            return self.spring_answers(self.sent[command_id])
        self.results.append(json.loads(request.content))
        return httpx.Response(200)

    async def _read(self, cmd, session, ending):
        self.reads.append((cmd.command_id, ending))
        return self.reader(cmd, ending)

    async def send(self, cmd, token=TOKEN, content=None) -> httpx.Response:
        self.sent[str(cmd.command_id)] = cmd
        headers = {TOKEN_HEADER: token} if token else {}
        return await self.client.post("/commands", content=content or cmd.model_dump_json(), headers=headers)

    async def tool(self, cmd, action, path=None) -> httpx.Response:
        body = {"action": action, "path": path, "ref": None, "text": None}
        return await self.client.post(f"/commands/{cmd.command_id}/browser", json=body, headers={TOKEN_HEADER: TOKEN})

    async def answer(self, cmd):
        """AI 워커처럼 상품 화면을 열고 끝낸다 (끝내지 않으면 시간 상한 120초까지 기다린다)."""
        await self.until_running(cmd)
        assert (await self.tool(cmd, "open", "/goods/5100201")).status_code == 200
        assert (await self.tool(cmd, "finish")).status_code == 200

    async def until_running(self, cmd):
        for _ in range(200):
            if self.receiver.running.get(cmd.command_id) is not None:
                return
            await asyncio.sleep(0.05)
        raise AssertionError("명령이 브라우저 도구 표에 올라오지 않았습니다")

    async def close(self):
        await self.receiver.drain()
        await self.client.aclose()
        await self.spring.aclose()


def scenario(mall, tmp_path, **options):
    def decorate(body):
        async def main():
            harness = Harness(mall, tmp_path, **options)
            try:
                await body(harness)
            finally:
                await harness.close()
        run(main())
    return decorate


def result_of(harness, cmd) -> dict:
    [result] = [r for r in harness.results if r["commandId"] == str(cmd.command_id)]
    return result


# ---------- 확인 · 응답 (브라우저를 띄우지 않는다) ----------


def test_invalid_body_is_400(mall, tmp_path):
    @scenario(mall, tmp_path)
    async def _(h):
        response = await h.send(lookup(), content=b'{"commandId": "x"}')
        assert (response.status_code, response.json()["code"]) == (400, "INVALID_COMMAND")


def test_missing_token_is_401(mall, tmp_path):
    @scenario(mall, tmp_path)
    async def _(h):
        response = await h.send(lookup(), token=None)
        assert (response.status_code, response.json()["code"]) == (401, "INVALID_COMMAND_TOKEN")


@pytest.mark.parametrize("answer", [
    lambda cmd: httpx.Response(401, json={"code": "INVALID_COMMAND_TOKEN", "message": "x"}),
    lambda cmd: httpx.Response(200, json=token_body(cmd) | {"commandType": "CREATE_CHECKOUT"}),
], ids=["spring-401", "other-command"])
def test_fake_command_is_401_and_not_processed(mall, tmp_path, answer):
    @scenario(mall, tmp_path, spring_answers=answer)
    async def _(h):
        response = await h.send(lookup())
        await h.receiver.drain()
        assert (response.status_code, response.json()["code"]) == (401, "INVALID_COMMAND_TOKEN")
        assert h.results == []
        assert mall.hits == []


def test_spring_down_is_503(mall, tmp_path):
    @scenario(mall, tmp_path, spring_answers=lambda cmd: httpx.Response(500))
    async def _(h):
        response = await h.send(lookup())
        assert (response.status_code, response.json()["code"]) == (503, "SPRING_UNAVAILABLE")


def test_finished_command_is_202_and_nothing_happens(mall, tmp_path):
    answer = lambda cmd: httpx.Response(409, json={"code": "COMMAND_FINISHED", "message": "x"})  # noqa: E731

    @scenario(mall, tmp_path, spring_answers=answer)
    async def _(h):
        response = await h.send(lookup())
        await h.receiver.drain()
        assert response.status_code == 202
        assert h.results == []
        assert mall.hits == []


def test_mall_not_connected_reports_needs_auth_without_browser(mall, tmp_path):
    answer = lambda cmd: httpx.Response(409, json={"code": "MALL_AUTH_REQUIRED", "message": "x"})  # noqa: E731

    @scenario(mall, tmp_path, spring_answers=answer)
    async def _(h):
        cmd = lookup()
        assert (await h.send(cmd)).status_code == 202
        await h.receiver.drain()
        result = result_of(h, cmd)
        assert (result["status"], result["errorCode"]) == ("NEEDS_AUTH", "AUTH_REQUIRED")
        assert mall.hits == []


def test_expired_command_reports_expired_without_browser(mall, tmp_path):
    @scenario(mall, tmp_path)
    async def _(h):
        cmd = lookup(expires_in=timedelta(seconds=-1))
        assert (await h.send(cmd)).status_code == 202
        await h.receiver.drain()
        result = result_of(h, cmd)
        assert (result["status"], result["errorCode"]) == ("FAILED", "EXPIRED")
        assert mall.hits == []


def test_resent_successful_checkout_reports_the_same_checkout(mall, tmp_path):
    @scenario(mall, tmp_path)
    async def _(h):
        cmd = command("command.create-checkout.json")
        stored = succeeded(cmd, "result.create-checkout.succeeded.json")
        h.receiver.log.receive(cmd, datetime.now(UTC))          # 앞에서 이 주문서를 만들었다
        h.receiver.log.finish(stored)

        assert (await h.send(cmd)).status_code == 202
        await h.receiver.drain()
        assert result_of(h, cmd) == stored.model_dump(mode="json")
        assert mall.hits == []                                  # 주문서를 새로 만들지 않는다


def test_same_command_id_with_other_content_is_400(mall, tmp_path):
    @scenario(mall, tmp_path)
    async def _(h):
        cmd = lookup()
        h.receiver.log.receive(cmd.model_copy(update={"payload": cmd.payload.model_copy(update={"product_id": "9"})}),
                               datetime.now(UTC))
        response = await h.send(cmd)
        assert (response.status_code, response.json()["code"]) == (400, "COMMAND_CONFLICT")


# ---------- 처리 (실제 Chromium) ----------


def test_lookup_runs_until_worker_finishes_then_reports_read_result(mall, tmp_path):
    @scenario(mall, tmp_path)
    async def _(h):
        cmd = lookup()
        assert (await h.send(cmd)).status_code == 202
        await h.answer(cmd)
        await h.receiver.drain()

        assert h.reads == [(cmd.command_id, Ending.ANSWER)]
        assert result_of(h, cmd) == succeeded(cmd).model_dump(mode="json")
        assert h.receiver.running.get(cmd.command_id) is None
        assert list(tmp_path.glob(f"{PROFILE_PREFIX}*")) == []      # 브라우저를 닫고 임시 폴더를 지웠다


def test_one_command_at_a_time(mall, tmp_path):
    @scenario(mall, tmp_path)
    async def _(h):
        first, second = lookup(), lookup()
        assert (await h.send(first)).status_code == 202
        await h.until_running(first)

        busy = await h.send(second)
        assert (busy.status_code, busy.json()["code"]) == (409, "EXECUTOR_BUSY")
        assert (await h.send(first)).status_code == 202             # 같은 명령의 재전송: 새로 시작하지 않는다
        changed = first.model_copy(update={"payload": first.payload.model_copy(update={"product_id": "9"})})
        conflict = await h.send(changed)                            # 처리 중인 번호에 다른 내용
        assert (conflict.status_code, conflict.json()["code"]) == (400, "COMMAND_CONFLICT")
        h.sent[str(first.command_id)] = first

        await h.answer(first)
        await h.receiver.drain()
        assert len(h.results) == 1 and len(h.reads) == 1

        assert (await h.send(second)).status_code == 202            # 끝난 뒤에는 받는다
        await h.answer(second)


def test_worker_that_never_finishes_ends_with_step_limit(mall, tmp_path, monkeypatch):
    monkeypatch.setattr("executor.receiver.limits_for", lambda cmd: Limits(max_steps=20, max_seconds=1.0))

    @scenario(mall, tmp_path)
    async def _(h):
        cmd = lookup()
        assert (await h.send(cmd)).status_code == 202
        await h.receiver.drain()

        result = result_of(h, cmd)
        assert (result["status"], result["errorCode"]) == ("FAILED", "STEP_LIMIT")
        assert h.reads == []


def test_mall_login_failure_reports_needs_auth(mall, tmp_path):
    answer = lambda cmd: httpx.Response(200, json=token_body(cmd, access_token="expired-token"))  # noqa: E731

    @scenario(mall, tmp_path, spring_answers=answer)
    async def _(h):
        cmd = lookup()
        assert (await h.send(cmd)).status_code == 202
        await h.receiver.drain()

        result = result_of(h, cmd)
        assert (result["status"], result["errorCode"]) == ("NEEDS_AUTH", "SESSION_EXPIRED")


def test_reader_error_reports_lookup_error_and_closes_browser(mall, tmp_path):
    def broken(cmd, ending):
        raise RuntimeError("화면을 읽지 못함")

    @scenario(mall, tmp_path, reader=broken)
    async def _(h):
        cmd = lookup()
        await h.send(cmd)
        await h.answer(cmd)
        await h.receiver.drain()

        result = result_of(h, cmd)
        assert (result["status"], result["errorCode"]) == ("FAILED", "LOOKUP_ERROR")
        assert list(tmp_path.glob(f"{PROFILE_PREFIX}*")) == []
        following = lookup()
        assert (await h.send(following)).status_code == 202         # 다음 명령을 받는다
        await h.answer(following)


def test_list_orders_is_read_without_worker(mall, tmp_path):
    @scenario(mall, tmp_path, reader=lambda cmd, ending: succeeded(cmd, "result.list-orders.paid.json"))
    async def _(h):
        cmd = list_orders()
        assert (await h.send(cmd)).status_code == 202
        await h.receiver.drain()

        assert h.reads == [(cmd.command_id, None)]
        assert result_of(h, cmd)["status"] == ResultStatus.SUCCEEDED
        assert h.receiver.running.get(cmd.command_id) is None


def test_result_of_another_command_from_reader_is_lookup_error(mall, tmp_path):
    @scenario(mall, tmp_path, reader=lambda cmd, ending: succeeded(lookup()))
    async def _(h):
        cmd = lookup()
        await h.send(cmd)
        await h.answer(cmd)
        await h.receiver.drain()

        assert result_of(h, cmd)["errorCode"] == ResultErrorCode.LOOKUP_ERROR
