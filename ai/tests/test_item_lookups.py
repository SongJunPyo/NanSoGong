"""발주 제안의 쇼핑몰 상품 확인: 202 → 실행기 열기 · 끝내기 → 결과 묻기 (#580). app/item_lookups.py.

가짜 Spring(tests/purchase_item_fakes.FakeItemSpring 의 tokens · polls)과 가짜 실행기(tests/fake_browser.executor_transport)를 쓴다.
기다리기 · 시계는 가짜라 실제로 30초를 기다리지 않는다. 요청 · 토큰 모양은 contracts/purchase-suggest 예시 그대로다.
"""

import json
import logging
from datetime import UTC, datetime
from pathlib import Path
from urllib.parse import quote
from uuid import UUID

import httpx
import pytest

from app.item_lookups import POLL_LIMIT_SECONDS, ItemLookups
from app.models.browser import BrowserErrorCode
from app.models.executor import LookupProductResult, SearchProductsResult
from app.models.purchase_execute import CommandToken
from app.models.purchase_item import ItemLookupRequest, ItemSearchRequest
from tests.fake_browser import COMMAND_ID, FakeBrowser, executor_transport
from tests.purchase_item_fakes import LOOKUP_EXAMPLE, FakeItemSpring, mall_of, search, search_failed

CONTRACT = Path(__file__).resolve().parents[2] / "contracts" / "purchase-suggest"
EXECUTOR = "http://executor:10000"
TOKEN = "example-command-token"                 # 계약 예시의 토큰 값
NOW = datetime(2026, 11, 30, 1, 0, 30, tzinfo=UTC)

LOOKUP = ItemLookupRequest.model_validate(json.loads((CONTRACT / "lookup.request.json").read_text(encoding="utf-8")))
SEARCH = ItemSearchRequest.model_validate(json.loads((CONTRACT / "search.request.json").read_text(encoding="utf-8")))
PRODUCT_PATH = f"/goods/{LOOKUP.payload.product_id}"
SEARCH_PATH = f"/search?sword={quote(SEARCH.payload.keyword, safe='')}"


def token(name: str) -> CommandToken:
    """계약 예시 토큰. 가짜 실행기 주소에 맞게 명령 번호만 바꾼다."""
    raw = json.loads((CONTRACT / name).read_text(encoding="utf-8"))
    raw["commandId"] = raw["command"]["commandId"] = COMMAND_ID
    return CommandToken.model_validate(raw)


LOOKUP_TOKEN = token("lookup.accepted.response.json")
SEARCH_TOKEN = token("search.accepted.response.json")
FOUND = LookupProductResult.model_validate({**LOOKUP_EXAMPLE, "commandId": COMMAND_ID})
NEEDS_AUTH = LookupProductResult.model_validate(
    {**LOOKUP_EXAMPLE, "commandId": COMMAND_ID, "status": "NEEDS_AUTH", "errorCode": "SESSION_EXPIRED", "data": None})
SEARCHED = search(SEARCH.payload.keyword).model_copy(update={"command_id": UUID(COMMAND_ID)})


class Clock:
    """가짜 시계. sleep 하면 그만큼 시간이 간다."""

    def __init__(self):
        self.now = 0.0
        self.slept: list[float] = []

    def sleep(self, seconds: float) -> None:
        self.slept.append(seconds)
        self.now += seconds


def lookups(spring: FakeItemSpring, browser: FakeBrowser | None, clock: Clock, executor_url: str = EXECUTOR) -> ItemLookups:
    transport = executor_transport(browser, TOKEN) if browser is not None else None
    return ItemLookups(spring, executor_url, transport=transport, sleep=clock.sleep, clock=lambda: clock.now, now=lambda: NOW)


def browser_answering(path: str, **kwargs) -> FakeBrowser:
    return FakeBrowser(answer_page=lambda current: current == path, **kwargs)


def actions(browser: FakeBrowser) -> list[tuple[str, str | None]]:
    return [(r.action.value, r.path) for r in browser.received]


