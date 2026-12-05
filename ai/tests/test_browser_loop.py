"""브라우저 조작 루프 (#461). 가짜 브라우저 · 가짜 선택기만 쓴다 (실제 실행기 · 쇼핑몰 · 모델 없음)."""

import json

import pytest

from app.browser_loop import (
    LOOKUP_LIMITS,
    MAX_DONE,
    MAX_PAGE_ERRORS,
    MAX_PICK_ERRORS,
    LoopLimits,
    LoopOutcome,
    StepPickError,
    run_browser_loop,
)
from app.clients.browser import BrowserToolError
from app.models.browser import BrowserAction, BrowserErrorCode, BrowserRequest
from tests.fake_browser import ACCOUNT_NAME, ADDRESS, PHONE, FakeBrowser

GOAL = "하우스 블렌드 원두 1kg 홀빈 1개를 장바구니에 담고 주문서를 만든다"
WIDE = LoopLimits(max_steps=60, max_seconds=300.0)


def open_(path):
    return BrowserRequest(action=BrowserAction.OPEN, path=path)


def click(ref):
    return BrowserRequest(action=BrowserAction.CLICK, ref=ref)


def type_(ref, text):
    return BrowserRequest(action=BrowserAction.TYPE, ref=ref, text=text)


FINISH = BrowserRequest(action=BrowserAction.FINISH)


class ScriptedPicker:
    """정해 둔 행동(또는 던질 예외)을 차례로 돌려주고, 받은 화면 · 알림을 기록한다."""

    def __init__(self, steps):
        self._steps = list(steps)
        self.pages: list[str] = []
        self.notes: list[list[str]] = []
        self.done: list[list[str]] = []

    def pick(self, goal, page, notes, done):
        assert goal == GOAL
        self.pages.append(page)
        self.notes.append(list(notes))
        self.done.append(list(done))
        step = self._steps.pop(0)
        if isinstance(step, Exception):
            raise step
        return step


CHECKOUT_STEPS = [type_("e2", "원두"), click("e3"), click("p5100201"), click("o1"), click("c1"), click("e5"), click("e40")]


def with_cart(browser: FakeBrowser) -> FakeBrowser:
    """장바구니에 우유 1개가 담긴 상태 ([주문하기] 로 명령이 끝날 수 있게)."""
    browser.cart.append(("5100101", None, 1))
    return browser


def run(browser, picker, start="/main", limits=WIDE, clock=None):
    kwargs = {"clock": clock} if clock else {}
    return run_browser_loop(browser, picker, GOAL, start, limits, **kwargs)


# ---------- 정상 흐름 ----------


def test_checkout_flow_ends_when_executor_finishes_the_command():
    browser, picker = FakeBrowser(), ScriptedPicker(CHECKOUT_STEPS)

    result = run(browser, picker)

    assert result.outcome == LoopOutcome.FINISHED
    assert browser.checkout == [("5100201", "홀빈", 1)]
    assert result.steps == browser.steps == 8                        # 첫 화면 열기 + 행동 7개
    assert [h["result"] for h in result.history] == ["OK"] * 8
    assert result.history[0] == {"action": "open", "path": "/main", "ref": None, "label": None, "text": None, "result": "OK"}


def test_picker_sees_only_masked_pages():
    browser, picker = FakeBrowser(), ScriptedPicker(CHECKOUT_STEPS)

    run(browser, picker)

    seen = "\n".join(picker.pages)
    assert ACCOUNT_NAME not in seen.replace("새벽곳간", "") and "가상로" not in seen   # 가짜 브라우저는 가리지 않은 글을 준다
    assert '"[이름]님"' in picker.pages[0]
    cart = picker.pages[-1]
    assert cart.startswith("경로: /cart\n제목: 장바구니 - 새벽곳간\n") and '"[주소]"' in cart and "[ref=e40]" in cart


def test_history_keeps_only_masked_values():
    browser = with_cart(FakeBrowser())
    picker = ScriptedPicker([type_("e2", f"{ACCOUNT_NAME} {PHONE}"), open_(f"/search?sword={PHONE}"), click("e5"), click("e40")])

    result = run(browser, picker)

    dumped = json.dumps(result.history, ensure_ascii=False)
    assert PHONE not in dumped and "[전화번호]" in dumped
    # 입력칸에 친 글(화면 글의 "이름": 값)도 선택기에 가린 채로 간다
    assert all(PHONE not in page for page in picker.pages)
    assert ': [전화번호] [ref=e2]' in picker.pages[1]


