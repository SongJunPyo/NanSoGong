"""브라우저 조작 루프의 다음 행동 선택기 (LLM, #461).

프롬프트는 둘로 나눈다
- app/prompts/browser-step-rules.md: 역할 · 행동 · 규칙. 값을 채우지 않아 매번 글자가 같다 → 시스템 메시지
- app/prompts/browser-step.md: 목표 · 지금까지 한 행동 · 알림 · 화면. 단계마다 바뀐다 → 사용자 메시지

상품 후보 선택기(app/graphs/purchase.py LlmCandidatePicker)와 같은 방식이다.
- 구조화 출력(StepChoice)으로 받아 계약 요청(BrowserRequest)으로 바꾼다. 계약에 맞지 않으면 StepPickError (루프가 다시 묻는다)
- 형식 오류 · 모델 거절만 StepPickError 로 바꾸고, 네트워크 · API 오류는 그대로 올려 작업 실행기가 다시 시도한다
- 넘기는 화면은 루프가 가린 글이다 (app/browser_loop.page_for_model). 이 파일은 원문을 받지 않는다
- 모델이 적은 이유(reason)는 실행기에 보내지도 기록하지도 않는다. 수동 확인(tests/manual)에서 보여 주려고 마지막 것만 들고 있다

프롬프트 캐싱 (cache_rules=True, Claude 전용. 회사별 값은 app/worker.py PROMPT_CACHE)
- 시스템 메시지(고정 규칙)에 cache_control 을 붙인다. 주문서 만들기 한 번에 최대 60번 묻는데(CHECKOUT_LIMITS),
  첫 호출이 규칙을 캐시에 쓰고 5분 안의 나머지 호출은 캐시에서 읽는다
- 규칙 글자가 한 글자라도 바뀌면 캐시가 맞지 않는다. 그래서 규칙에는 값을 채우지 않고, 바뀌는 값은 모두 사용자 메시지에 둔다
- 512 토큰보다 짧으면 표시를 붙여도 캐시되지 않는다 (Claude Opus 5.5 · Sonnet 5.5 · Haiku 5.5 기준. 오류는 나지 않는다)
"""

from typing import Literal

from langchain_core.language_models import BaseChatModel
from langchain_core.messages import BaseMessage, HumanMessage, SystemMessage
from pydantic import ValidationError

from app.browser_loop import StepPickError
from app.models.base import CamelModel
from app.models.browser import BrowserAction, BrowserRequest
from app.prompts import render
from app.structured_output import StructuredOutput

NO_NOTES = "없음"
MAX_REASON = 200
CACHE_CONTROL = {"type": "ephemeral"}            # 기본 5분. 단계 사이 간격이 5분보다 훨씬 짧아 1시간짜리(쓰기 2배)는 쓰지 않는다


class StepChoice(CamelModel):
    """모델이 고르는 다음 행동 (구조화 출력)."""

    # 그만두기(abort)는 고를 수 없다. 조작을 그만두는 것은 워커 코드가 정한다 (모델이 명령을 끝내 버리지 않게)
    action: Literal[BrowserAction.OPEN, BrowserAction.CLICK, BrowserAction.TYPE, BrowserAction.READ, BrowserAction.FINISH]
    path: str | None = None
    ref: str | None = None
    text: str | None = None
    reason: str = ""                            # 길어도 형식 오류로 보지 않는다 (보여 줄 때 MAX_REASON 자로 자른다)


def step_rules() -> str:
    """고정 규칙 (시스템 메시지). 값을 채우지 않는다 → 부를 때마다 글자가 같다."""
    return render("browser-step-rules")


def build_step_prompt(goal: str, page: str, notes: list[str], done: list[str]) -> str:
    """단계마다 바뀌는 부분 (사용자 메시지)."""
    return render(
        "browser-step",
        goal=goal,
        done="\n".join(f"{i}. {line}" for i, line in enumerate(done, start=1)) if done else NO_NOTES,
        notes="\n".join(f"- {note}" for note in notes) if notes else NO_NOTES,
        page=page,
    )


def build_step_messages(goal: str, page: str, notes: list[str], done: list[str], cache_rules: bool = False) -> list[BaseMessage]:
    """[시스템: 고정 규칙, 사용자: 이번 단계]. cache_rules 면 규칙 블록에 cache_control 을 붙인다 (Claude 전용 표시)."""
    rules = step_rules()
    system = SystemMessage(content=[{"type": "text", "text": rules, "cache_control": CACHE_CONTROL}]) if cache_rules else SystemMessage(content=rules)
    return [system, HumanMessage(content=build_step_prompt(goal, page, notes, done))]


class LlmStepPicker:
    """LLM 구조화 출력으로 다음 행동을 받는다. 테스트에서는 가짜 모델만 쓴다 (실제 모델 = 과금).

    cache_rules: 고정 규칙을 프롬프트 캐시에 둘지. Claude 만 True (다른 회사 SDK 는 cache_control 을 모른다)
    """

    def __init__(self, chat_model: BaseChatModel, format_errors: tuple[type[Exception], ...] = (), cache_rules: bool = False):
        self._structured = StructuredOutput(chat_model, StepChoice, format_errors)
        self._cache_rules = cache_rules
        self.last_reason: str | None = None

    def pick(self, goal: str, page: str, notes: list[str], done: list[str]) -> BrowserRequest:
        # 프롬프트 파일 오류가 형식 오류로 숨지 않게 try 밖에서 만든다
        prompt = build_step_messages(goal, page, notes, done, self._cache_rules)
        self.last_reason = None
        choice = self._structured.invoke(prompt, StepPickError, "모델 출력이 다음 행동 형식에 맞지 않습니다", "모델이 다음 행동을 돌려주지 않았습니다", strict=True)
        self.last_reason = choice.reason[:MAX_REASON]
        try:
            # 쓰지 않는 칸에 빈 글을 넣는 모델이 있어 빈 글은 null 로 본다. 그 밖의 계약 위반은 다시 묻는다
            return BrowserRequest(
                action=choice.action,
                path=choice.path or None,
                ref=choice.ref or None,
                text=choice.text or None,
            )
        except ValidationError as exc:
            raise StepPickError("모델이 고른 행동이 계약에 맞지 않습니다") from exc
