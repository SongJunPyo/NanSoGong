"""브라우저 행동 (#462). AI 워커가 고른 열기 · 누르기 · 입력을 실행하고, 화면 규칙(executor/pages.py)을 적용한다.

contracts/browser-tools/README.md 의 요청 · 오류를 따른다. 행동 하나의 결과는 넷 중 하나다.
- Outcome.OK: 했다. 바뀐 화면을 읽을 수 있다
- Outcome.CHECKOUT_CREATED: [주문하기]를 눌러 주문서 화면에 도착했다 → 명령을 끝낸다 (주문서 명령에서만)
- LoggedOutError: 행동 뒤 로그인 화면으로 넘어갔다 → 명령을 NEEDS_AUTH 로 끝낸다
- ActionError(code): OUTSIDE_MALL · ACTION_NOT_ALLOWED · REF_NOT_FOUND · PAGE_ERROR. 명령은 계속된다

막는 순서
- 누르기 전: 번호가 지금 화면에 있는지 → 조회 · 검색 명령에서 막는 버튼인지 → 링크면 가는 곳이 갈 수 있는 화면인지.
  여기서 막히면 누르지 않으므로 화면이 그대로다
- 누른 뒤: 도착한 화면이 갈 수 없는 곳이면 뒤로 가서 되돌리고 오류로 답한다 (버튼은 가는 곳을 미리 알 수 없다)

🚨 가정
- 입력(type)을 선택칸(<select>)에 쓰면 그 글과 이름이 같은 항목을 고른다. 데모 쇼핑몰은 옵션을 선택칸으로 고르는데
  선택칸의 항목에는 번호가 붙지 않아 누를 수 없기 때문이다. 같은 이름이 없으면 끝의 가격 괄호(쇼핑몰이 붙인다)를 뺀 이름이
  같은 항목이 하나일 때 그 항목을 고른다 (명령의 옵션 이름은 "홀빈", 화면의 항목은 "홀빈 (22,000원)")
- 누를 수 없는 상태(비활성)의 요소, 입력할 수 없는 요소, 선택칸에 없는 항목은 REF_NOT_FOUND 로 답한다.
  AI 워커는 이 오류를 받으면 화면을 다시 읽고 계속한다 (INVALID_ACTION 은 계약 위반으로 보고 작업을 멈춘다)
- 누른 뒤 요청이 잦아들 때까지 잠깐 기다린다 (쇼핑몰은 버튼을 누른 조금 뒤에 주소를 바꾼다). 그 뒤에 바뀌는 주소는 다음 행동 때 본다
"""

import asyncio
import re
from enum import StrEnum
from urllib.parse import urlsplit

from playwright.async_api import Error as PlaywrightError, Locator

from app.models.browser import BrowserErrorCode
from app.page_text import mask_value
from executor.pages import PageKind, classify, click_error, is_mall_url, navigation_error
from executor.session import MallSession

LOGIN_PAGE_PATH = "/member/login"
SETTLE_SECONDS = 3.0                            # 행동 뒤 요청이 잦아들기를 기다리는 최대 시간
QUIET_SECONDS = 0.3                             # 이만큼 요청 · 주소 변화가 없으면 화면이 자리를 잡았다고 본다
_REF = re.compile(r"[0-9A-Za-z]{1,20}")         # 번호는 영문 · 숫자뿐이다 (선택자에 다른 글자가 섞이지 않게)
# 화면 글 한 줄: - 역할 "이름" [표시] [ref=e2]: 글. 번호는 표시 자리에 있는 것만 본다 (이름 · 글 안의 '[ref=…]' 는 화면 내용이다)
_TRAILING_PRICE = re.compile(r"\s*\(\s*[\d,]+원\s*\)$")  # 항목 이름 끝의 가격 괄호: "홀빈 (22,000원)" → "홀빈"
_LINE = re.compile(r'^\s*- (?P<role>[\w-]+)(?: "(?P<name>(?:[^"\\]|\\.)*)")?(?P<marks>(?: \[[^\]]*\])*)')

# 요소가 무엇을 받는지: 선택칸이면 항목 이름들, 글을 넣는 칸이면 'TEXT', 그 밖에는 null
_INPUT_KIND = """element => element.tagName === 'SELECT'
    ? Array.from(element.options).map((option) => option.label.trim())
    : (element.matches('input, textarea, [contenteditable=""], [contenteditable="true"]') ? 'TEXT' : null)"""
