"""실행기 브라우저 테스트용 가짜 쇼핑몰 서버 (#462). 127.0.0.1 의 작은 HTTP 서버다. 데모 쇼핑몰 · 인터넷을 쓰지 않는다.

- FakeSite(pages): 경로 → HTML. 받은 요청(메서드 · 경로)을 hits 에 기억한다. delays 에 넣은 경로는 그만큼 늦게 답한다
- POST /api/connect/session 은 연결 토큰이 GOOD_TOKEN 일 때만 200 (demo-mall 의 토큰 로그인과 같은 흐름). 그 밖의 POST 는 200
- LOGIN_PAGE: /connect/session#token=… 화면. 성공하면 /main 으로 바뀌고 실패하면 "연결이 만료됐어요" 제목이 나온다
- shop_pages: 메인 · 검색 · 상품(옵션 선택칸) · 장바구니 · 주문서 · 마이페이지 · 로그인 화면
- open_session: 실제 Chromium 을 띄운다. 띄울 수 없으면 그 테스트를 건너뛴다 (CI 는 ai.yml 이 Chromium 을 설치한다)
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


HEADER = """<header>
<a href="/main" aria-label="새벽곳간 홈">홈</a>
<input id="q" aria-label="검색어를 입력해주세요">
<button onclick="location.href = '/search?sword=' + encodeURIComponent(document.getElementById('q').value)">검색</button>
<a href="/mypage/order">한빛카페님</a>
<a href="/cart" aria-label="장바구니, 상품 1개">장바구니</a>
</header>"""


def _page(title: str, body: str) -> str:
    return f"<!doctype html><title>{title}</title>{HEADER}<main>{body}</main>"


def shop_pages(other_url: str) -> dict[str, str]:
    """가짜 쇼핑몰 화면들. 화면 문구는 데모 쇼핑몰과 같게 했다. other_url 은 다른 사이트(제휴 사이트 링크)다.

    [배송지 변경]은 /api/slow 응답 뒤에 마이페이지 주소로 바뀐다 (FakeSite 의 delays 로 늦춘다).
    """
    return {
        "/connect/session": LOGIN_PAGE,
        "/main": _page("새벽곳간", f'<h1>오늘의 추천</h1><a href="/goods/5100201">하우스 블렌드 원두 1kg</a>'
                                 f'<a href="{other_url}/evil">제휴 사이트</a>'),
        "/search": _page("검색", '<h1>검색 결과</h1><a href="/goods/5100201">하우스 블렌드 원두 1kg</a>'
                               '<button aria-label="하우스 블렌드 원두 1kg 장바구니 담기" '
                               "onclick=\"fetch('/api/cart', {method: 'POST'})\">담기</button>"),
        "/goods/5100201": _page("하우스 블렌드 원두 1kg", """<h1>하우스 블렌드 원두 1kg</h1>
<label for="deal">상품선택</label>
<select id="deal" onchange="document.getElementById('picked').textContent = this.selectedOptions[0].label; this.value = ''">
  <option value="">상품을 선택해주세요</option><option value="51002011">홀빈 (22,000원)</option>
  <option value="51002012">에스프레소용 분쇄 (22,000원)</option></select>
<p id="picked"></p>
<button aria-label="수량올리기" onclick="const q = document.getElementById('qty'); q.textContent = Number(q.textContent) + 1">+</button>
<span id="qty">1</span>
<button onclick="fetch('/api/cart', {method: 'POST'}).then(() => { document.getElementById('note').textContent = '장바구니에 상품을 담았습니다.'; })">장바구니 담기</button>
<p id="note" role="alert"></p>"""),
        "/goods/5100999": _page("품절 상품", "<h1>락토프리 우유 930mL</h1><button disabled>품절된 상품이에요</button>"),
        "/cart": _page("장바구니", """<h1>장바구니</h1><p>하우스 블렌드 원두 1kg · 홀빈</p>
<button onclick="fetch('/api/slow').then(() => history.pushState(null, '', '/mypage/address'))">배송지 변경</button>
<button onclick="location.href = '/member/login?internalUrl=%2Fcart'">로그인</button>
<button onclick="fetch('/api/checkout', {method: 'POST'}).then(() => { location.href = '/order/checkout/CK8F21AB'; })">22,000원 주문하기</button>"""),
        "/order/checkout/CK8F21AB": _page("주문서", "<h1>주문서</h1><p>받는 분 한빛카페</p>"),
        "/mypage/order": _page("주문 내역", "<h1>주문 내역</h1>"),
        "/member/login": _page("로그인", "<h1>로그인</h1>"),
    }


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
