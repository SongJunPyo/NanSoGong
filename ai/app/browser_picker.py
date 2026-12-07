"""브라우저 조작 루프의 다음 행동 선택기 (LLM, #461). 프롬프트: app/prompts/browser-step.md

상품 후보 선택기(app/graphs/purchase.py LlmCandidatePicker)와 같은 방식이다.
- 구조화 출력(StepChoice)으로 받아 계약 요청(BrowserRequest)으로 바꾼다. 계약에 맞지 않으면 StepPickError (루프가 다시 묻는다)
- 형식 오류 · 모델 거절만 StepPickError 로 바꾸고, 네트워크 · API 오류는 그대로 올려 작업 실행기가 다시 시도한다
- 넘기는 화면은 루프가 가린 글이다 (app/browser_loop.page_for_model). 이 파일은 원문을 받지 않는다
- 모델이 적은 이유(reason)는 실행기에 보내지도 기록하지도 않는다. 수동 확인(tests/manual)에서 보여 주려고 마지막 것만 들고 있다
"""

from langchain_core.exceptions import ModelRefusalError, OutputParserException
from langchain_core.language_models import BaseChatModel
from pydantic import ValidationError

from app.browser_loop import StepPickError
from app.models.base import CamelModel
from app.models.browser import BrowserAction, BrowserRequest
from app.prompts import render

NO_NOTES = "없음"
MAX_REASON = 200


class StepChoice(CamelModel):
    """모델이 고르는 다음 행동 (구조화 출력)."""

    action: BrowserAction
    path: str | None = None
    ref: str | None = None
    text: str | None = None
    reason: str = ""                            # 길어도 형식 오류로 보지 않는다 (보여 줄 때 MAX_REASON 자로 자른다)


def build_step_prompt(goal: str, page: str, notes: list[str], done: list[str]) -> str:
    return render(
        "browser-step",
        goal=goal,
        done="\n".join(f"{i}. {line}" for i, line in enumerate(done, start=1)) if done else NO_NOTES,
        notes="\n".join(f"- {note}" for note in notes) if notes else NO_NOTES,
        page=page,
    )


class LlmStepPicker:
    """LLM 구조화 출력으로 다음 행동을 받는다. 테스트에서는 가짜 모델만 쓴다 (실제 모델 = 과금)."""

    def __init__(self, chat_model: BaseChatModel, format_errors: tuple[type[Exception], ...] = ()):
        self._structured = chat_model.with_structured_output(StepChoice, method="json_schema")
        # ValueError: 구조화 출력 파서가 결과를 못 찾을 때 (ValidationError · OutputParserException 도 ValueError 다)
        self._format_errors = (ValueError, OutputParserException, ModelRefusalError, *format_errors)
        self.last_reason: str | None = None

    def pick(self, goal: str, page: str, notes: list[str], done: list[str]) -> BrowserRequest:
        prompt = build_step_prompt(goal, page, notes, done)  # 프롬프트 파일 오류가 형식 오류로 숨지 않게 try 밖에서 만든다
        self.last_reason = None
        try:
            choice = self._structured.invoke(prompt)
        except self._format_errors as exc:
            raise StepPickError("모델 출력이 다음 행동 형식에 맞지 않습니다") from exc
        if not isinstance(choice, StepChoice):          # 응답 없음(None) · 모델 객체가 아닌 값
            raise StepPickError("모델이 다음 행동을 돌려주지 않았습니다")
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
