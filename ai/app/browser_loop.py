"""브라우저 조작 루프 (#461): 화면 글 읽기 → 선택기(LLM)가 다음 행동 고르기 → 브라우저 도구 부르기 → 끝날 때까지.

contracts/browser-tools/README.md 의 클라이언트 쪽이다. 실행기(#462)가 명령을 끝내면 결과는 실행기가 고정 코드로 만들어
Spring 에 보고한다. 이 루프는 "어떻게 끝났는지"만 돌려준다 (AI 가 말한 값을 결과로 쓰지 않는다).

- 선택기에는 app/page_text.text_for_model 로 가린 글만 넘긴다. 주문서 · 마이페이지 같은 화면이 오면 넘기지 않고 멈춘다
- 선택기는 앞 행동을 기억하지 못하므로, 지금까지 한 행동(가린 값 · 누른 요소 이름 · 결과)을 매번 함께 넘긴다
  (실제 모델 확인에서 [장바구니 담기]를 두 번 누른 일이 있었다)
- 기록(history)에도 가린 값만 남긴다. 화면 글 원문은 로그 · 결과 어디에도 남기지 않는다
- 실행기와 같은 상한(행동 횟수 · 시간)을 워커도 따로 센다. 모든 요청(read 포함)이 한 번이다.
  시간은 브라우저 요청 전뿐 아니라 선택기 호출 · 형식 오류 재시도 전에도 본다 (응답을 기다리다 넘길 수 있다)
- 화면 오류(PAGE_ERROR) 때 열기 · 읽기 · 입력 · finish 는 다시 보내도 결과가 같아 그대로 다시 보낸다. 누르기는 반영됐는지
  모르므로 다시 보내지 않고 화면을 먼저 다시 읽는다 ([장바구니 담기]가 두 번 반영되지 않게, PR #488 리뷰)
- 실행기 브라우저 상태는 체크포인트로 되살릴 수 없으므로 루프 전체를 그래프 노드 하나 안에서 돈다
  (워커가 중간에 죽으면 그 명령은 처음부터 다시 한다, docs/rules/ai.md 상태 저장 · 재개)
"""

import logging
import time
from collections.abc import Callable
from dataclasses import dataclass, field
from enum import StrEnum
from typing import Any, Protocol
from urllib.parse import urlsplit

from app.clients.browser import BrowserToolError
from app.models.browser import BrowserAction, BrowserErrorCode, BrowserRequest, BrowserResponse
from app.page_text import mask_value, text_for_model

logger = logging.getLogger(__name__)

MAX_PAGE_ERRORS = 2                             # 화면 열기 실패(PAGE_ERROR)를 연달아 다시 해 보는 횟수
MAX_PICK_ERRORS = 2                             # 선택기 형식 오류를 연달아 다시 물어보는 횟수
MAX_NOTES = 5                                   # 선택기에 넘기는 최근 알림 수
MAX_DONE = 15                                   # 선택기에 넘기는 최근 행동 수
# 화면 오류 때 같은 요청을 다시 보내도 되는 행동. 누르기(CLICK)는 반영됐을 수 있어 빠진다 (계약 README 오류)
RESENDABLE = frozenset({BrowserAction.OPEN, BrowserAction.READ, BrowserAction.TYPE, BrowserAction.FINISH})


class LoopOutcome(StrEnum):
    FINISHED = "FINISHED"                       # 실행기가 명령을 끝냄 (주문서 도착 · finish). 결과는 실행기가 Spring 에 보고한다
    STEP_LIMIT = "STEP_LIMIT"                   # 행동 횟수 · 시간 상한 (실행기 또는 워커)
    COMMAND_ENDED = "COMMAND_ENDED"             # 이미 끝난 명령 (만료 · 로그인 풀림 등, 실행기 COMMAND_FINISHED)
    PAGE_ERROR = "PAGE_ERROR"                   # 쇼핑몰 화면을 연달아 열지 못함
    PICK_FAILED = "PICK_FAILED"                 # 선택기가 연달아 형식에 맞는 행동을 주지 못함
    PRIVATE_PAGE = "PRIVATE_PAGE"               # 모델에 보내면 안 되는 화면을 받음 (실행기가 막았어야 한다)