def spring_with(request, started: CommandToken, answers: list) -> FakeItemSpring:
    key = request.payload.product_id if isinstance(request, ItemLookupRequest) else f"검색:{request.payload.keyword}"
    return FakeItemSpring(tokens={(mall_of(request), key): started}, polls={UUID(COMMAND_ID): answers})


def assert_lookup_error(result, started: CommandToken):
    assert (result.status, result.error_code, result.data) == ("FAILED", "LOOKUP_ERROR", None)
    assert (result.command_id, result.store_id, result.type, result.finished_at) == (
        started.command_id, started.command.store_id, started.command.type, NOW)


# ---------- 바로 끝난 조회 (200) ----------


def test_result_from_spring_is_returned_without_the_executor():
    spring = FakeItemSpring(products={mall_of(LOOKUP): {LOOKUP.payload.product_id: FOUND}})
    browser, clock = browser_answering(PRODUCT_PATH), Clock()

    result = lookups(spring, browser, clock).lookup(7, LOOKUP)

    assert result is FOUND
    assert browser.received == [] and spring.polled == [] and clock.slept == []


# ---------- 실행기 조회 (202) ----------


@pytest.mark.parametrize(("request_", "started", "path", "answer", "method"), [
    (LOOKUP, LOOKUP_TOKEN, PRODUCT_PATH, FOUND, "lookup"),
    (SEARCH, SEARCH_TOKEN, SEARCH_PATH, SEARCHED, "search"),
], ids=["lookup", "search"])
def test_browser_lookup_opens_the_answer_page_finishes_and_polls(request_, started, path, answer, method):
    spring = spring_with(request_, started, [None, None, answer])
    browser, clock = browser_answering(path), Clock()

    result = getattr(lookups(spring, browser, clock), method)(7, request_)

    assert result is answer
    assert actions(browser) == [("open", path), ("finish", None)]         # 모델 없이 고정으로 보낸다
    assert spring.polled == [UUID(COMMAND_ID)] * 3 and clock.slept == [1.0, 1.0]


def test_page_error_is_sent_again_then_succeeds():
    spring = spring_with(LOOKUP, LOOKUP_TOKEN, [FOUND])
    browser = browser_answering(PRODUCT_PATH, fail=[BrowserErrorCode.PAGE_ERROR, None, BrowserErrorCode.PAGE_ERROR])

    result = lookups(spring, browser, Clock()).lookup(7, LOOKUP)

    assert result is FOUND
    assert actions(browser) == [("open", PRODUCT_PATH)] * 2 + [("finish", None)] * 2


def test_page_error_that_keeps_coming_still_asks_spring_for_the_result():
    """로그인에 실패한 실행기는 NEEDS_AUTH 를 보고했을 수 있다. 조회 오류로 단정하지 않고 결과를 묻는다."""
    spring = spring_with(LOOKUP, LOOKUP_TOKEN, [NEEDS_AUTH])
    browser = browser_answering(PRODUCT_PATH, fail=[BrowserErrorCode.PAGE_ERROR] * 3)

    result = lookups(spring, browser, Clock()).lookup(7, LOOKUP)

    assert result is NEEDS_AUTH
    assert actions(browser) == [("open", PRODUCT_PATH)] * 3               # 처음 + 두 번 다시


def test_executor_that_already_finished_hands_over_to_the_result():
    spring = spring_with(LOOKUP, LOOKUP_TOKEN, [NEEDS_AUTH])
    browser = browser_answering(PRODUCT_PATH, fail=[BrowserErrorCode.COMMAND_FINISHED])

    result = lookups(spring, browser, Clock()).lookup(7, LOOKUP)

    assert result is NEEDS_AUTH and actions(browser) == [("open", PRODUCT_PATH)]


