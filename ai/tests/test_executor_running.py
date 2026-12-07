"""실행 중인 명령: 브라우저 도구 요청 하나의 처리 순서 · 명령 끝내기 · 상한 (#462, contracts/browser-tools/README.md).

실제 Chromium 을 띄워 가짜 쇼핑몰(tests/fake_mall_site.py 의 shop_pages)을 연다.
Playwright 나 Chromium 이 없으면 건너뛴다 (CI 는 ai.yml 이 Chromium 을 설치해 돌린다).
"""

import asyncio
import json
import re
from pathlib import Path

import pytest

pytest.importorskip("playwright")

from app.models.browser import BrowserErrorBody, BrowserErrorCode, BrowserRequest, BrowserResponse  # noqa: E402
from app.models.executor import COMMAND_ADAPTER  # noqa: E402
from executor.limits import Limits, StepBudget  # noqa: E402
from executor.running import Ending, RunningCommand, ToolError  # noqa: E402
from tests.fake_mall_site import GOOD_TOKEN, FakeSite, open_session, run, shop_pages  # noqa: E402

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"
TOKEN = "command-token-for-test"


def command(type_: str, payload: dict):
    base = json.loads((CONTRACTS / "executor" / "command.lookup-product.json").read_text(encoding="utf-8"))
    return COMMAND_ADAPTER.validate_python(base | {"type": type_, "payload": payload})


LOOKUP = command("LOOKUP_PRODUCT", {"productId": "5100201"})
SEARCH = command("SEARCH_PRODUCTS", {"keyword": "원두"})
CHECKOUT = COMMAND_ADAPTER.validate_python(
    json.loads((CONTRACTS / "executor" / "command.create-checkout.json").read_text(encoding="utf-8")))


def req(action: str, path=None, ref=None, text=None) -> BrowserRequest:
    return BrowserRequest(action=action, path=path, ref=ref, text=text)


def ref_of(response: BrowserResponse, label: str) -> str:
    found = re.search(rf"{re.escape(label)}[^\n]*\[ref=([0-9A-Za-z]+)\]", response.page.text)
    assert found, f"화면 글에 {label} 이 없습니다:\n{response.page.text}"
    return found.group(1)


class Clock:
    """손으로 돌리는 시계 (time.monotonic 흉내)."""

    def __init__(self):
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now


async def fails(awaitable, code: BrowserErrorCode, status: int, finished: bool = False) -> ToolError:
    with pytest.raises(ToolError) as caught:
        await awaitable
    error = caught.value
    assert (error.code, error.status, error.finished) == (code, status, finished)
    # 계약의 오류 모양으로 읽힌다 (finished 는 STEP_LIMIT · COMMAND_FINISHED 일 때만 true)
    BrowserErrorBody(code=error.code, message=error.message, finished=error.finished)
    return error


@pytest.fixture
def mall():
    other = FakeSite()
    site = FakeSite(shop_pages(other.url), delays={"/api/slow": 0.4})
    yield site
    site.close()
    other.close()


def scenario(mall, tmp_path, cmd, clock=None):
    """로그인한 브라우저에 명령 하나를 올려 테스트 본문을 돌리는 꾸미개."""

    def decorate(body):
        async def main():
            session = await open_session(mall.url, tmp_path)
            try:
                await session.login(GOOD_TOKEN)
                await body(RunningCommand(cmd, TOKEN, session, clock or Clock()))
            finally:
                await session.close()

        run(main())

    return decorate


# ---------- 조회 · 검색 명령 ----------


def test_lookup_command_from_open_to_finish(mall, tmp_path):
    @scenario(mall, tmp_path, LOOKUP)
    async def _(running):
        assert running.token_matches(TOKEN)
        for wrong in (None, "", "other-token", TOKEN + "x", TOKEN.upper()):
            assert not running.token_matches(wrong)

        opened = await running.handle(req("open", path="/goods/5100201"))
        assert opened.command_id == LOOKUP.command_id and opened.finished is False
        assert opened.page.url == f"{mall.url}/goods/5100201" and opened.page.title == "하우스 블렌드 원두 1kg"
        assert 'heading "하우스 블렌드 원두 1kg"' in opened.page.text and "[이름]님" in opened.page.text
        assert (opened.steps.used, opened.steps.limit) == (1, 20) and 0 < opened.steps.seconds_left <= 120
        # 계약 예시(response.page.json)와 같은 칸
        example = json.loads((CONTRACTS / "browser-tools" / "response.page.json").read_text(encoding="utf-8"))
        dumped = opened.model_dump(mode="json")
        assert set(dumped) == set(example) and set(dumped["page"]) == set(example["page"])
        assert set(dumped["steps"]) == set(example["steps"])

        assert (await running.handle(req("read"))).steps.used == 2       # read 도 한 번으로 센다
        assert running.ending is None

        done = await running.handle(req("finish"))
        assert (done.finished, done.page, done.steps.used) == (True, None, 3)
        assert running.ending == Ending.ANSWER
        assert await asyncio.wait_for(running.wait_ended(), timeout=1) == Ending.ANSWER

        # 끝난 뒤의 요청은 모두 COMMAND_FINISHED 이고 세지 않는다
        await fails(running.handle(req("read")), BrowserErrorCode.COMMAND_FINISHED, 409, finished=True)
        await fails(running.reject_invalid(), BrowserErrorCode.COMMAND_FINISHED, 409, finished=True)
        assert running.budget.used == 3


