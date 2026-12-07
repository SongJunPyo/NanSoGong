"""브라우저 도구 HTTP 클라이언트 (#461). 가짜 HTTP 응답만 쓴다 (실제 실행기 · 쇼핑몰 없음)."""

import json
from pathlib import Path

import httpx
import pytest

from app.clients.browser import COMMAND_TOKEN_HEADER, BrowserToolClient, BrowserToolError
from app.models.browser import BrowserAction, BrowserErrorCode, BrowserRequest

CONTRACT = Path(__file__).resolve().parents[2] / "contracts" / "browser-tools"
COMMAND_ID = "7b1e4c2a-9d3f-4e8b-a6c1-2f5d8e9a0b14"
TOKEN = "cmd-token-s3cret"


def load(name: str) -> dict:
    return json.loads((CONTRACT / name).read_text(encoding="utf-8"))


def client_with(handler) -> tuple[BrowserToolClient, list[httpx.Request]]:
    seen: list[httpx.Request] = []

    def record(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        return handler(request)

    return BrowserToolClient("http://executor:8000/", COMMAND_ID, TOKEN, transport=httpx.MockTransport(record)), seen


def answer(status=200, body=None):
    return lambda request: httpx.Response(status, json=body if body is not None else load("response.page.json"))


# ---------- 요청 모양 ----------


@pytest.mark.parametrize(
    "call, example",
    [
        (lambda c: c.open("/search?sword=원두"), "request.open.json"),
        (lambda c: c.type("e2", "하우스 블렌드 원두 1kg"), "request.type.json"),
        (lambda c: c.finish(), "request.finish.json"),
    ],
)
def test_actions_are_posted_as_contract_with_command_token(call, example):
    client, seen = client_with(answer())

    call(client)

    assert seen[0].method == "POST"
    assert seen[0].url == f"http://executor:8000/commands/{COMMAND_ID}/browser"
    assert seen[0].headers[COMMAND_TOKEN_HEADER] == TOKEN
    assert json.loads(seen[0].content) == load(example)
    assert seen[0].extensions["timeout"]["read"] == 30.0           # 데모 쇼핑몰이 처음 열 때 느릴 수 있다


def test_click_read_and_send_post_their_action():
    client, seen = client_with(answer())

    client.click("e40")
    client.read()
    client.send(BrowserRequest(action=BrowserAction.OPEN, path="/cart"))

    assert [json.loads(r.content) for r in seen] == [
        {"action": "click", "path": None, "ref": "e40", "text": None},
        {"action": "read", "path": None, "ref": None, "text": None},
        {"action": "open", "path": "/cart", "ref": None, "text": None},
    ]


def test_bad_action_is_not_sent():
    client, seen = client_with(answer())

    with pytest.raises(ValueError):
        client.open("https://evil.example.com/")

    assert seen == []                                               # 계약 밖 요청은 실행기까지 가지 않는다


# ---------- 응답 ----------


def test_page_response_is_read():
    client, _ = client_with(answer())

    response = client.read()

    assert response.finished is False and response.steps.used == 7
    assert response.page.title == "장바구니 - 새벽곳간"


def test_finished_response_has_no_page():
    client, _ = client_with(answer(body=load("response.checkout-created.json")))

    response = client.click("e40")

    assert response.finished is True and response.page is None


@pytest.mark.parametrize(
    "status, example, code, finished",
    [
        (403, "error.outside-mall.json", BrowserErrorCode.OUTSIDE_MALL, False),
        (409, "error.step-limit.json", BrowserErrorCode.STEP_LIMIT, True),
    ],
)
def test_contract_errors_become_browser_tool_errors(status, example, code, finished):
    client, _ = client_with(answer(status, load(example)))

    with pytest.raises(BrowserToolError) as caught:
        client.open("/mypage/address")

    assert (caught.value.status, caught.value.code, caught.value.finished) == (status, code, finished)


@pytest.mark.parametrize(
    "status, code",
    [(401, "INVALID_COMMAND_TOKEN"), (403, "ACTION_NOT_ALLOWED"), (404, "REF_NOT_FOUND"), (502, "PAGE_ERROR")],
)
def test_other_contract_codes_keep_their_status(status, code):
    client, _ = client_with(answer(status, {"code": code, "message": "x", "finished": False}))

    with pytest.raises(BrowserToolError) as caught:
        client.click("e9")

    assert caught.value.code == code and caught.value.finished is False
    assert caught.value.message == "x"                                  # 실행기의 한 줄도 넘긴다 (선택칸 항목 이름 등)


@pytest.mark.parametrize("status, body", [(500, {"error": "boom"}), (503, None)])
def test_errors_outside_the_contract_raise_http_errors(status, body):
    handler = (lambda request: httpx.Response(status, text="Service Unavailable")) if body is None else answer(status, body)
    client, _ = client_with(handler)

    with pytest.raises(httpx.HTTPStatusError):
        client.read()


def test_token_is_never_in_errors_or_repr():
    client, _ = client_with(answer(401, {"code": "INVALID_COMMAND_TOKEN", "message": "토큰이 틀렸습니다", "finished": False}))

    with pytest.raises(BrowserToolError) as caught:
        client.read()

    assert TOKEN not in str(caught.value) and TOKEN not in repr(caught.value) and TOKEN not in repr(client)
