"""실행기 명령 받기 · 처리 흐름 (#462 · #408, contracts/executor/README.md 주고받기).

Spring 은 httpx.MockTransport(mall-session · 결과 받기), 쇼핑몰은 가짜 쇼핑몰 서버(tests/fake_mall_site.py), 브라우저는 실제 Chromium 이다.
AI 워커 대신 테스트가 브라우저 도구(POST /commands/{id}/browser)를 부른다. 화면에서 결과를 읽는 부분(#516 뒤)은 가짜 read_result 다.
Playwright 나 Chromium 이 없으면 건너뛴다.
"""

import asyncio
import json
import threading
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
from executor.session import PROFILE_PREFIX, MallSession  # noqa: E402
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


@pytest.fixture
def slow_login_mall():
    """토큰 로그인 응답이 1초 늦은 쇼핑몰. 워커 요청이 로그인 중에 도착하게 한다."""
    other = FakeSite()
    site = FakeSite(shop_pages(other.url), delays={"/api/connect/session": 1.0})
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
        """AI 워커처럼 202 직후 바로 상품 화면을 열고 끝낸다 (로그인을 기다리지 않고 보낸다).
        끝내지 않으면 시간 상한 120초까지 기다린다."""
        assert (await self.tool(cmd, "open", "/goods/5100201")).status_code == 200
        assert (await self.tool(cmd, "finish")).status_code == 200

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


def test_worker_request_during_login_waits_for_login(slow_login_mall, tmp_path):
    # 202 를 받은 Spring 이 워커를 바로 시작한다. 워커의 첫 요청이 로그인 중에 와도 401 이 아니라 로그인 뒤에 처리된다
    @scenario(slow_login_mall, tmp_path)
    async def _(h):
        cmd = lookup()
        assert (await h.send(cmd)).status_code == 202
        assert h.receiver.running.get(cmd.command_id) is not None   # 202 때 이미 표에 있다

        opened = await h.tool(cmd, "open", "/goods/5100201")
        assert opened.status_code == 200
        assert opened.json()["steps"]["used"] == 1                  # 로그인을 기다린 시간은 상한에 넣지 않는다
        assert slow_login_mall.paths().index("/api/connect/session") < slow_login_mall.paths().index("/goods/5100201")
        assert (await h.tool(cmd, "finish")).status_code == 200
        await h.receiver.drain()
        assert result_of(h, cmd)["status"] == "SUCCEEDED"


def test_worker_waiting_for_failed_login_gets_command_finished(slow_login_mall, tmp_path):
    answer = lambda cmd: httpx.Response(200, json=token_body(cmd, access_token="expired-token"))  # noqa: E731

    @scenario(slow_login_mall, tmp_path, spring_answers=answer)
    async def _(h):
        cmd = lookup()
        assert (await h.send(cmd)).status_code == 202

        waited = await h.tool(cmd, "open", "/goods/5100201")         # 로그인 중에 와서 기다렸다가 끝났다는 답을 받는다
        assert (waited.status_code, waited.json()["code"], waited.json()["finished"]) == (409, "COMMAND_FINISHED", True)
        await h.receiver.drain()
        result = result_of(h, cmd)
        assert (result["status"], result["errorCode"]) == ("NEEDS_AUTH", "SESSION_EXPIRED")
        assert "/goods/5100201" not in slow_login_mall.paths()


def test_login_wait_is_capped_so_worker_can_resend(slow_login_mall, tmp_path, monkeypatch):
    # 워커는 요청 하나를 30초까지 기다린다. 로그인이 오래 걸리면 실행기는 PAGE_ERROR 로 먼저 답하고, 워커가 다시 보낸다
    monkeypatch.setattr("executor.running.LOGIN_WAIT_SECONDS", 0.2)

    @scenario(slow_login_mall, tmp_path)
    async def _(h):
        cmd = lookup()
        assert (await h.send(cmd)).status_code == 202

        early = await h.tool(cmd, "open", "/goods/5100201")
        assert (early.status_code, early.json()["code"], early.json()["finished"]) == (502, "PAGE_ERROR", False)
        for _ in range(20):                                         # 워커처럼 다시 보낸다 (로그인은 1초 걸린다)
            again = await h.tool(cmd, "open", "/goods/5100201")
            if again.status_code == 200:
                break
        assert again.status_code == 200
        assert again.json()["steps"]["used"] == 1                   # 로그인 중에 받은 PAGE_ERROR 는 세지 않는다
        assert (await h.tool(cmd, "finish")).status_code == 200


