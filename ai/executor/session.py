"""브라우저 세션 (#462). 명령 하나에 Chromium 하나를 띄워 쇼핑몰에 로그인하고, 끝나면 닫고 임시 파일을 지운다.

- 띄우기: 화면 없는 Chromium. 저장 폴더(쿠키 · 저장소)는 work_dir 아래 임시 폴더이고 close() 가 지운다
- 다른 사이트 차단: 쇼핑몰과 같은 사이트가 아닌 요청 · 웹소켓을 모두 끊는다 (글꼴 · 외부 링크 포함). 새 창은 닫는다.
  파일 내려받기 · 서비스 워커는 끈다. 쇼핑몰 안의 어느 화면에 갈 수 있는지는 executor/pages.py 가 본다
- 로그인: 연결 토큰으로 /connect/session#token=… 을 연다 (contracts/mall-connect/README.md 쇼핑몰 화면).
  성공하면 /main 으로 바뀌고, 실패하면 "연결이 만료됐어요" 제목이 나온다
- 화면 글: 접근성 트리(누를 요소에 [ref=e2])를 이름 · 전화번호 · 주소를 가린 뒤 준다 (app/page_text.py).
  주문서 · 마이페이지 같은 개인 화면의 글은 주지 않는다

연결 토큰은 로그 · 예외 메시지에 넣지 않는다. Playwright 오류 글에는 주소(# 뒤 토큰 포함)가 들어가므로 그대로 올리거나 남기지 않는다.
"""

import asyncio
import logging
import shutil
import tempfile
from enum import StrEnum
from pathlib import Path
from urllib.parse import quote

from playwright.async_api import BrowserContext, Error as PlaywrightError, Page as BrowserPage, Playwright, async_playwright

from app.models.browser import PageView
from app.page_text import is_private_page, mask_page_text, mask_value
from executor.pages import PageKind, classify, is_mall_url

logger = logging.getLogger(__name__)

PROFILE_PREFIX = "nansogong-executor-"          # 브라우저 저장 폴더 이름 앞머리 (남은 폴더를 찾아 지울 때 쓴다)
LOGIN_PATH = "/connect/session"
LOGIN_EXPIRED_HEADING = "연결이 만료됐어요"
DEFAULT_TIMEOUT_MS = 15_000                     # 화면 하나를 여는 데 기다리는 시간. 데모 쇼핑몰은 처음 열 때 느릴 수 있다


class LoginResult(StrEnum):
    OK = "OK"
    SESSION_EXPIRED = "SESSION_EXPIRED"         # 연결 토큰이 만료 · 틀림 → NEEDS_AUTH · SESSION_EXPIRED
    PAGE_ERROR = "PAGE_ERROR"                   # 쇼핑몰 화면을 열지 못함 → FAILED · LOOKUP_ERROR


class PageError(Exception):
    """쇼핑몰 화면을 열거나 읽지 못했다. 메시지에 주소 · 화면 글을 넣지 않는다."""


class PrivatePageError(Exception):
    """개인 화면(주문서 · 마이페이지 · 로그인)이라 화면 글을 주지 않는다."""


def clean_stale_profiles(work_dir: Path) -> int:
    """실행기가 비정상 종료해 남은 브라우저 저장 폴더를 지운다. 실행기를 시작할 때 부른다. 지운 개수를 돌려준다."""
    removed = 0
    for path in work_dir.glob(f"{PROFILE_PREFIX}*"):
        if path.is_dir():
            shutil.rmtree(path, ignore_errors=True)
            removed += not path.exists()
    return removed