def test_lookup_finish_on_wrong_page_is_told_and_finish_on_answer_page_ends():
    browser = FakeBrowser(answer_page=lambda path: path == "/goods/5100201")
    picker = ScriptedPicker([FINISH, open_("/goods/5100201"), FINISH])

    result = run(browser, picker, start="/search?sword=원두", limits=LOOKUP_LIMITS)

    assert result.outcome == LoopOutcome.FINISHED
    assert result.history[1]["result"] == "NOT_ANSWER_PAGE"
    assert picker.notes[1] == ["finish 했지만 지금 화면은 답이 아니다"]


# ---------- 계속하는 오류 ----------


def test_missing_ref_rereads_the_page_and_tells_the_picker():
    browser, picker = with_cart(FakeBrowser()), ScriptedPicker([click("e99"), click("e5"), click("e40")])

    result = run(browser, picker)

    assert [h["action"] for h in result.history][:3] == ["open", "click", "read"]
    assert result.history[1]["result"] == "REF_NOT_FOUND"
    assert picker.notes[1] == ["e99 는 지금 화면에 없었다. 화면을 다시 읽었다"]


def test_blocked_page_keeps_the_current_page_and_tells_the_picker():
    # 머리말 이름 링크는 마이페이지로 가므로 막힌다
    browser, picker = with_cart(FakeBrowser()), ScriptedPicker([click("e4"), click("e5"), click("e40")])

    run(browser, picker)

    assert picker.notes[1] == ["갈 수 없는 화면이라 막혔다 (e4). 다른 방법을 찾는다"]
    assert picker.pages[1] == picker.pages[0]                       # 화면은 그대로다


def test_blocked_start_page_reads_where_the_browser_is():
    browser, picker = with_cart(FakeBrowser()), ScriptedPicker([click("e5"), click("e40")])

    run(browser, picker, start="/mypage/order")

    assert [h["action"] for h in browser_history(browser)] == ["open", "read", "click", "click"]
    assert picker.pages[0].startswith("경로: /main\n")


def browser_history(browser):
    return [{"action": r.action.value} for r in browser.received]


def test_page_error_is_retried_with_the_same_request():
    browser, picker = with_cart(FakeBrowser(fail=[BrowserErrorCode.PAGE_ERROR])), ScriptedPicker([click("e40")])

    run(browser, picker, start="/cart")

    assert [r.path for r in browser.received[:2]] == ["/cart", "/cart"]
    assert picker.notes[0] == ["화면을 열지 못했다. 같은 행동을 다시 해 본다"]


def test_page_errors_in_a_row_stop_the_loop():
    browser = FakeBrowser(fail=[BrowserErrorCode.PAGE_ERROR] * (MAX_PAGE_ERRORS + 1))

    result = run(browser, ScriptedPicker([]))

    assert result.outcome == LoopOutcome.PAGE_ERROR and result.steps == MAX_PAGE_ERRORS + 1


# ---------- 멈추는 경우 ----------


def test_executor_step_limit_ends_the_loop():
    browser = FakeBrowser(max_steps=3)

    result = run(browser, ScriptedPicker([click("e5"), click("e1"), click("e5")]))

    assert result.outcome == LoopOutcome.STEP_LIMIT and result.history[-1]["result"] == "STEP_LIMIT"


def test_worker_stops_at_its_own_step_limit_before_the_executor():
    browser = FakeBrowser(max_steps=60)

    result = run(browser, ScriptedPicker([click("e5"), click("e1"), click("e5")]), limits=LoopLimits(3, 300.0))

    assert result.outcome == LoopOutcome.STEP_LIMIT and browser.steps == 3      # 4번째 요청은 보내지 않는다


def test_worker_stops_at_its_time_limit():
    ticks = iter([0.0, 0.0, 50.0, 121.0])
    browser = FakeBrowser()

    result = run(browser, ScriptedPicker([click("e5"), click("e1")]), limits=LOOKUP_LIMITS, clock=lambda: next(ticks))

    assert result.outcome == LoopOutcome.STEP_LIMIT and browser.steps == 2


def test_ended_command_stops_the_loop():
    browser = FakeBrowser(fail=[None, BrowserErrorCode.COMMAND_FINISHED])     # 로그인이 풀려 실행기가 명령을 끝냄

    result = run(browser, ScriptedPicker([click("e5")]))

    assert result.outcome == LoopOutcome.COMMAND_ENDED