class StepPickError(Exception):
    """선택기가 형식에 맞는 행동을 주지 않았다 (모델 검사 실패 · 응답 없음 · 거절)."""


class StepPicker(Protocol):
    def pick(self, goal: str, page: str, notes: list[str], done: list[str]) -> BrowserRequest:
        """다음 행동 하나. page 는 가린 화면 글, notes 는 최근 알림(막힌 화면 등), done 은 지금까지 한 행동(오래된 것부터).

        형식 오류면 StepPickError."""
        ...


class BrowserTools(Protocol):
    def send(self, request: BrowserRequest) -> BrowserResponse: ...


@dataclass(frozen=True)
class LoopLimits:
    max_steps: int
    max_seconds: float


# 계약 README 상한의 시작값과 같다
LOOKUP_LIMITS = LoopLimits(max_steps=20, max_seconds=120.0)
CHECKOUT_LIMITS = LoopLimits(max_steps=60, max_seconds=300.0)


@dataclass
class LoopResult:
    outcome: LoopOutcome
    steps: int                                  # 실행기에 보낸 요청 수
    # 행동마다 { action, path, ref, label, text, result } (가린 값만. label = 누르거나 입력한 요소의 역할 · 이름)
    history: list[dict[str, Any]] = field(default_factory=list)


def page_for_model(response: BrowserResponse) -> str | None:
    """선택기에 넘길 화면: 경로 · 제목 · 가린 글. 보내면 안 되는 화면이면 None."""
    page = response.page
    text = text_for_model(page.url, page.text)
    if text is None:
        return None
    parts = urlsplit(page.url)
    path = parts.path + (f"?{parts.query}" if parts.query else "")
    return f"경로: {mask_value(path)}\n제목: {mask_value(page.title)}\n화면:\n{text}"


def element_label(page: str | None, ref: str | None) -> str | None:
    """가린 화면 글에서 그 ref 요소의 역할 · 이름. 예) button "장바구니 담기". 없으면 None."""
    if not page or not ref:
        return None
    mark = f"[ref={ref}]"
    for line in page.splitlines():
        if mark in line:
            head = line.split(mark)[0].strip().removeprefix("- ").strip()
            while head.endswith("]") and "[" in head:          # [pressed] · [checked] 같은 표시는 뗀다
                head = head[: head.rindex("[")].rstrip()
            return head or None
    return None


def describe(step: dict[str, Any]) -> str:
    """기록 한 줄을 선택기에 넘길 글로. 예) click c1 (button "장바구니 담기") → OK"""
    target = step["path"] or step["ref"] or ""
    label = f" ({step['label']})" if step["label"] else ""
    typed = f' "{step["text"]}" 입력' if step["text"] else ""
    return f"{step['action']} {target}{label}{typed} → {step['result']}".replace("  ", " ")


def _record(request: BrowserRequest, result: str, page: str | None) -> dict[str, Any]:
    return {
        "action": request.action.value,
        "path": mask_value(request.path) if request.path else None,
        "ref": request.ref,
        "label": element_label(page, request.ref),
        "text": mask_value(request.text) if request.text else None,
        "result": result,
    }