class MallSession:
    def __init__(self, mall_url: str, work_dir: Path, timeout_ms: int = DEFAULT_TIMEOUT_MS):
        self.mall_url = mall_url.rstrip("/")
        self._work_dir = work_dir
        self._timeout_ms = timeout_ms
        self._playwright: Playwright | None = None
        self._context: BrowserContext | None = None
        self._page: BrowserPage | None = None
        self.profile_dir: Path | None = None
        # 마지막으로 읽은 화면 글 (가리기 전). 번호([ref=…])는 이 글을 읽은 때의 화면에만 통한다. 메모리에만 둔다
        self.snapshot: str | None = None

    @property
    def page(self) -> BrowserPage:
        if self._page is None:
            raise RuntimeError("브라우저를 띄우지 않았습니다")
        return self._page

    async def start(self) -> None:
        """브라우저를 띄운다. 실패하면 만든 것을 모두 치우고 오류를 올린다."""
        self.profile_dir = Path(tempfile.mkdtemp(prefix=PROFILE_PREFIX, dir=self._work_dir))
        try:
            self._playwright = await async_playwright().start()
            self._context = await self._playwright.chromium.launch_persistent_context(
                str(self.profile_dir),
                headless=True,
                accept_downloads=False,
                service_workers="block",
                locale="ko-KR",
                timezone_id="Asia/Seoul",
            )
            self._context.set_default_timeout(self._timeout_ms)
            await self._context.route("**/*", self._guard_request)
            await self._context.route_web_socket("**/*", self._guard_web_socket)
            self._page = self._context.pages[0] if self._context.pages else await self._context.new_page()
            self._context.on("page", self._close_extra_page)
        except BaseException:
            await self.close()
            raise

    async def login(self, access_token: str) -> LoginResult:
        """연결 토큰으로 쇼핑몰에 로그인한다. 토큰은 주소 # 뒤에 둔다 (쇼핑몰 서버 기록에 남지 않는다)."""
        page = self.page
        try:
            await page.goto(f"{self.mall_url}{LOGIN_PATH}#token={quote(access_token, safe='')}", wait_until="domcontentloaded")
        except PlaywrightError:
            return LoginResult.PAGE_ERROR       # 오류 글에 토큰이 든 주소가 있어 남기지 않는다
        waits = {
            asyncio.ensure_future(page.wait_for_url(lambda url: classify(self.mall_url, url).kind == PageKind.MAIN)):
                LoginResult.OK,
            asyncio.ensure_future(page.get_by_role("heading", name=LOGIN_EXPIRED_HEADING).wait_for()):
                LoginResult.SESSION_EXPIRED,
        }
        try:
            pending = set(waits)
            while pending:
                done, pending = await asyncio.wait(pending, return_when=asyncio.FIRST_COMPLETED)
                for wait in done:
                    if wait.exception() is None:
                        return waits[wait]
            return LoginResult.PAGE_ERROR       # 둘 다 시간 안에 나오지 않았다
        finally:
            for wait in waits:
                wait.cancel()
            await asyncio.gather(*waits, return_exceptions=True)

    async def read(self) -> PageView:
        """지금 화면의 주소 · 제목 · 화면 글. 개인정보를 가린 뒤 준다."""
        page = self.page
        self.snapshot = None
        if is_private_page(page.url):
            raise PrivatePageError
        try:
            title = await page.title()
            text = await page.aria_snapshot(mode="ai")
        except PlaywrightError:
            raise PageError from None
        self.snapshot = text
        return PageView(url=page.url, title=mask_value(title), text=mask_page_text(text))

    async def close(self) -> None:
        """브라우저를 닫고 저장 폴더를 지운다. 여러 번 불러도 된다."""
        context, playwright, profile = self._context, self._playwright, self.profile_dir
        self._context = self._playwright = self._page = self.profile_dir = self.snapshot = None
        try:
            if context is not None:
                await context.close()
        except PlaywrightError:
            logger.warning("브라우저를 닫지 못했습니다")
        finally:
            if playwright is not None:
                await playwright.stop()
            if profile is not None and not await _remove_dir(profile):
                logger.warning("브라우저 저장 폴더를 지우지 못했습니다 (다음에 시작할 때 지웁니다)")

    async def _guard_request(self, route) -> None:
        if is_mall_url(self.mall_url, route.request.url):
            await route.continue_()
        else:
            # 화면 이동이면 'aborted': 지금 화면을 그대로 둔다 (오류 화면으로 바뀌지 않는다)
            await route.abort("aborted" if route.request.is_navigation_request() else "blockedbyclient")

    async def _guard_web_socket(self, web_socket) -> None:
        if is_mall_url(self.mall_url, web_socket.url):
            web_socket.connect_to_server()
        else:
            await web_socket.close()

    async def _close_extra_page(self, page: BrowserPage) -> None:
        """새 창 · 새 탭은 닫는다. 실행기는 화면 하나만 쓴다."""
        try:
            await page.close()
        except PlaywrightError:
            pass


async def _remove_dir(path: Path, tries: int = 10) -> bool:
    """폴더를 지운다. 브라우저가 파일을 놓는 데 잠깐 걸릴 수 있어 몇 번 다시 해 본다."""
    for _ in range(tries):
        shutil.rmtree(path, ignore_errors=True)
        if not path.exists():
            return True
        await asyncio.sleep(0.2)
    return False