_LINK_TARGET = "element => { const link = element.closest('a[href]'); return link ? link.href : null; }"


def role_and_name(snapshot: str | None, ref: str) -> tuple[str, str] | None:
    """마지막으로 읽은 화면 글에서 그 번호 요소의 역할 · 이름. 예) ('button', '장바구니 담기'). 없으면 None.

    번호는 바로 앞에 읽은 화면 글의 것만 쓸 수 있다.
    (요소를 다시 읽어 역할을 알아내지 않는다: Playwright 는 화면 글을 새로 뜨면 앞의 번호를 버린다)
    """
    if not snapshot or not _REF.fullmatch(ref):
        return None
    mark = f"[ref={ref}]"
    for line in snapshot.splitlines():
        match = _LINE.match(line)
        if match and mark in match["marks"].split():
            return match["role"], (match["name"] or "").replace('\\"', '"')
    return None


class Outcome(StrEnum):
    OK = "OK"
    CHECKOUT_CREATED = "CHECKOUT_CREATED"


class ActionError(Exception):
    """그 행동을 하지 않았거나 되돌렸다. message 는 선택칸에 없는 항목일 때만 그 선택칸의 항목 이름을 담는다
    (항목마다 가린다. 그 밖의 주소 · 화면 글은 넣지 않는다)."""

    def __init__(self, code: BrowserErrorCode, message: str | None = None):
        super().__init__(code.value)
        self.code = code
        self.message = message


def pick_option(options: list[str], text: str) -> int | None:
    """선택칸에서 고를 항목 번호. 이름이 같은 항목, 없으면 끝의 가격 괄호를 뺀 이름이 같은 항목이 하나뿐일 때 그 항목.
    가격이 아닌 괄호("(200g)" 등)는 떼지 않는다: 다른 포장 · 품절 항목을 고르지 않게."""
    wanted = text.strip()
    if wanted in options:
        return options.index(wanted)
    loose = [n for n, option in enumerate(options) if _TRAILING_PRICE.sub("", option) == wanted]
    return loose[0] if len(loose) == 1 else None


class LoggedOutError(Exception):
    """쇼핑몰 로그인이 풀렸다 (로그인 화면으로 넘어갔다)."""


