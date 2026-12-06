"""실행기 브라우저 세션: 띄우기 · 다른 사이트 차단 · 토큰 로그인 · 화면 글 · 닫기 (#462).

실제 Chromium 을 띄워 이 파일의 가짜 쇼핑몰 서버(메모리, 127.0.0.1)를 연다. 데모 쇼핑몰 · 인터넷은 쓰지 않는다.
Playwright 나 Chromium 이 없으면 건너뛴다 (CI 에는 Chromium 이 없다 → 내 PC 에서만 돈다).
"""

import asyncio
import json
import logging
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pytest

pytest.importorskip("playwright")

from playwright.async_api import Error as PlaywrightError  # noqa: E402

from executor.session import (  # noqa: E402
    PROFILE_PREFIX,
    LoginResult,
    MallSession,
    PageError,
    PrivatePageError,
    clean_stale_profiles,
)

GOOD_TOKEN = "good-connect-token"
ACCOUNT_NAME = "한빛카페"
PHONE = "010-0000-1234"
ADDRESS = "서울특별시 성동구 가상로 12 1층"

LOGIN_PAGE = """<!doctype html><title>난소공 연결 로그인</title><div id="root"></div><script>
const token = new URLSearchParams(location.hash.slice(1)).get('token');
history.replaceState(null, '', location.pathname);
fetch('/api/connect/session', {method: 'POST', body: JSON.stringify({token})})
  .then((res) => { if (res.ok) location.replace('/main'); else throw new Error(); })
  .catch(() => { document.getElementById('root').innerHTML = '<h1>연결이 만료됐어요</h1>'; });
</script>"""

MAIN_PAGE = """<!doctype html><title>새벽곳간</title>
<header><a href="/main" aria-label="새벽곳간 홈">홈</a><a href="/mypage/order">%(name)s님</a></header>
<main><h1>오늘의 추천</h1>
<p>고객센터 %(phone)s</p><p>%(address)s</p>
<button>장바구니 담기</button>
<a id="out" href="%(other)s/evil">외부 링크</a>
<img src="%(other)s/pixel.png" alt="">
<link rel="stylesheet" href="%(other)s/font.css">
<script>fetch('%(other)s/track').catch(() => {}); try { new WebSocket('%(other_ws)s/ws'); } catch (e) {}</script>
</main>"""

MYPAGE = "<!doctype html><title>주문 내역</title><main><h1>주문 내역</h1><p>%(name)s</p></main>" % {"name": ACCOUNT_NAME}


class FakeSite:
    """127.0.0.1 의 작은 HTTP 서버. 받은 요청 경로를 기억한다."""

    def __init__(self, pages=None):
        self.pages = pages or {}
        self.hits: list[str] = []
        site = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):                   # 테스트 출력에 요청 기록을 찍지 않는다
                pass

            def _send(self, status: int, body: str, content_type: str = "text/html; charset=utf-8"):
                data = body.encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def do_GET(self):
                site.hits.append(self.path)
                page = site.pages.get(self.path.split("?")[0])
                self._send(200, page) if page is not None else self._send(404, "not found")

            def do_POST(self):
                site.hits.append(self.path)
                body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
                ok = self.path == "/api/connect/session" and body.get("token") == GOOD_TOKEN
                self._send(200 if ok else 401, json.dumps({"loginId": "cafe01"} if ok else {"error": "invalid_token"}),
                           "application/json")

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.server.server_port}"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()


@pytest.fixture
def other_site():
    site = FakeSite()                                       # 쇼핑몰이 아닌 사이트 (포트가 달라 다른 사이트다)
    yield site
    site.close()


@pytest.fixture
def mall(other_site):
    main = MAIN_PAGE % {"name": ACCOUNT_NAME, "phone": PHONE, "address": ADDRESS, "other": other_site.url,
                        "other_ws": other_site.url.replace("http://", "ws://")}
    site = FakeSite({"/connect/session": LOGIN_PAGE, "/main": main, "/mypage/order": MYPAGE})
    yield site
    site.close()


def run(coro):
    return asyncio.run(coro)


async def open_session(mall_url: str, work_dir, timeout_ms: int = 5000) -> MallSession:
    session = MallSession(mall_url, work_dir, timeout_ms=timeout_ms)
    try:
        await session.start()
    except PlaywrightError:
        pytest.skip("Chromium 을 띄울 수 없어 건너뜀 (playwright install chromium 필요)")
    return session


# ---------- 로그인 ----------


def test_login_with_valid_token_reaches_main(mall, tmp_path):
    async def scenario():
        session = await open_session(mall.url, tmp_path)
        try:
            assert await session.login(GOOD_TOKEN) == LoginResult.OK
            assert session.page.url == f"{mall.url}/main"
        finally:
            await session.close()

    run(scenario())
    # 토큰은 주소 # 뒤에만 있어 쇼핑몰 서버가 받은 경로에 남지 않는다
    assert not any(GOOD_TOKEN in path for path in mall.hits)


def test_login_with_bad_token_is_session_expired(mall, tmp_path, caplog):
    caplog.set_level(logging.DEBUG)

    async def scenario():
        session = await open_session(mall.url, tmp_path)
        try:
            assert await session.login("expired-connect-token") == LoginResult.SESSION_EXPIRED
        finally:
            await session.close()

    run(scenario())
    assert "expired-connect-token" not in caplog.text