def test_login_taking_too_long_is_lookup_error(slow_login_mall, tmp_path, monkeypatch):
    monkeypatch.setattr("executor.receiver.LOGIN_TIMEOUT_SECONDS", 0.5)

    @scenario(slow_login_mall, tmp_path)
    async def _(h):
        cmd = lookup()
        assert (await h.send(cmd)).status_code == 202

        waited = await h.tool(cmd, "open", "/goods/5100201")
        assert (waited.status_code, waited.json()["code"]) == (409, "COMMAND_FINISHED")
        await h.receiver.drain()
        result = result_of(h, cmd)
        assert (result["status"], result["errorCode"]) == ("FAILED", "LOOKUP_ERROR")
        assert list(tmp_path.glob(f"{PROFILE_PREFIX}*")) == []


def test_worker_abort_reports_lookup_error_and_frees_the_executor(mall, tmp_path):
    """워커가 그만두면(abort, #580) 바로 FAILED · LOOKUP_ERROR 로 보고하고, 다음 명령을 받을 수 있다 (EXECUTOR_BUSY 가 아니다)."""
    @scenario(mall, tmp_path)
    async def _(h):
        first, second = lookup(), lookup(commandId=str(uuid4()))
        assert (await h.send(first)).status_code == 202
        assert (await h.tool(first, "open", "/goods/5100201")).status_code == 200

        aborted = await h.tool(first, "abort")
        await h.receiver.drain()

        assert (aborted.status_code, aborted.json()["finished"]) == (200, True)
        result = result_of(h, first)
        assert (result["status"], result["errorCode"], result["data"]) == ("FAILED", "LOOKUP_ERROR", None)
        assert (await h.send(second)).status_code == 202                  # 실행기가 비었다
        await h.answer(second)
        await h.receiver.drain()


def test_close_error_does_not_hide_login_failure(mall, tmp_path, monkeypatch):
    close = MallSession.close

    async def close_then_fail(self):
        await close(self)
        raise RuntimeError("playwright.stop 실패")

    monkeypatch.setattr(MallSession, "close", close_then_fail)
    answer = lambda cmd: httpx.Response(200, json=token_body(cmd, access_token="expired-token"))  # noqa: E731

    @scenario(mall, tmp_path, spring_answers=answer)
    async def _(h):
        cmd = lookup()
        assert (await h.send(cmd)).status_code == 202
        await h.receiver.drain()
        result = result_of(h, cmd)
        assert (result["status"], result["errorCode"]) == ("NEEDS_AUTH", "SESSION_EXPIRED")   # 사장님에게 재연결을 묻는다


def test_unknown_mall_reports_lookup_error_without_browser(mall, tmp_path):
    answer = lambda cmd: httpx.Response(200, json=token_body(cmd) | {"mallKey": "coupang"})  # noqa: E731

    @scenario(mall, tmp_path, spring_answers=answer)
    async def _(h):
        cmd = lookup()
        assert (await h.send(cmd)).status_code == 202
        assert h.receiver.running.get(cmd.command_id) is None
        await h.receiver.drain()
        result = result_of(h, cmd)
        assert (result["status"], result["errorCode"]) == ("FAILED", "LOOKUP_ERROR")
        assert mall.hits == []
        assert (await h.send(lookup())).status_code == 202          # 바쁜 상태로 남지 않는다


def test_one_command_at_a_time(mall, tmp_path):
    @scenario(mall, tmp_path)
    async def _(h):
        first, second = lookup(), lookup()
        assert (await h.send(first)).status_code == 202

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


def test_drain_ends_when_finished_tasks_are_not_yet_removed(tmp_path):
    """끝난 작업을 목록에서 빼는 처리(done 콜백)가 아직 예약 중일 때도 drain 이 끝난다.

    Python 3.12 의 gather 는 이미 끝난 작업만 받으면 차례를 넘기지 않고 바로 돌아온다. 그래서 목록에 끝난 작업만 남아
    있으면 예약된 처리가 돌 기회가 없어 drain 이 끝없이 돌았다 (test_login_taking_too_long_is_lookup_error 가 가끔 멈춤).
    고치기 전 코드는 차례를 넘기지 않아 wait_for 로도 멈출 수 없으므로, 다른 스레드에서 돌려 시간 제한으로 판정한다.
    """
    receiver = CommandReceiver(httpx.AsyncClient(), {}, tmp_path, read_result=None)

    async def scenario():
        finished = asyncio.get_running_loop().create_future()
        finished.set_result(None)
        receiver._tasks.add(finished)
        asyncio.get_running_loop().call_soon(receiver._tasks.discard, finished)   # 목록에서 빼는 처리가 아직 예약 중
        await receiver.drain()

    ended = threading.Event()
    thread = threading.Thread(target=lambda: (run(scenario()), ended.set()), daemon=True)
    thread.start()
    ended_in_time = ended.wait(5)
    receiver._tasks.clear()             # 끝나지 않았다면 여기서 반복이 끝난다 (도는 스레드를 남기지 않는다)
    thread.join(5)

    assert ended_in_time, "drain 이 끝나지 않았습니다"