def run_browser_loop(
    browser: BrowserTools,
    picker: StepPicker,
    goal: str,
    start_path: str,
    limits: LoopLimits,
    clock: Callable[[], float] = time.monotonic,
) -> LoopResult:
    """start_path 를 열고, 명령이 끝나거나 멈출 때까지 선택기가 고른 행동을 보낸다.

    토큰 오류(INVALID_COMMAND_TOKEN) · 계약 위반(INVALID_ACTION)은 루프가 고칠 수 없어 BrowserToolError 그대로 올린다.
    연결 오류 · 시간 초과(httpx 예외)도 그대로 올린다 (작업 실행기가 다시 시도한다).
    """
    started = clock()
    result = LoopResult(LoopOutcome.FINISHED, steps=0)
    notes: list[str] = []
    page_errors = pick_errors = 0

    def over_time() -> bool:
        return clock() - started >= limits.max_seconds

    def over_limit() -> bool:
        return result.steps >= limits.max_steps or over_time()

    def stopped_by_limit() -> LoopResult:
        result.outcome = LoopOutcome.STEP_LIMIT
        return result

    def send(request: BrowserRequest) -> BrowserResponse | BrowserToolError:
        result.steps += 1
        try:
            response = browser.send(request)
        except BrowserToolError as error:
            if error.code in (BrowserErrorCode.INVALID_COMMAND_TOKEN, BrowserErrorCode.INVALID_ACTION):
                raise
            return error
        return response

    def ended(error: BrowserToolError) -> LoopResult:
        result.outcome = LoopOutcome.STEP_LIMIT if error.code == BrowserErrorCode.STEP_LIMIT else LoopOutcome.COMMAND_ENDED
        return result

    current: BrowserResponse | None = None
    page: str | None = None                     # 선택기가 이번 행동을 고를 때 본 화면 (가린 글)
    request = BrowserRequest(action=BrowserAction.OPEN, path=start_path)
    while True:
        if over_limit():
            return stopped_by_limit()
        answer = send(request)
        result.history.append(_record(request, answer.code.value if isinstance(answer, BrowserToolError) else "OK", page))

        if isinstance(answer, BrowserToolError):
            if answer.finished:
                return ended(answer)
            if answer.code == BrowserErrorCode.PAGE_ERROR:
                page_errors += 1
                if page_errors > MAX_PAGE_ERRORS:
                    result.outcome = LoopOutcome.PAGE_ERROR
                    return result
                if request.action in RESENDABLE:
                    notes.append("화면을 열지 못했다. 같은 행동을 다시 해 본다")
                    continue                    # 같은 요청을 다시 보낸다
                # 누르기는 반영됐는지 모른다: 다시 누르지 않고 지금 화면을 읽어 선택기가 확인하게 한다
                notes.append(f"{request.ref} 를 누른 뒤 화면을 읽지 못했다. 반영됐을 수 있으니 화면(장바구니 개수 등)을 보고 "
                             "다시 누를지 정한다")
                request = BrowserRequest(action=BrowserAction.READ)
                continue
            if answer.code == BrowserErrorCode.REF_NOT_FOUND:
                notes.append(f"{request.ref} 로 하지 못했다: {mask_value(answer.message) or '지금 화면에 없다'}. 화면을 다시 읽었다")
                request = BrowserRequest(action=BrowserAction.READ)
                continue
            if answer.code == BrowserErrorCode.OUTSIDE_MALL:
                where = mask_value(request.path) if request.path else request.ref
                notes.append(f"갈 수 없는 화면이라 막혔다 ({where}). 다른 방법을 찾는다")
            elif answer.code == BrowserErrorCode.NOT_ANSWER_PAGE:
                notes.append("finish 했지만 지금 화면은 답이 아니다")
            elif answer.code == BrowserErrorCode.ACTION_NOT_ALLOWED:
                where = mask_value(request.path) if request.path else request.ref
                notes.append(f"이 명령에서는 장바구니 · 주문을 바꿀 수 없어 막혔다 ({where}). 화면만 보고 답을 찾는다")
            if current is None:                 # 첫 화면부터 막혔다: 읽을 화면이 없다
                request = BrowserRequest(action=BrowserAction.READ)
                continue
        else:
            page_errors = 0
            current = answer
            if current.finished:
                result.outcome = LoopOutcome.FINISHED
                return result

        page = page_for_model(current)
        if page is None:
            # 경로만 남긴다 (화면 글 · 쿼리는 남기지 않는다)
            logger.warning("브라우저 조작: 모델에 보내면 안 되는 화면을 받아 멈춤 (%s)", urlsplit(current.page.url).path)
            result.outcome = LoopOutcome.PRIVATE_PAGE
            return result
        while True:
            if over_time():                     # 응답을 기다리거나 다시 물어보는 사이에 시간이 다 됐다
                return stopped_by_limit()
            try:
                done = [describe(step) for step in result.history[-MAX_DONE:]]
                request = picker.pick(goal, page, notes[-MAX_NOTES:], done)
                pick_errors = 0
                break
            except StepPickError as exc:
                pick_errors += 1
                logger.warning("브라우저 조작: 다음 행동 선택 실패 (%s)", type(exc.__cause__ or exc).__name__)
                if pick_errors > MAX_PICK_ERRORS:
                    result.outcome = LoopOutcome.PICK_FAILED
                    return result