class BrowserActions:
    def __init__(self, session: MallSession, read_only: bool, settle_seconds: float = SETTLE_SECONDS):
        """read_only: 조회 · 검색 명령이면 True (장바구니 · 주문을 바꾸는 행동을 막는다)."""
        self._session = session
        self._read_only = read_only
        self._settle_seconds = settle_seconds
        self._in_flight = 0
        page = session.page
        page.on("request", self._request_started)
        page.on("requestfinished", self._request_ended)
        page.on("requestfailed", self._request_ended)

    # ---------- 행동 ----------

    async def open(self, path: str) -> Outcome:
        """쇼핑몰 안의 화면을 연다. path 는 '/' 로 시작하는 경로 · 쿼리다."""
        target = classify(self._session.mall_url, path)
        if not path.startswith("/") or target.kind == PageKind.OUTSIDE:
            raise ActionError(BrowserErrorCode.OUTSIDE_MALL)
        self._check(navigation_error(target, self._read_only, by_click=False))
        try:
            await self._session.page.goto(self._session.mall_url + path, wait_until="domcontentloaded")
        except PlaywrightError:
            raise ActionError(BrowserErrorCode.PAGE_ERROR) from None
        return await self._after(by_click=False)

    async def click(self, ref: str) -> Outcome:
        """화면 글의 그 번호 요소를 누른다."""
        role, name = self._role_and_name(ref)
        element = await self._find(ref)
        try:
            if not await element.is_enabled():
                raise ActionError(BrowserErrorCode.REF_NOT_FOUND)       # 누를 수 없는 상태다
            current = classify(self._session.mall_url, self._session.page.url)
            self._check(click_error(current, role, name, self._read_only))
            link = await element.evaluate(_LINK_TARGET)
            if link is not None:                                        # 링크는 가는 곳을 미리 본다
                self._check(navigation_error(classify(self._session.mall_url, link), self._read_only, by_click=True))
            await element.click()
        except PlaywrightError:
            raise ActionError(BrowserErrorCode.PAGE_ERROR) from None
        return await self._after(by_click=True)

    async def type(self, ref: str, text: str) -> Outcome:
        """입력칸의 글을 text 로 바꾼다 (엔터는 누르지 않는다). 선택칸이면 text 와 이름이 같은 항목을 고른다 (pick_option)."""
        self._role_and_name(ref)
        element = await self._find(ref)
        try:
            kind = await element.evaluate(_INPUT_KIND)
            if kind is None or not await element.is_enabled():
                raise ActionError(BrowserErrorCode.REF_NOT_FOUND)       # 글을 넣을 수 없는 요소다
            if kind == "TEXT":
                if not await element.is_editable():
                    raise ActionError(BrowserErrorCode.REF_NOT_FOUND)
                await element.fill(text)
            else:
                index = pick_option(kind, text)
                if index is None:                                       # AI 가 다시 고를 수 있게 항목 이름을 알린다
                    raise ActionError(BrowserErrorCode.REF_NOT_FOUND, "선택칸에 그 이름의 항목이 없습니다. 항목: " + ", ".join(map(mask_value, kind)))
                await element.select_option(index=index)
        except PlaywrightError:
            raise ActionError(BrowserErrorCode.PAGE_ERROR) from None
        return await self._after(by_click=True)

    # ---------- 안쪽 ----------

    @staticmethod
    def _check(code: BrowserErrorCode | None) -> None:
        if code is not None:
            raise ActionError(code)

    async def _find(self, ref: str) -> Locator:
        if not _REF.fullmatch(ref):
            raise ActionError(BrowserErrorCode.REF_NOT_FOUND)
        element = self._session.page.locator(f"aria-ref={ref}")
        try:
            found = await element.count()
        except PlaywrightError:
            raise ActionError(BrowserErrorCode.PAGE_ERROR) from None
        if found != 1:
            raise ActionError(BrowserErrorCode.REF_NOT_FOUND)           # 없는 번호이거나 이전 화면의 번호다
        return element

    def _role_and_name(self, ref: str) -> tuple[str, str]:
        found = role_and_name(self._session.snapshot, ref)
        if found is None:
            raise ActionError(BrowserErrorCode.REF_NOT_FOUND)
        return found

    async def _after(self, by_click: bool) -> Outcome:
        """행동 뒤 도착한 화면을 본다. 갈 수 없는 곳이면 되돌리고 오류를 올린다."""
        page = self._session.page
        try:
            await self._settle()
            await page.wait_for_load_state("domcontentloaded")
        except PlaywrightError:
            raise ActionError(BrowserErrorCode.PAGE_ERROR) from None
        if is_mall_url(self._session.mall_url, page.url) and urlsplit(page.url).path == LOGIN_PAGE_PATH:
            raise LoggedOutError
        arrived = classify(self._session.mall_url, page.url)
        code = navigation_error(arrived, self._read_only, by_click)
        if code is not None:
            await self._restore()
            raise ActionError(code)
        return Outcome.CHECKOUT_CREATED if arrived.kind == PageKind.CHECKOUT else Outcome.OK

    async def _restore(self) -> None:
        """갈 수 없는 화면에서 이전 화면으로 되돌린다. 되돌린 곳도 갈 수 없는 화면이면 메인으로 간다."""
        page = self._session.page
        try:
            await page.go_back(wait_until="domcontentloaded")
            await self._settle()
            back = classify(self._session.mall_url, page.url)
            if navigation_error(back, self._read_only, by_click=False) is not None:
                await page.goto(f"{self._session.mall_url}/main", wait_until="domcontentloaded")
        except PlaywrightError:
            pass                                # 되돌리지 못해도 오류는 그대로 돌려준다. 다음 행동이 화면을 다시 본다

    async def _settle(self) -> None:
        """요청과 주소 변화가 QUIET_SECONDS 동안 없을 때까지 기다린다 (최대 settle_seconds)."""
        loop = asyncio.get_running_loop()
        page = self._session.page
        deadline = loop.time() + self._settle_seconds
        url, quiet_since = page.url, loop.time()
        while loop.time() < deadline:
            if self._in_flight > 0 or page.url != url:
                url, quiet_since = page.url, loop.time()
            elif loop.time() - quiet_since >= QUIET_SECONDS:
                return
            await asyncio.sleep(0.05)

    def _request_started(self, _request) -> None:
        self._in_flight += 1

    def _request_ended(self, _request) -> None:
        self._in_flight = max(0, self._in_flight - 1)
