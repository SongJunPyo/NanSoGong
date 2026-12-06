"""실행기 브라우저 테스트용 가짜 쇼핑몰 서버 (#462). 127.0.0.1 의 작은 HTTP 서버다. 데모 쇼핑몰 · 인터넷을 쓰지 않는다.

- FakeSite(pages): 경로 → HTML. 받은 요청(메서드 · 경로)을 hits 에 기억한다. delays 에 넣은 경로는 그만큼 늦게 답한다
- POST /api/connect/session 은 연결 토큰이 GOOD_TOKEN 일 때만 200 (demo-mall 의 토큰 로그인과 같은 흐름). 그 밖의 POST 는 200
- LOGIN_PAGE: /connect/session#token=… 화면. 성공하면 /main 으로 바뀌고 실패하면 "연결이 만료됐어요" 제목이 나온다
- open_session: 실제 Chromium 을 띄운다. 띄울 수 없으면 그 테스트를 건너뛴다 (CI 에는 Chromium 이 없다)
"""

import asyncio
import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pytest

GOOD_TOKEN = "good-connect-token"

LOGIN_PAGE = """<!doctype html><title>난소공 연결 로그인</title><div id="root"></div><script>
const token = new URLSearchParams(location.hash.slice(1)).get('token');
history.replaceState(null, '', location.pathname);
fetch('/api/connect/session', {method: 'POST', body: JSON.stringify({token})})
  .then((res) => { if (res.ok) location.replace('/main'); else throw new Error(); })
  .catch(() => { document.getElementById('root').innerHTML = '<h1>연결이 만료됐어요</h1>'; });
</script>"""


class FakeSite:
    def __init__(self, pages: dict[str, str] | None = None, delays: dict[str, float] | None = None):
        self.pages = pages or {}
        self.delays = delays or {}
        self.hits: list[str] = []                           # 받은 경로 (쿼리 포함)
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

            def _arrive(self) -> str:
                site.hits.append(self.path)
                path = self.path.split("?")[0]
                time.sleep(site.delays.get(path, 0))
                return path

            def do_GET(self):
                page = site.pages.get(self._arrive())
                self._send(200, page) if page is not None else self._send(404, "<!doctype html><title>없는 화면</title>")

            def do_POST(self):
                path = self._arrive()
                body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
                if path == "/api/connect/session" and body.get("token") != GOOD_TOKEN:
                    self._send(401, json.dumps({"error": "invalid_token"}), "application/json")
                else:
                    self._send(200, json.dumps({"loginId": "cafe01"}), "application/json")

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.server.server_port}"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def paths(self) -> list[str]:
        """받은 요청의 경로 (쿼리 제외)."""
        return [hit.split("?")[0] for hit in self.hits]

    def close(self):
        self.server.shutdown()
        self.server.server_close()


def run(coro):
    return asyncio.run(coro)


async def open_session(mall_url: str, work_dir, timeout_ms: int = 5000):
    from playwright.async_api import Error as PlaywrightError

    from executor.session import MallSession

    session = MallSession(mall_url, work_dir, timeout_ms=timeout_ms)
    try:
        await session.start()
    except PlaywrightError:
        pytest.skip("Chromium 을 띄울 수 없어 건너뜀 (playwright install chromium 필요)")
    return session