def test_lookup_command_blocks_and_continues(mall, tmp_path):
    @scenario(mall, tmp_path, LOOKUP)
    async def _(running):
        # 답이 아닌 화면에서 finish → 명령은 계속된다
        await fails(running.handle(req("finish")), BrowserErrorCode.NOT_ANSWER_PAGE, 400)
        await fails(running.handle(req("open", path="/cart")), BrowserErrorCode.ACTION_NOT_ALLOWED, 403)
        error = await fails(running.handle(req("open", path="/mypage/order?name=010-1234-5678")),
                            BrowserErrorCode.OUTSIDE_MALL, 403)
        assert error.message == "갈 수 없는 화면입니다: /mypage/order"    # 경로만 싣는다 (쿼리는 뺀다)
        await fails(running.handle(req("click", ref="zzz9")), BrowserErrorCode.REF_NOT_FOUND, 404)
        await fails(running.reject_invalid(), BrowserErrorCode.INVALID_ACTION, 400)
        assert running.budget.used == 5 and running.ending is None       # 오류 응답도 한 번씩 센다

        other = await running.handle(req("open", path="/goods/5100999"))
        await fails(running.handle(req("finish")), BrowserErrorCode.NOT_ANSWER_PAGE, 400)   # 다른 상품 화면
        await fails(running.handle(req("click", ref=ref_of(other, 'link "장바구니, 상품 1개"'))),
                    BrowserErrorCode.ACTION_NOT_ALLOWED, 403)

        await running.handle(req("open", path="/goods/5100201"))
        assert (await running.handle(req("finish"))).finished is True

    assert "/cart" not in mall.paths() and "/mypage/order" not in mall.paths()


def test_search_command_needs_same_keyword(mall, tmp_path):
    @scenario(mall, tmp_path, SEARCH)
    async def _(running):
        main = await running.handle(req("read"))
        await running.handle(req("type", ref=ref_of(main, 'textbox "검색어를 입력해주세요"'), text="우유"))
        results = await running.handle(req("click", ref=ref_of(main, 'button "검색"')))
        assert results.page.url.endswith("/search?sword=%EC%9A%B0%EC%9C%A0")
        await fails(running.handle(req("finish")), BrowserErrorCode.NOT_ANSWER_PAGE, 400)   # 다른 검색어의 결과

        await running.handle(req("open", path="/search?sword=원두"))
        assert (await running.handle(req("finish"))).finished is True
        assert running.ending == Ending.ANSWER


# ---------- 주문서 명령 ----------


def test_checkout_command_ends_at_checkout_page(mall, tmp_path):
    @scenario(mall, tmp_path, CHECKOUT)
    async def _(running):
        goods = await running.handle(req("open", path="/goods/5100201"))
        assert goods.steps.limit == 60
        error = await fails(running.handle(req("finish")), BrowserErrorCode.INVALID_ACTION, 400)   # 주문서 명령에는 finish 가 없다
        assert error.finished is False and running.ending is None

        picked = await running.handle(req("type", ref=ref_of(goods, 'combobox "상품선택"'), text="홀빈 (22,000원)"))
        added = await running.handle(req("click", ref=ref_of(picked, 'button "장바구니 담기"')))
        assert "장바구니에 상품을 담았습니다." in added.page.text
        cart = await running.handle(req("click", ref=ref_of(added, 'link "장바구니, 상품 1개"')))
        assert cart.page.url == f"{mall.url}/cart"

        created = await running.handle(req("click", ref=ref_of(cart, 'button "22,000원 주문하기"')))
        assert (created.finished, created.page) == (True, None)           # 주문서 화면 글은 주지 않는다
        assert running.ending == Ending.CHECKOUT_CREATED
        example = json.loads((CONTRACTS / "browser-tools" / "response.checkout-created.json").read_text(encoding="utf-8"))
        assert set(created.model_dump(mode="json")) == set(example)

        await fails(running.handle(req("read")), BrowserErrorCode.COMMAND_FINISHED, 409, finished=True)

    assert mall.paths().count("/api/checkout") == 1


def test_logged_out_ends_command(mall, tmp_path):
    @scenario(mall, tmp_path, CHECKOUT)
    async def _(running):
        cart = await running.handle(req("open", path="/cart"))
        await fails(running.handle(req("click", ref=ref_of(cart, 'button "로그인"'))),
                    BrowserErrorCode.COMMAND_FINISHED, 409, finished=True)
        assert running.ending == Ending.LOGGED_OUT
        await fails(running.handle(req("read")), BrowserErrorCode.COMMAND_FINISHED, 409, finished=True)


