"""contracts/browser-tools/ 예시 JSON 으로 브라우저 도구 계약 초안을 확인한다 (#461 · #462).

실행기(#462)도 같은 예시로 계약 테스트를 만든다. 칸 이름이 한쪽만 바뀌면 여기서 실패한다.
"""

import json
from pathlib import Path

import pytest
from pydantic import ValidationError

from app.models.browser import (
    FINISHING_CODES,
    BrowserAction,
    BrowserErrorBody,
    BrowserErrorCode,
    BrowserRequest,
    BrowserResponse,
    PageView,
    Steps,
)

CONTRACT = Path(__file__).resolve().parents[2] / "contracts" / "browser-tools"


def load(name: str) -> dict:
    return json.loads((CONTRACT / name).read_text(encoding="utf-8"))


def json_names(model) -> set[str]:
    return {field.alias or name for name, field in model.model_fields.items()}


# ---------- 예시 왕복 ----------


@pytest.mark.parametrize("name", ["request.open.json", "request.type.json", "request.finish.json"])
def test_request_examples_are_exactly_what_python_sends(name):
    example = load(name)

    assert BrowserRequest.model_validate(example).model_dump(mode="json") == example
    assert set(example) == json_names(BrowserRequest)               # 값이 없는 칸도 키는 있다


@pytest.mark.parametrize("name", ["response.page.json", "response.checkout-created.json"])
def test_response_examples_have_same_fields_as_python_models(name):
    example = load(name)

    response = BrowserResponse.model_validate(example)

    assert response.model_dump(mode="json") == example
    assert set(example) == json_names(BrowserResponse)
    assert set(example["steps"]) == json_names(Steps)
    if example["page"] is not None:
        assert set(example["page"]) == json_names(PageView)


@pytest.mark.parametrize("name", ["error.outside-mall.json", "error.step-limit.json"])
def test_error_examples_have_same_fields_as_python_models(name):
    example = load(name)

    assert BrowserErrorBody.model_validate(example).model_dump(mode="json") == example
    assert set(example) == json_names(BrowserErrorBody)


def test_example_page_text_has_refs_and_masked_personal_info():
    text = load("response.page.json")["page"]["text"]

    assert '[ref=e40]' in text and '"[이름]님"' in text and '"[주소]"' in text


# ---------- 요청 규칙 ----------


@pytest.mark.parametrize(
    "body",
    [
        {"action": "open", "path": "/search?sword=원두", "ref": None, "text": None},
        {"action": "open", "path": "/goods/5100201", "ref": None, "text": None},
        {"action": "click", "path": None, "ref": "e40", "text": None},
        {"action": "type", "path": None, "ref": "e2", "text": "원" * 100},
        {"action": "read", "path": None, "ref": None, "text": None},
    ],
)
def test_valid_requests(body):
    BrowserRequest.model_validate(body)


@pytest.mark.parametrize(
    "body",
    [
        {"action": "open", "path": "https://evil.example.com/", "ref": None, "text": None},   # 전체 주소는 받지 않는다
        {"action": "open", "path": "//evil.example.com/cart", "ref": None, "text": None},     # 다른 사이트로 가는 경로
        {"action": "open", "path": "search?sword=원두", "ref": None, "text": None},          # / 로 시작하지 않음
        {"action": "open", "path": "/cart\\..\\mypage", "ref": None, "text": None},
        {"action": "open", "path": "/search?sword=원두 1kg", "ref": None, "text": None},     # 공백은 인코딩해서 보낸다
        {"action": "open", "path": None, "ref": None, "text": None},
        {"action": "click", "path": None, "ref": None, "text": None},
        {"action": "click", "path": None, "ref": "", "text": None},
        {"action": "click", "path": None, "ref": "e1 e2", "text": None},
        {"action": "type", "path": None, "ref": "e2", "text": None},
        {"action": "type", "path": None, "ref": "e2", "text": "원" * 101},
        {"action": "type", "path": None, "ref": "e2", "text": ""},
        {"action": "finish", "path": "/cart", "ref": None, "text": None},                   # 쓰지 않는 칸은 null
        {"action": "read", "path": None, "ref": "e1", "text": None},
        {"action": "pay", "path": None, "ref": None, "text": None},                         # 결제하는 행동은 없다
    ],
)
def test_requests_outside_the_contract_are_rejected(body):
    with pytest.raises(ValidationError):
        BrowserRequest.model_validate(body)


def test_actions_are_exactly_the_contract_list():
    assert {a.value for a in BrowserAction} == {"open", "click", "type", "read", "finish", "abort"}


def test_abort_uses_no_fields():
    assert BrowserRequest.model_validate({"action": "abort", "path": None, "ref": None, "text": None}).action == "abort"
    with pytest.raises(ValidationError):
        BrowserRequest.model_validate({"action": "abort", "path": "/main", "ref": None, "text": None})


# ---------- 응답 · 오류 규칙 ----------


def test_finished_response_has_no_page_and_running_one_has_a_page():
    running, finished = load("response.page.json"), load("response.checkout-created.json")

    with pytest.raises(ValidationError):
        BrowserResponse.model_validate({**running, "finished": True})
    with pytest.raises(ValidationError):
        BrowserResponse.model_validate({**finished, "finished": False})


@pytest.mark.parametrize("steps", [{"used": -1, "limit": 60, "secondsLeft": 1}, {"used": 1, "limit": 0, "secondsLeft": 1},
                                   {"used": "7", "limit": 60, "secondsLeft": 1}])
def test_steps_are_whole_numbers(steps):
    with pytest.raises(ValidationError):
        BrowserResponse.model_validate({**load("response.page.json"), "steps": steps})


def test_only_step_limit_and_command_finished_end_the_command():
    assert FINISHING_CODES == {BrowserErrorCode.STEP_LIMIT, BrowserErrorCode.COMMAND_FINISHED}
    with pytest.raises(ValidationError):
        BrowserErrorBody.model_validate({**load("error.outside-mall.json"), "finished": True})
    with pytest.raises(ValidationError):
        BrowserErrorBody.model_validate({**load("error.step-limit.json"), "finished": False})


def test_unknown_error_code_is_rejected():
    with pytest.raises(ValidationError):
        BrowserErrorBody.model_validate({"code": "PAYMENT_DONE", "message": "x", "finished": False})