def test_private_page_is_never_sent_to_the_picker(caplog):
    browser = with_cart(FakeBrowser(leak_checkout_page=True))     # 실행기가 주문서 화면 글을 줘 버렸다
    picker = ScriptedPicker([click("e5"), click("e40")])

    with caplog.at_level("WARNING", logger="app.browser_loop"):
        result = run(browser, picker)

    assert result.outcome == LoopOutcome.PRIVATE_PAGE
    assert len(picker.pages) == 2                                   # 주문서 화면은 넘기지 않았다
    assert "/order/checkout/CK-8F21" in caplog.text
    assert ACCOUNT_NAME not in caplog.text and PHONE not in caplog.text and ADDRESS not in caplog.text


def test_token_error_is_raised_not_hidden():
    browser = FakeBrowser(fail=[BrowserErrorCode.INVALID_COMMAND_TOKEN])

    with pytest.raises(BrowserToolError) as caught:
        run(browser, ScriptedPicker([]))

    assert caught.value.code == BrowserErrorCode.INVALID_COMMAND_TOKEN


# ---------- 선택기 오류 ----------


def test_one_pick_error_is_asked_again():
    browser = with_cart(FakeBrowser())
    picker = ScriptedPicker([StepPickError("형식 오류"), click("e5"), click("e40")])

    result = run(browser, picker)

    assert result.outcome == LoopOutcome.FINISHED and browser.steps == 3


def test_pick_errors_in_a_row_stop_without_sending(caplog):
    browser = FakeBrowser()
    picker = ScriptedPicker([StepPickError("형식 오류")] * (MAX_PICK_ERRORS + 1))

    with caplog.at_level("WARNING", logger="app.browser_loop"):
        result = run(browser, picker)

    assert result.outcome == LoopOutcome.PICK_FAILED and browser.steps == 1   # 첫 화면 열기뿐
    assert "StepPickError" in caplog.text


# ---------- 지금까지 한 행동 (실제 모델이 [장바구니 담기]를 두 번 누른 일, 4c 수동 확인) ----------


def test_picker_gets_what_it_did_with_element_names():
    browser, picker = FakeBrowser(), ScriptedPicker(CHECKOUT_STEPS)

    run(browser, picker)

    assert picker.done[0] == ["open /main → OK"]
    assert picker.done[-1][-3:] == [
        'click o1 (button "홀빈") → OK',
        'click c1 (button "장바구니 담기") → OK',
        'click e5 (link "장바구니 1") → OK',
    ]


def test_done_list_has_only_masked_values():
    browser = with_cart(FakeBrowser())
    picker = ScriptedPicker([type_("e2", f"{ACCOUNT_NAME} {PHONE}"), click("e4"), click("e5"), click("e40")])

    run(browser, picker)

    done = "\n".join(picker.done[-1])
    assert 'type e2 (searchbox "검색어를 입력해주세요") "[전화번호]" 입력 → OK' in done
    assert 'click e4 (link "[이름]님") → OUTSIDE_MALL' in done
    assert PHONE not in done and ACCOUNT_NAME not in done


def test_done_list_keeps_only_recent_steps():
    browser = with_cart(FakeBrowser())
    picker = ScriptedPicker([click("e1")] * (MAX_DONE + 3) + [click("e5"), click("e40")])

    run(browser, picker)

    assert max(len(done) for done in picker.done) == MAX_DONE


def test_adding_the_same_product_again_adds_quantity_and_cart_can_fix_it():
    # 데모 쇼핑몰처럼 같은 상품 · 옵션은 한 줄로 합쳐진다. 장바구니에서 수량을 내려 목표대로 고칠 수 있다
    steps = [open_("/goods/5100201"), click("o1"), click("c1"), click("c1"), click("e5"), click("l0d"), click("e40")]
    browser, picker = FakeBrowser(), ScriptedPicker(steps)

    result = run(browser, picker)

    assert result.outcome == LoopOutcome.FINISHED
    assert "이미 담긴 상품이라 수량을 더했어요" in picker.pages[4]
    assert '- group "하우스 블렌드 원두 1kg 수량":' in picker.pages[5] and '    - text "2"' in picker.pages[5]
    assert browser.checkout == [("5100201", "홀빈", 1)]
