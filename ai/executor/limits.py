"""브라우저 도구의 행동 횟수 · 시간 상한 (#462). contracts/browser-tools/README.md 의 "상한".

- 명령마다 요청 수와 시간을 센다. 모든 요청(read · 오류 응답 포함, 토큰 오류 제외)이 한 번이다
- 상한을 넘는 요청이 오거나 시간이 다 되면 명령을 끝낸다 (AI 워커에는 409 STEP_LIMIT, Spring 에는 FAILED · STEP_LIMIT)
- 값은 계약의 시작값이다. AI 워커(app/browser_loop.py)도 같은 값으로 미리 멈춘다 (tests/test_executor_limits.py 가 같은지 확인한다).
  실행기 이미지가 AI 워커의 조작 루프를 들고 가지 않도록 상수를 따로 둔다
시각은 time.monotonic() 같은 초 단위 값으로 받는다 (벽시계가 바뀌어도 흔들리지 않게).
"""

import math
from dataclasses import dataclass

from app.models.browser import Steps
from app.models.executor import CreateCheckoutCommand, ExecutorCommand, LookupProductCommand, SearchProductsCommand


@dataclass(frozen=True)
class Limits:
    max_steps: int
    max_seconds: float

    def __post_init__(self) -> None:
        if self.max_steps <= 0 or self.max_seconds <= 0:
            raise ValueError("상한은 0 보다 커야 합니다")


LOOKUP_LIMITS = Limits(max_steps=20, max_seconds=120.0)         # LOOKUP_PRODUCT · SEARCH_PRODUCTS
CHECKOUT_LIMITS = Limits(max_steps=60, max_seconds=300.0)       # CREATE_CHECKOUT


def limits_for(command: ExecutorCommand) -> Limits:
    if isinstance(command, (LookupProductCommand, SearchProductsCommand)):
        return LOOKUP_LIMITS
    if isinstance(command, CreateCheckoutCommand):
        return CHECKOUT_LIMITS
    raise ValueError(f"{command.type} 명령은 브라우저 도구를 쓰지 않습니다")     # LIST_ORDERS 는 고정 코드로만 처리한다


class StepBudget:
    """명령 하나의 요청 수 · 시간. 요청을 받을 때마다 use() 를 부른다."""

    def __init__(self, limits: Limits, started: float):
        self.limits = limits
        self.used = 0
        self._deadline = started + limits.max_seconds

    def use(self, now: float) -> bool:
        """요청 하나를 센다. 처리해도 되면 True, 상한을 넘었으면 False (세지 않는다. 그 명령을 끝낸다)."""
        if self.timed_out(now) or self.used >= self.limits.max_steps:
            return False
        self.used += 1
        return True

    def timed_out(self, now: float) -> bool:
        """시간이 다 됐는지. 요청이 오지 않아도 이때 명령을 끝낸다."""
        return now >= self._deadline

    def steps(self, now: float) -> Steps:
        """응답에 넣는 값: 쓴 횟수 · 상한 · 남은 시간(초, 내림)."""
        return Steps(used=self.used, limit=self.limits.max_steps, seconds_left=max(0, math.floor(self._deadline - now)))
