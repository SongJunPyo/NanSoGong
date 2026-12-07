"""실행기 명령 → 브라우저 조작 작업 (#461). 가짜 브라우저를 HTTP 실행기 뒤에 두고 돌린다 (실제 실행기 · 쇼핑몰 · 모델 없음)."""

import json
import logging

import pytest
from langchain_core.runnables import RunnableLambda

from app.browser_loop import CHECKOUT_LIMITS, LOOKUP_LIMITS, LoopOutcome, StepPickError
from app.browser_picker import LlmStepPicker, StepChoice
from app.browser_tasks import READ_ONLY, checkout_task, lookup_task, run_browser_command, search_task
from app.clients.browser import BrowserToolError
from app.models.browser import BrowserAction, BrowserErrorCode, BrowserRequest
from app.models.executor import CreateCheckoutPayload, LookupProductPayload, SearchProductsPayload
from tests.fake_browser import ACCOUNT_NAME, ADDRESS, COMMAND_ID, PHONE, FakeBrowser, executor_transport
from tests.test_tracing import recording  # noqa: F401 (pytest 픽스처: 기록용 LangSmith 클라이언트)

EXECUTOR = "http://executor:8000"
TOKEN = "cmd-token-s3cret"


def checkout_payload(*items, seller: str = "새벽곳간") -> CreateCheckoutPayload:
    return CreateCheckoutPayload.model_validate({
        "executionId": 501,
        "items": [
            {"approvalId": 301 + n, "productId": pid, "optionId": option_id, "optionName": option_name, "qty": qty,
             "sellerName": seller, "deliverBy": "2026-12-09"}
            for n, (pid, option_id, option_name, qty) in enumerate(items)
        ],
        "maxTotalAmount": 60000,
    })


BEANS = ("5100201", "OPT-WHOLE", "홀빈", 1)
MILK = ("5100101", "OPT-DEFAULT", "기본", 3)


class Scripted:
    def __init__(self, steps):
        self._steps = list(steps)
        self.goals: list[str] = []

    def pick(self, goal, page, notes, done):
        self.goals.append(goal)
        return self._steps.pop(0)


def act(action, **fields) -> BrowserRequest:
    return BrowserRequest(action=action, **fields)


def run(task, picker, browser, token=TOKEN):
    return run_browser_command(task, picker, EXECUTOR, COMMAND_ID, TOKEN, transport=executor_transport(browser, token))


# ---------- 목표 · 시작 화면 · 상한 ----------


def test_checkout_task_lists_each_product_with_option_name_and_starts_at_the_first():
    task = checkout_task(checkout_payload(BEANS, MILK))

    assert task.start_path == "/goods/5100201" and task.limits == CHECKOUT_LIMITS
    assert "1. 상품 화면 /goods/5100201 · 옵션 '홀빈' · 수량 1개" in task.goal
    assert "2. 상품 화면 /goods/5100101 · 옵션 '기본' · 수량 3개" in task.goal
    assert "아래 상품만 장바구니에 담고" in task.goal and "한 번만 담는다" in task.goal
    assert "다른 상품으로 바꾸지 않는다" in task.goal
    assert "OPT-WHOLE" not in task.goal                                 # 화면에 없는 옵션 번호는 목표에 넣지 않는다


def test_checkout_goal_does_not_name_the_seller():
    """개인 판매자는 실명일 수 있다. 목표 글은 모델 입력 · 추적에 남고 추적 가리기는 sellerName 칸만 지운다 (#564)."""
    task = checkout_task(checkout_payload(BEANS, MILK, seller="김판매"))

    assert "김판매" not in task.goal and "판매자" not in task.goal


def test_lookup_and_search_tasks_start_at_the_answer_page():
    lookup = lookup_task(LookupProductPayload(product_id="5100201"))
    search = search_task(SearchProductsPayload(keyword="원두 1kg & 홀빈"))

    assert (lookup.start_path, lookup.limits) == ("/goods/5100201", LOOKUP_LIMITS)
    assert search.start_path == "/search?sword=%EC%9B%90%EB%91%90%201kg%20%26%20%ED%99%80%EB%B9%88"   # 공백 · & 도 경로 안에 둔다
    assert search.limits == LOOKUP_LIMITS and "finish" in lookup.goal and "finish" in search.goal


def test_product_id_cannot_leave_the_mall_path():
    # 상품 번호에 / · ? 가 섞여도 /goods/ 아래 한 칸으로만 연다
    assert lookup_task(LookupProductPayload(product_id="../mypage?x=1")).start_path == "/goods/..%2Fmypage%3Fx%3D1"


# ---------- 명령 처리 (HTTP 로 가짜 실행기) ----------


def test_checkout_command_runs_over_http_until_the_order_page():
    browser = FakeBrowser()
    picker = Scripted([
        act(BrowserAction.CLICK, ref="o1"), act(BrowserAction.CLICK, ref="c1"),
        act(BrowserAction.OPEN, path="/goods/5100101"), act(BrowserAction.CLICK, ref="q2"), act(BrowserAction.CLICK, ref="q2"),
        act(BrowserAction.CLICK, ref="c1"), act(BrowserAction.OPEN, path="/cart"), act(BrowserAction.CLICK, ref="e40"),
    ])
    task = checkout_task(checkout_payload(BEANS, MILK))

    result = run(task, picker, browser)

    assert result.outcome == LoopOutcome.FINISHED and result.steps == 9
    assert browser.checkout == [("5100201", "홀빈", 1), ("5100101", None, 3)]
    assert not browser.aborted and browser.received[-1].action != BrowserAction.ABORT   # 실행기가 끝냈으니 그만두기를 보내지 않는다
    assert result.history[0]["path"] == "/goods/5100201"
    assert set(picker.goals) == {task.goal}


