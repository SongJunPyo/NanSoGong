"""실행기 브라우저 도구 HTTP API (#462, contracts/browser-tools/README.md).

- 계약 예시: 요청 예시를 그대로 보내고, 오류 응답은 예시와 완전히 같은지 · 정상 응답은 칸이 같은지 본다
- AI 워커와 맞물림: 실행기 서버를 실제 포트로 띄우고 AI 워커의 실제 클라이언트 · 조작 루프(app/browser_tasks.py)로 부른다.
  모델은 부르지 않는다 (다음 행동은 정해 둔 순서대로 고르는 가짜 선택기가 고른다)
실제 Chromium 을 띄워 가짜 쇼핑몰(tests/fake_mall_site.py)을 연다. Playwright 나 Chromium 이 없으면 건너뛴다.
"""

import asyncio
import json
import re
from collections.abc import Callable
from pathlib import Path

import httpx
import pytest

pytest.importorskip("playwright")

import uvicorn  # noqa: E402

from app.browser_loop import CHECKOUT_LIMITS, LOOKUP_LIMITS, LoopOutcome  # noqa: E402
from app.browser_tasks import BrowserTask, run_browser_command  # noqa: E402
from app.models.browser import BrowserErrorBody, BrowserRequest, BrowserResponse  # noqa: E402
from app.models.executor import COMMAND_ADAPTER  # noqa: E402
from executor.api import TOKEN_HEADER, RunningCommands, create_app  # noqa: E402
from executor.running import Ending, RunningCommand  # noqa: E402
from tests.fake_mall_site import GOOD_TOKEN, FakeSite, open_session, run, shop_pages  # noqa: E402

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"
TOKEN = "command-token-for-test"
AUTH = {TOKEN_HEADER: TOKEN}


def example(name: str) -> dict:
    return json.loads((CONTRACTS / "browser-tools" / name).read_text(encoding="utf-8"))


def command(type_: str, payload: dict):
    base = json.loads((CONTRACTS / "executor" / "command.lookup-product.json").read_text(encoding="utf-8"))
    return COMMAND_ADAPTER.validate_python(base | {"type": type_, "payload": payload})


LOOKUP = command("LOOKUP_PRODUCT", {"productId": "5100201"})
CHECKOUT = COMMAND_ADAPTER.validate_python(
    json.loads((CONTRACTS / "executor" / "command.create-checkout.json").read_text(encoding="utf-8")))
URL = f"/commands/{LOOKUP.command_id}/browser"


@pytest.fixture
def mall():
    other = FakeSite()
    site = FakeSite(shop_pages(other.url), delays={"/api/slow": 0.4})
    yield site
    site.close()
    other.close()


def scenario(mall, tmp_path, cmd):
    """로그인한 브라우저에 명령 하나를 올리고, 그 명령이 든 실행기 앱으로 테스트 본문을 돌리는 꾸미개."""

    def decorate(body):
        async def main():
            session = await open_session(mall.url, tmp_path)
            try:
                await session.login(GOOD_TOKEN)
                running = RunningCommand(cmd, TOKEN, session)
                commands = RunningCommands()
                commands.add(running)
                await body(create_app(commands), running)
            finally:
                await session.close()

        run(main())

    return decorate


def http(app) -> httpx.AsyncClient:
    """서버를 띄우지 않고 앱을 바로 부르는 클라이언트."""
    return httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://executor")


# ---------- 계약 예시 ----------