def test_page_that_is_not_the_answer_is_lookup_error_without_polling():
    spring = spring_with(LOOKUP, LOOKUP_TOKEN, [FOUND])
    browser = FakeBrowser(answer_page=lambda current: False)

    result = lookups(spring, browser, Clock()).lookup(7, LOOKUP)

    assert_lookup_error(result, LOOKUP_TOKEN)
    assert spring.polled == []
    assert actions(browser) == [("open", PRODUCT_PATH), ("finish", None), ("abort", None)] and browser.aborted


def test_no_result_within_the_limit_is_lookup_error():
    spring = spring_with(LOOKUP, LOOKUP_TOKEN, [])                       # 끝내 아직
    clock = Clock()

    browser = browser_answering(PRODUCT_PATH)

    result = lookups(spring, browser, clock).lookup(7, LOOKUP)

    assert_lookup_error(result, LOOKUP_TOKEN)
    assert sum(clock.slept) == POLL_LIMIT_SECONDS and len(spring.polled) == int(POLL_LIMIT_SECONDS) + 1
    # 끝내기는 됐으므로 실행기 명령은 이미 끝났다. 그만두기는 COMMAND_FINISHED 를 받고 넘어간다 (결과는 그대로)
    assert actions(browser)[-1] == ("abort", None) and not browser.aborted


def test_giving_up_on_an_open_command_aborts_it():
    """화면 오류가 계속돼 결과를 묻다 30초가 지나면, 아직 열린 실행기 명령을 그만두기로 끝낸다."""
    spring = spring_with(LOOKUP, LOOKUP_TOKEN, [])
    browser = browser_answering(PRODUCT_PATH, fail=[BrowserErrorCode.PAGE_ERROR] * 3)

    result = lookups(spring, browser, Clock()).lookup(7, LOOKUP)

    assert_lookup_error(result, LOOKUP_TOKEN)
    assert actions(browser) == [("open", PRODUCT_PATH)] * 3 + [("abort", None)] and browser.aborted


def test_result_of_another_type_is_lookup_error():
    spring = spring_with(LOOKUP, LOOKUP_TOKEN, [search_failed("FAILED", "LOOKUP_ERROR").model_copy(
        update={"command_id": UUID(COMMAND_ID)})])

    assert_lookup_error(lookups(spring, browser_answering(PRODUCT_PATH), Clock()).lookup(7, LOOKUP), LOOKUP_TOKEN)


def test_without_executor_url_is_lookup_error_without_browsing(caplog):
    spring = spring_with(LOOKUP, LOOKUP_TOKEN, [FOUND])
    browser = browser_answering(PRODUCT_PATH)

    with caplog.at_level(logging.ERROR, logger="app.item_lookups"):
        result = lookups(spring, browser, Clock(), executor_url="").lookup(7, LOOKUP)

    assert_lookup_error(result, LOOKUP_TOKEN)
    assert browser.received == [] and spring.polled == [] and "EXECUTOR_BASE_URL" in caplog.text


def test_unreachable_executor_is_lookup_error():
    spring = spring_with(LOOKUP, LOOKUP_TOKEN, [FOUND])

    def down(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("실행기에 닿지 못함", request=request)

    service = ItemLookups(spring, EXECUTOR, transport=httpx.MockTransport(down), sleep=lambda s: None, now=lambda: NOW)

    assert_lookup_error(service.lookup(7, LOOKUP), LOOKUP_TOKEN)
    assert spring.polled == []


def test_token_stays_out_of_logs_and_results(caplog):
    cases = [
        (spring_with(LOOKUP, LOOKUP_TOKEN, []), browser_answering(PRODUCT_PATH)),                   # 시간 초과
        (spring_with(LOOKUP, LOOKUP_TOKEN, [FOUND]), FakeBrowser(answer_page=lambda current: False)),   # 답 화면 아님
    ]
    with caplog.at_level(logging.DEBUG):
        results = [lookups(spring, browser, Clock()).lookup(7, LOOKUP) for spring, browser in cases]

    assert TOKEN not in caplog.text
    assert all(TOKEN not in result.model_dump_json() for result in results)
