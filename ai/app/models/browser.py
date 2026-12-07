"""브라우저 도구 계약 초안 (#461 · #462). 예시 JSON: contracts/browser-tools/

AI 워커가 명령 전용 토큰으로 실행기의 브라우저를 조작한다. 여기서는 주고받는 메시지 모양만 정한다.
- 요청 { action, path, ref, text }: 값이 없는 칸도 키는 항상 있고 null 이다
- 응답 { commandId, page, steps, finished }: 명령이 끝났으면 page 는 null
- 오류 { code, message, finished }
결제하는 행동은 없다. 주문서 화면에 가면 명령이 끝난다 (contracts/browser-tools/README.md).
"""

from enum import StrEnum
from uuid import UUID

from pydantic import Field, model_validator

from app.models.base import CamelModel

MAX_TYPE_TEXT = 100                             # type 으로 넣는 글 길이 한도


class BrowserAction(StrEnum):
    OPEN = "open"
    CLICK = "click"
    TYPE = "type"
    READ = "read"
    FINISH = "finish"
    ABORT = "abort"         # 워커가 조작을 그만둔다 (#580). 실행기가 명령을 바로 끝낸다. 모델은 고르지 않는다 (app/browser_picker.py)


# 행동마다 써야 하는 칸. 나머지 칸은 반드시 null 이다
_USES = {
    BrowserAction.OPEN: {"path"},
    BrowserAction.CLICK: {"ref"},
    BrowserAction.TYPE: {"ref", "text"},
    BrowserAction.READ: set(),
    BrowserAction.FINISH: set(),
    BrowserAction.ABORT: set(),
}


class BrowserRequest(CamelModel):
    """POST /commands/{commandId}/browser 본문."""

    action: BrowserAction
    path: str | None = None
    ref: str | None = Field(default=None, min_length=1, max_length=20, pattern=r"^\S+$")
    text: str | None = Field(default=None, min_length=1, max_length=MAX_TYPE_TEXT)

    @model_validator(mode="after")
    def _fields_match_action(self):
        uses = _USES[self.action]
        for name in ("path", "ref", "text"):
            if (getattr(self, name) is not None) != (name in uses):
                raise ValueError(f"{self.action.value} 행동에는 {name} 칸을 {'써야' if name in uses else '비워야'} 합니다")
        if self.path is not None and not _is_mall_path(self.path):
            raise ValueError("path 는 '/' 로 시작하는 쇼핑몰 안 경로여야 합니다 (전체 주소는 받지 않는다)")
        return self


def _is_mall_path(path: str) -> bool:
    """'/search?sword=원두' 꼴. '//다른주소' · 'https://…' · 공백 · 역슬래시는 받지 않는다 (다른 사이트로 가는 길을 막는다)."""
    return path.startswith("/") and not path.startswith("//") and "\\" not in path and not any(c.isspace() for c in path)


class PageView(CamelModel):
    url: str = Field(min_length=1)
    title: str
    text: str                                   # 접근성 트리 글. 실행기가 개인정보를 가린 뒤 준다 (app/page_text.py 로 한 번 더 가린다)


class Steps(CamelModel):
    used: int = Field(ge=0, strict=True)
    limit: int = Field(gt=0, strict=True)
    seconds_left: int = Field(ge=0, strict=True)


class BrowserResponse(CamelModel):
    command_id: UUID
    page: PageView | None
    steps: Steps
    finished: bool

    @model_validator(mode="after")
    def _page_unless_finished(self):
        if self.finished != (self.page is None):
            raise ValueError("명령이 끝났으면 page 는 null, 아니면 반드시 있어야 합니다")
        return self


class BrowserErrorCode(StrEnum):
    INVALID_ACTION = "INVALID_ACTION"               # 400 본문 모양이 틀림
    NOT_ANSWER_PAGE = "NOT_ANSWER_PAGE"             # 400 finish 했는데 지금 화면이 답이 아님
    INVALID_COMMAND_TOKEN = "INVALID_COMMAND_TOKEN"  # 401 토큰이 없거나 틀리거나 만료됨
    OUTSIDE_MALL = "OUTSIDE_MALL"                   # 403 갈 수 없는 화면
    ACTION_NOT_ALLOWED = "ACTION_NOT_ALLOWED"       # 403 조회 · 검색 명령에서 장바구니 · 주문을 바꾸는 행동
    REF_NOT_FOUND = "REF_NOT_FOUND"                 # 404 지금 화면에 그 ref 가 없음
    STEP_LIMIT = "STEP_LIMIT"                       # 409 상한을 넘어 명령을 끝냄
    COMMAND_FINISHED = "COMMAND_FINISHED"           # 409 이미 끝난 명령
    PAGE_ERROR = "PAGE_ERROR"                       # 502 쇼핑몰 화면을 열지 못함 (누르기는 반영됐을 수 있다)


# 명령을 끝내는 오류 (계약 README 오류 표의 finished)
FINISHING_CODES = frozenset({BrowserErrorCode.STEP_LIMIT, BrowserErrorCode.COMMAND_FINISHED})


class BrowserErrorBody(CamelModel):
    code: BrowserErrorCode
    message: str
    finished: bool

    @model_validator(mode="after")
    def _finished_matches_code(self):
        if self.finished != (self.code in FINISHING_CODES):
            raise ValueError("finished 는 STEP_LIMIT · COMMAND_FINISHED 일 때만 true 입니다")
        return self
