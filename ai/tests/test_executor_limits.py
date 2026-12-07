"""실행기 브라우저 도구 상한: 행동 횟수 · 시간 (#462, contracts/browser-tools/README.md 상한)."""

import json
from pathlib import Path

import pytest

from app import browser_loop
from app.models.executor import COMMAND_ADAPTER
from executor.limits import CHECKOUT_LIMITS, LOOKUP_LIMITS, Limits, StepBudget, limits_for

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "executor"
START = 1000.0                                              # time.monotonic() 값 흉내


def command(type_: str, payload: dict):
    base = json.loads((CONTRACTS / "command.lookup-product.json").read_text(encoding="utf-8"))
    return COMMAND_ADAPTER.validate_python(base | {"type": type_, "payload": payload})


def steps(budget: StepBudget, now: float) -> tuple[int, int, int]:
    s = budget.steps(now)
    return s.used, s.limit, s.seconds_left


# ---------- 명령별 상한 ----------


def test_limits_match_contract_and_ai_worker():
    # 계약 README 의 시작값. AI 워커도 같은 값으로 미리 멈춘다 → 한쪽만 바꾸면 여기서 걸린다
    assert (LOOKUP_LIMITS.max_steps, LOOKUP_LIMITS.max_seconds) == (20, 120.0)
    assert (CHECKOUT_LIMITS.max_steps, CHECKOUT_LIMITS.max_seconds) == (60, 300.0)
    for mine, theirs in ((LOOKUP_LIMITS, browser_loop.LOOKUP_LIMITS), (CHECKOUT_LIMITS, browser_loop.CHECKOUT_LIMITS)):
        assert (mine.max_steps, mine.max_seconds) == (theirs.max_steps, theirs.max_seconds)


def test_limits_for_command():
    assert limits_for(command("LOOKUP_PRODUCT", {"productId": "5100201"})) == LOOKUP_LIMITS
    assert limits_for(command("SEARCH_PRODUCTS", {"keyword": "원두"})) == LOOKUP_LIMITS
    checkout = json.loads((CONTRACTS / "command.create-checkout.json").read_text(encoding="utf-8"))
    assert limits_for(COMMAND_ADAPTER.validate_python(checkout)) == CHECKOUT_LIMITS


def test_list_orders_has_no_browser_tools():
    with pytest.raises(ValueError):
        limits_for(command("LIST_ORDERS", {"orderedFrom": "2026-11-30T00:00:00+09:00"}))


@pytest.mark.parametrize(("max_steps", "max_seconds"), [(0, 10.0), (-1, 10.0), (5, 0.0), (5, -1.0)])
def test_limits_must_be_positive(max_steps, max_seconds):
    with pytest.raises(ValueError):
        Limits(max_steps, max_seconds)


# ---------- 횟수 ----------


def test_request_at_limit_passes_and_next_one_stops():
    budget = StepBudget(Limits(max_steps=3, max_seconds=60.0), START)

    assert [budget.use(START + 1) for _ in range(3)] == [True, True, True]     # 3번째(상한)까지는 처리한다
    assert steps(budget, START + 1) == (3, 3, 59)

    assert budget.use(START + 1) is False                   # 4번째 요청에서 명령을 끝낸다
    assert budget.use(START + 1) is False
    assert budget.used == 3                                 # 막은 요청은 세지 않는다


def test_new_budget_has_used_nothing():
    assert steps(StepBudget(LOOKUP_LIMITS, START), START) == (0, 20, 120)


# ---------- 시간 ----------


@pytest.mark.parametrize(("elapsed", "allowed"), [(0.0, True), (59.999, True), (60.0, False), (60.001, False), (3600.0, False)])
def test_time_limit(elapsed, allowed):
    budget = StepBudget(Limits(max_steps=10, max_seconds=60.0), START)

    assert budget.timed_out(START + elapsed) is (not allowed)   # 제한 시간과 정확히 같은 때도 끝이다
    assert budget.use(START + elapsed) is allowed
    assert budget.used == (1 if allowed else 0)


@pytest.mark.parametrize(("elapsed", "left"), [(0.0, 60), (0.001, 59), (0.999, 59), (1.0, 59), (59.0, 1), (59.5, 0), (60.0, 0), (99.0, 0)])
def test_seconds_left_rounds_down_and_never_negative(elapsed, left):
    budget = StepBudget(Limits(max_steps=10, max_seconds=60.0), START)

    assert budget.steps(START + elapsed).seconds_left == left