def test_contract_examples(mall, tmp_path):
    @scenario(mall, tmp_path, LOOKUP)
    async def _(app, running):
        async with http(app) as client:
            # request.open.json: /search?sword=원두 열기 → 화면 글
            opened = await client.post(URL, headers=AUTH, json=example("request.open.json"))
            assert opened.status_code == 200
            body = opened.json()
            page_example = example("response.page.json")
            assert set(body) == set(page_example) and set(body["page"]) == set(page_example["page"])
            assert set(body["steps"]) == set(page_example["steps"])
            response = BrowserResponse.model_validate(body)                 # AI 워커의 모델로 읽힌다
            assert str(response.command_id) == str(LOOKUP.command_id) and response.finished is False
            assert response.page.url == f"{mall.url}/search?sword=%EC%9B%90%EB%91%90"
            assert (response.steps.used, response.steps.limit) == (1, 20)

            # request.type.json: 검색칸에 글 넣기 (예시의 ref 대신 지금 화면의 번호)
            box = re.search(r'textbox "검색어를 입력해주세요"[^\n]*\[ref=(\w+)\]', response.page.text).group(1)
            typed = await client.post(URL, headers=AUTH, json=example("request.type.json") | {"ref": box})
            assert typed.status_code == 200
            assert await running._session.page.locator("#q").input_value() == example("request.type.json")["text"]

            # error.outside-mall.json: 응답 본문이 예시와 완전히 같다
            blocked = await client.post(URL, headers=AUTH, json={"action": "open", "path": "/mypage/address", "ref": None, "text": None})
            assert blocked.status_code == 403 and blocked.json() == example("error.outside-mall.json")

            # request.finish.json: 답 화면(그 상품 상세)에서 끝내기
            await client.post(URL, headers=AUTH, json={"action": "open", "path": "/goods/5100201", "ref": None, "text": None})
            done = await client.post(URL, headers=AUTH, json=example("request.finish.json"))
            assert done.status_code == 200
            finished_example = example("response.checkout-created.json")    # 끝난 응답의 모양 (page 는 null)
            assert set(done.json()) == set(finished_example)
            assert done.json()["page"] is None and done.json()["finished"] is True
            assert running.ending == Ending.ANSWER

            after = await client.post(URL, headers=AUTH, json=example("request.open.json"))
            assert after.status_code == 409
            assert BrowserErrorBody.model_validate(after.json()).code.value == "COMMAND_FINISHED"
            assert after.json()["finished"] is True


def test_step_limit_response_matches_contract_example(mall, tmp_path):
    @scenario(mall, tmp_path, LOOKUP)
    async def _(app, running):
        async with http(app) as client:
            for _ in range(20):                                             # 모양이 틀린 요청도 한 번씩 센다
                invalid = await client.post(URL, headers=AUTH, json={"action": "jump"})
                assert invalid.status_code == 400 and invalid.json()["code"] == "INVALID_ACTION"
            over = await client.post(URL, headers=AUTH, json={"action": "read", "path": None, "ref": None, "text": None})
            assert over.status_code == 409 and over.json() == example("error.step-limit.json")
            assert running.ending == Ending.STEP_LIMIT


# ---------- 토큰 · 본문 ----------


def test_token_errors_are_all_the_same_401(mall, tmp_path):
    @scenario(mall, tmp_path, LOOKUP)
    async def _(app, running):
        read = {"action": "read", "path": None, "ref": None, "text": None}
        expected = {"code": "INVALID_COMMAND_TOKEN", "message": "명령 토큰을 확인할 수 없습니다", "finished": False}
        async with http(app) as client:
            attempts = [
                (URL, {}),                                                  # 토큰 없음
                (URL, {TOKEN_HEADER: ""}),
                (URL, {TOKEN_HEADER: "other-token"}),
                (URL, {"Authorization": f"Bearer {TOKEN}"}),                # 다른 헤더에 넣은 토큰
                (f"/commands/{CHECKOUT.command_id}/browser", AUTH),         # 맞는 토큰이지만 다른(모르는) 명령
                ("/commands/not-a-uuid/browser", AUTH),
            ]
            for url, headers in attempts:
                response = await client.post(url, headers=headers, json=read)
                assert (response.status_code, response.json()) == (401, expected)
            assert running.budget.used == 0                                 # 토큰 오류는 횟수에 넣지 않는다

            assert (await client.post(URL, headers=AUTH, json=read)).status_code == 200
            assert (await client.get(URL, headers=AUTH)).status_code == 405
            assert (await client.get("/docs")).status_code == 404           # API 문서 화면은 끈다
            assert (await client.get("/openapi.json")).status_code == 404


def test_invalid_bodies_are_invalid_action(mall, tmp_path):
    @scenario(mall, tmp_path, LOOKUP)
    async def _(app, running):
        bodies = [
            b"", b"not json", b"[]", b'"read"', b"{}",
            json.dumps({"action": "pay"}).encode(),                         # 결제하는 행동은 없다
            json.dumps({"action": "open"}).encode(),                        # 필요한 칸 없음
            json.dumps({"action": "open", "path": "https://evil.example.com/"}).encode(),   # 전체 주소는 받지 않는다
            json.dumps({"action": "click", "ref": "e1", "text": "x"}).encode(),             # 쓰지 않는 칸에 값
            json.dumps({"action": "type", "ref": "e1", "text": "가" * 101}).encode(),
            json.dumps({"action": "read", "note": "x" * 20_000}).encode(),                  # 너무 큰 본문
        ]
        async with http(app) as client:
            for body in bodies:
                response = await client.post(URL, headers=AUTH, content=body)
                assert response.status_code == 400, body[:40]
                assert response.json() == {"code": "INVALID_ACTION", "message": "요청 모양이 틀렸습니다", "finished": False}
            assert running.budget.used == len(bodies) and running.ending is None