def test_login_when_mall_is_down_is_page_error(tmp_path, caplog):
    caplog.set_level(logging.DEBUG)
    down = FakeSite()
    down.close()                                            # 포트만 받아 두고 서버를 끈다

    async def scenario():
        session = await open_session(down.url, tmp_path)
        try:
            assert await session.login(GOOD_TOKEN) == LoginResult.PAGE_ERROR
        finally:
            await session.close()

    run(scenario())
    assert GOOD_TOKEN not in caplog.text


def test_login_page_without_result_is_page_error(other_site, tmp_path):
    # 로그인 화면이 열렸는데 성공도 만료도 나오지 않는다 (쇼핑몰이 응답하지 않는 경우)
    stuck = FakeSite({"/connect/session": "<!doctype html><title>난소공 연결 로그인</title>"})

    async def scenario():
        session = await open_session(stuck.url, tmp_path, timeout_ms=1500)
        try:
            assert await session.login(GOOD_TOKEN) == LoginResult.PAGE_ERROR
        finally:
            await session.close()

    try:
        run(scenario())
    finally:
        stuck.close()


# ---------- 화면 글 ----------


def test_read_gives_masked_text_with_refs(mall, tmp_path):
    async def scenario():
        session = await open_session(mall.url, tmp_path)
        try:
            await session.login(GOOD_TOKEN)
            return await session.read()
        finally:
            await session.close()

    page = run(scenario())

    assert page.url == f"{mall.url}/main"
    assert page.title == "새벽곳간"
    assert 'button "장바구니 담기" [ref=' in page.text      # 누를 요소에 번호가 붙는다
    assert 'heading "오늘의 추천"' in page.text
    assert "[이름]님" in page.text and "[전화번호]" in page.text and "[주소]" in page.text
    for private in (ACCOUNT_NAME, PHONE, ADDRESS, "가상로"):
        assert private not in page.text


def test_read_refuses_private_page(mall, tmp_path):
    async def scenario():
        session = await open_session(mall.url, tmp_path)
        try:
            await session.login(GOOD_TOKEN)
            await session.page.goto(f"{mall.url}/mypage/order")
            with pytest.raises(PrivatePageError):
                await session.read()
        finally:
            await session.close()

    run(scenario())


def test_read_after_close_is_rejected(mall, tmp_path):
    async def scenario():
        session = await open_session(mall.url, tmp_path)
        page = session.page
        await session.close()
        with pytest.raises(RuntimeError):
            await session.read()
        session._page = page                                # 닫힌 브라우저의 화면을 읽으려 하면 화면 오류다
        with pytest.raises(PageError):
            await session.read()

    run(scenario())


# ---------- 다른 사이트 차단 ----------


def test_requests_to_other_sites_are_blocked(mall, other_site, tmp_path):
    async def scenario():
        session = await open_session(mall.url, tmp_path)
        try:
            await session.login(GOOD_TOKEN)                 # /main 이 다른 사이트의 그림 · 글꼴 · fetch · 웹소켓을 부른다
            await session.page.wait_for_load_state("load")
            await session.page.click("#out")                # 다른 사이트로 가는 링크
            await session.page.wait_for_timeout(300)
            assert session.page.url == f"{mall.url}/main"   # 화면은 그대로다
            assert "오늘의 추천" in (await session.read()).text
            try:
                await session.page.goto(f"{other_site.url}/evil")
            except PlaywrightError:
                pass
            assert session.page.url == f"{mall.url}/main"
        finally:
            await session.close()

    run(scenario())
    assert other_site.hits == []                            # 다른 사이트에는 요청이 한 건도 가지 않았다


def test_new_window_is_closed(mall, tmp_path):
    async def scenario():
        session = await open_session(mall.url, tmp_path)
        try:
            await session.login(GOOD_TOKEN)
            await session.page.evaluate("window.open('/main')")
            await session.page.wait_for_timeout(500)
            assert len(session.page.context.pages) == 1
        finally:
            await session.close()

    run(scenario())


# ---------- 닫기 · 임시 파일 ----------


def test_close_removes_profile_dir(mall, tmp_path):
    async def scenario():
        session = await open_session(mall.url, tmp_path)
        profile = session.profile_dir
        assert profile.is_dir() and profile.parent == tmp_path and profile.name.startswith(PROFILE_PREFIX)
        await session.login(GOOD_TOKEN)                     # 저장소 · 캐시 파일이 생긴 뒤에 닫는다
        await session.close()
        await session.close()                               # 두 번 닫아도 된다
        return profile

    profile = run(scenario())

    assert not profile.exists()
    assert list(tmp_path.iterdir()) == []


def test_clean_stale_profiles_removes_only_executor_dirs(tmp_path):
    stale = tmp_path / f"{PROFILE_PREFIX}abc123"
    (stale / "Default").mkdir(parents=True)
    (stale / "Default" / "Cookies").write_text("x", encoding="utf-8")
    other_dir = tmp_path / "other-dir"
    other_dir.mkdir()
    same_name_file = tmp_path / f"{PROFILE_PREFIX}file.txt"
    same_name_file.write_text("x", encoding="utf-8")

    assert clean_stale_profiles(tmp_path) == 1

    assert not stale.exists()
    assert other_dir.exists() and same_name_file.exists()   # 실행기 폴더가 아닌 것은 건드리지 않는다