def test_finished_command_logs_its_masked_history_in_one_line(caplog):
    # 상한에 걸린 이유를 나중에 볼 수 있게 행동 기록을 남긴다. 가짜 쇼핑몰은 일부러 이름 · 주소 · 전화번호를 가리지 않고 준다
    caplog.set_level(logging.INFO, logger="app.browser_tasks")
    picker = Scripted([
        act(BrowserAction.CLICK, ref="o1"), act(BrowserAction.CLICK, ref="c1"),
        act(BrowserAction.OPEN, path="/cart"), act(BrowserAction.CLICK, ref="e40"),
    ])

    result = run(checkout_task(checkout_payload(BEANS)), picker, FakeBrowser())

    [line] = [r.getMessage() for r in caplog.records if r.getMessage().startswith("브라우저 조작 끝")]
    assert f"FINISHED · 요청 {result.steps}번" in line
    assert line.count(" / ") == result.steps - 1                       # 첫 기록은 시작 화면 열기다
    assert '3. click c1 (button "장바구니 담기") → OK' in line and "4. open /cart → OK" in line
    for secret in (TOKEN, ACCOUNT_NAME, ADDRESS, PHONE):
        assert secret not in caplog.text


class Failing:
    """형식에 맞는 행동을 끝내 주지 못하는 선택기."""

    def pick(self, goal, page, notes, done):
        raise StepPickError("형식 오류")


def test_checkout_that_gives_up_sends_abort_to_free_the_executor():
    """주문서까지 못 가고 끝나면 그만두기(abort)를 보내 실행기 명령을 바로 끝낸다 (PR #599 리뷰, EXECUTOR_BUSY)."""
    browser = FakeBrowser()

    result = run(checkout_task(checkout_payload(BEANS)), Failing(), browser)

    assert result.outcome == LoopOutcome.PICK_FAILED
    assert browser.aborted and browser.received[-1].action == BrowserAction.ABORT


def test_lookup_command_finishes_on_its_first_page():
    browser = FakeBrowser(answer_page=lambda path: path == "/goods/5100201")

    result = run(lookup_task(LookupProductPayload(product_id="5100201")), Scripted([act(BrowserAction.FINISH)]), browser)

    assert result.outcome == LoopOutcome.FINISHED and result.steps == 2


def test_lookup_and_search_goals_say_not_to_change_the_cart():
    for task in (lookup_task(LookupProductPayload(product_id="5100201")), search_task(SearchProductsPayload(keyword="원두"))):
        assert READ_ONLY in task.goal
    assert READ_ONLY not in checkout_task(checkout_payload(BEANS)).goal


def test_lookup_command_over_http_cannot_add_to_cart():
    # 모델이 조회 명령에서 [장바구니 담기] · [주문하기] 로 가려 해도 실행기가 막는다 (PR #488 리뷰)
    browser = FakeBrowser(answer_page=lambda path: path == "/goods/5100201")
    picker = Scripted([act(BrowserAction.CLICK, ref="o1"), act(BrowserAction.CLICK, ref="c1"),
                       act(BrowserAction.OPEN, path="/cart"), act(BrowserAction.FINISH)])

    result = run(lookup_task(LookupProductPayload(product_id="5100201")), picker, browser)

    assert result.outcome == LoopOutcome.FINISHED
    assert browser.cart == [] and browser.checkout is None
    assert [h["result"] for h in result.history].count("ACTION_NOT_ALLOWED") == 2


def test_wrong_command_token_is_raised():
    with pytest.raises(BrowserToolError) as caught:
        run(lookup_task(LookupProductPayload(product_id="5100201")), Scripted([]), FakeBrowser(), token="다른 토큰")

    assert caught.value.code == BrowserErrorCode.INVALID_COMMAND_TOKEN
    assert TOKEN not in str(caught.value)


# ---------- 추적 (LangSmith): 가린 글만 남는다 ----------


class StructuredFake:
    """LlmStepPicker 의 with_structured_output 자리에 정해 둔 답을 주는 Runnable (추적에 하위 실행으로 남는다)."""

    def __init__(self, choices):
        self._choices = list(choices)

    def with_structured_output(self, schema, method=None):
        return RunnableLambda(lambda prompt: self._choices.pop(0), name="FakeStepModel")


def test_traces_keep_only_masked_page_text(recording):  # noqa: F811
    tracing, client = recording
    browser = FakeBrowser()
    picker = LlmStepPicker(StructuredFake([
        StepChoice(action="click", ref="o1", reason="홀빈"),
        StepChoice(action="click", ref="c1", reason="담기"),
        StepChoice(action="type", ref="e2", text="원두", reason="검색"),     # 모델은 가린 화면만 봐서 이름 · 주소를 모른다
        StepChoice(action="open", path="/cart", reason="장바구니"),
        StepChoice(action="click", ref="e40", reason="주문"),
    ]))
    task = checkout_task(checkout_payload(BEANS, seller="김판매"))
    trace = tracing.start(name="CREATE_CHECKOUT", tags=["browser"], metadata={})

    result = RunnableLambda(lambda _: run(task, picker, browser), name="browser_command").invoke(None, config=trace.config)
    tracing.flush()

    assert result.outcome == LoopOutcome.FINISHED
    sent = json.dumps(client.sent, ensure_ascii=False)
    assert "FakeStepModel" in sent and "[이름]님" in sent and "[주소]" in sent   # 모델 호출이 실제로 추적됐다
    assert ACCOUNT_NAME not in sent and "가상로" not in sent and ADDRESS not in sent
    assert PHONE not in sent and TOKEN not in sent
    assert "김판매" not in sent                                          # 명령의 판매자 이름은 목표 글에도 없다 (#564)