# ---------- AI 워커의 실제 클라이언트 · 조작 루프와 맞물림 ----------


class ScriptedPicker:
    """모델 대신 정해 둔 순서대로 다음 행동을 고른다. 번호는 루프가 준 화면 글에서 이름으로 찾는다."""

    def __init__(self, steps: list[Callable[[str], BrowserRequest]]):
        self._steps = list(steps)
        self.pages: list[str] = []

    def pick(self, goal: str, page: str, notes: list[str], done: list[str]) -> BrowserRequest:
        self.pages.append(page)
        return self._steps.pop(0)(page)


def click(label: str) -> Callable[[str], BrowserRequest]:
    return lambda page: BrowserRequest(action="click", ref=_ref(page, label))


def type_into(label: str, text: str) -> Callable[[str], BrowserRequest]:
    return lambda page: BrowserRequest(action="type", ref=_ref(page, label), text=text)


def _ref(page: str, label: str) -> str:
    found = re.search(rf"{re.escape(label)}[^\n]*\[ref=([0-9A-Za-z]+)\]", page)
    assert found, f"화면 글에 {label} 이 없습니다:\n{page}"
    return found.group(1)


async def serve(app):
    """실행기 서버를 127.0.0.1 의 빈 포트에 띄운다. (서버, 주소)를 돌려준다."""
    server = uvicorn.Server(uvicorn.Config(app, host="127.0.0.1", port=0, log_level="warning", lifespan="off", ws="none"))
    task = asyncio.create_task(server.serve())
    while not server.started:
        await asyncio.sleep(0.01)
    port = server.servers[0].sockets[0].getsockname()[1]
    return server, task, f"http://127.0.0.1:{port}"


async def run_ai_loop(app, task: BrowserTask, picker: ScriptedPicker, command_id) -> object:
    server, serving, url = await serve(app)
    try:
        # AI 워커의 루프는 동기 코드다 → 다른 스레드에서 돌리고, 이 루프는 서버 · 브라우저를 돌린다
        return await asyncio.to_thread(run_browser_command, task, picker, url, str(command_id), TOKEN)
    finally:
        server.should_exit = True
        await serving


def test_ai_worker_loop_creates_checkout_through_real_http(mall, tmp_path):
    @scenario(mall, tmp_path, CHECKOUT)
    async def _(app, running):
        picker = ScriptedPicker([
            type_into('combobox "상품선택"', "홀빈 (22,000원)"),
            click('button "장바구니 담기"'),
            click('link "장바구니, 상품 1개"'),
            click('button "22,000원 주문하기"'),
        ])
        task = BrowserTask(goal="원두 홀빈 1개로 주문서를 만든다", start_path="/goods/5100201", limits=CHECKOUT_LIMITS)

        result = await run_ai_loop(app, task, picker, CHECKOUT.command_id)

        assert result.outcome == LoopOutcome.FINISHED and result.steps == 5         # 열기 1 + 고른 행동 4
        assert [step["result"] for step in result.history] == ["OK"] * 5
        assert running.ending == Ending.CHECKOUT_CREATED and running.budget.used == 5
        assert all("한빛카페" not in page and "[이름]님" in page for page in picker.pages)   # 모델이 받을 글은 가려져 있다

    assert mall.paths().count("/api/cart") == 1 and mall.paths().count("/api/checkout") == 1


def test_ai_worker_loop_continues_after_blocked_action(mall, tmp_path):
    @scenario(mall, tmp_path, LOOKUP)
    async def _(app, running):
        picker = ScriptedPicker([
            click('button "장바구니 담기"'),                                 # 조회 명령에서는 막힌다 → 루프는 계속한다
            lambda page: BrowserRequest(action="open", path="/mypage/order"),
            lambda page: BrowserRequest(action="finish"),
        ])
        task = BrowserTask(goal="상품 5100201 을 확인한다", start_path="/goods/5100201", limits=LOOKUP_LIMITS)

        result = await run_ai_loop(app, task, picker, LOOKUP.command_id)

        assert result.outcome == LoopOutcome.FINISHED
        assert [step["result"] for step in result.history] == ["OK", "ACTION_NOT_ALLOWED", "OUTSIDE_MALL", "OK"]
        assert running.ending == Ending.ANSWER

    assert "/api/cart" not in mall.paths() and "/mypage/order" not in mall.paths()