def test_page_that_ai_must_not_see_is_not_read(mall, tmp_path):
    @scenario(mall, tmp_path, CHECKOUT)
    async def _(running):
        await running.handle(req("open", path="/main"))
        await running._session.page.goto(f"{mall.url}/mypage/order")     # 화면을 되돌리지 못한 경우 흉내
        await fails(running.handle(req("read")), BrowserErrorCode.PAGE_ERROR, 502)
        assert running.ending is None                                     # 명령은 계속된다
        assert (await running.handle(req("open", path="/main"))).page.url == f"{mall.url}/main"


# ---------- 상한 ----------


def test_request_over_step_limit_ends_command(mall, tmp_path):
    clock = Clock()

    @scenario(mall, tmp_path, LOOKUP, clock)
    async def _(running):
        running.budget = StepBudget(Limits(max_steps=3, max_seconds=120.0), clock())
        await running.handle(req("open", path="/main"))
        await fails(running.handle(req("open", path="/cart")), BrowserErrorCode.ACTION_NOT_ALLOWED, 403)
        third = await running.handle(req("read"))                          # 3번째(상한)까지는 처리한다
        assert (third.steps.used, third.steps.limit) == (3, 3)

        error = await fails(running.handle(req("read")), BrowserErrorCode.STEP_LIMIT, 409, finished=True)
        assert error.message == "행동 횟수 상한(3번)을 넘어 명령을 끝냈습니다"
        assert running.ending == Ending.STEP_LIMIT and running.budget.used == 3
        await fails(running.handle(req("read")), BrowserErrorCode.COMMAND_FINISHED, 409, finished=True)


def test_request_after_time_limit_ends_command(mall, tmp_path):
    clock = Clock()

    @scenario(mall, tmp_path, LOOKUP, clock)
    async def _(running):
        first = await running.handle(req("open", path="/main"))
        assert first.steps.seconds_left == 120
        clock.now += 119.5
        assert (await running.handle(req("read"))).steps.seconds_left == 0
        clock.now += 0.5                                                   # 제한 시간과 정확히 같은 때

        error = await fails(running.handle(req("read")), BrowserErrorCode.STEP_LIMIT, 409, finished=True)
        assert error.message == "시간 상한(120초)을 넘어 명령을 끝냈습니다"
        assert running.ending == Ending.STEP_LIMIT and running.budget.used == 2


# ---------- 그 밖 ----------


def test_requests_for_same_command_run_one_at_a_time(mall, tmp_path):
    @scenario(mall, tmp_path, LOOKUP)
    async def _(running):
        first, second = await asyncio.gather(running.handle(req("open", path="/goods/5100201")),
                                             running.handle(req("open", path="/main")))
        assert (first.steps.used, second.steps.used) == (1, 2)
        assert first.page.url.endswith("/goods/5100201") and second.page.url.endswith("/main")


def test_end_keeps_first_reason(mall, tmp_path):
    @scenario(mall, tmp_path, LOOKUP)
    async def _(running):
        running.end(Ending.STEP_LIMIT)                                     # 명령 받기 쪽이 시간 상한으로 끝냈다
        running.end(Ending.ANSWER)
        assert running.ending == Ending.STEP_LIMIT
        assert await running.wait_ended() == Ending.STEP_LIMIT


def test_checkout_created_replaces_step_limit(mall, tmp_path):
    # 시간 상한으로 끝낸 순간 처리 중이던 [주문하기]가 주문서를 만들었다 → 주문서가 있다는 사실을 남긴다
    @scenario(mall, tmp_path, CHECKOUT)
    async def _(running):
        running.end(Ending.STEP_LIMIT)
        running.end(Ending.CHECKOUT_CREATED)
        assert running.ending == Ending.CHECKOUT_CREATED


def test_abort_ends_the_command_right_away(mall, tmp_path):
    """워커가 그만두면(abort, #580) 명령을 바로 끝낸다. 브라우저를 오래 붙잡아 다른 매장이 EXECUTOR_BUSY 로 막히지 않게."""
    async def body(r):
        await r.handle(req("open", path="/goods/5100201"))
        answer = await r.handle(req("abort"))

        assert (answer.finished, answer.page) == (True, None)
        assert r.ending == Ending.CANCELED
        await fails(r.handle(req("read")), BrowserErrorCode.COMMAND_FINISHED, 409, finished=True)
        await fails(r.handle(req("abort")), BrowserErrorCode.COMMAND_FINISHED, 409, finished=True)

    scenario(mall, tmp_path, LOOKUP)(body)


def test_abort_does_not_wait_for_login(mall, tmp_path):
    async def body(r):
        r_waiting = RunningCommand(LOOKUP, "tok", r._session, logged_in=False)

        answer = await asyncio.wait_for(r_waiting.handle(req("abort")), 1)     # 로그인 대기(10초)를 쓰지 않는다

        assert answer.finished and r_waiting.ending == Ending.CANCELED

    scenario(mall, tmp_path, LOOKUP)(body)


def test_list_orders_has_no_browser_tools():
    orders = command("LIST_ORDERS", {"orderedFrom": "2026-11-30T00:00:00+09:00"})
    with pytest.raises(ValueError):
        RunningCommand(orders, TOKEN, session=None)
