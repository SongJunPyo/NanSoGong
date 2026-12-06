"""실행기 브라우저 행동: 열기 · 누르기 · 입력과 화면 규칙 적용 (#462, contracts/browser-tools/README.md).

실제 Chromium 을 띄워 가짜 쇼핑몰 서버(tests/fake_mall_site.py)를 연다. 화면 문구는 데모 쇼핑몰과 같게 했다.
Playwright 나 Chromium 이 없으면 건너뛴다 (CI 에는 Chromium 이 없다 → 내 PC 에서만 돈다).
"""

import re
import time

import pytest

pytest.importorskip("playwright")

from app.models.browser import BrowserErrorCode  # noqa: E402
from executor.actions import ActionError, BrowserActions, LoggedOutError, Outcome, role_and_name  # noqa: E402
from tests.fake_mall_site import GOOD_TOKEN, LOGIN_PAGE, FakeSite, open_session, run  # noqa: E402

HEADER = """<header>
<a href="/main" aria-label="새벽곳간 홈">홈</a>
<input id="q" aria-label="검색어를 입력해주세요">
<button onclick="location.href = '/search?sword=' + encodeURIComponent(document.getElementById('q').value)">검색</button>
<a href="/mypage/order">한빛카페님</a>
<a href="/cart" aria-label="장바구니, 상품 1개">장바구니</a>
</header>"""


def page(title: str, body: str) -> str:
    return f"<!doctype html><title>{title}</title>{HEADER}<main>{body}</main>"


def pages(other_url: str) -> dict[str, str]:
    return {
        "/connect/session": LOGIN_PAGE,
        "/main": page("새벽곳간", f'<h1>오늘의 추천</h1><a href="/goods/5100201">하우스 블렌드 원두 1kg</a>'
                                 f'<a href="{other_url}/evil">제휴 사이트</a>'),
        "/search": page("검색", '<h1>검색 결과</h1><a href="/goods/5100201">하우스 블렌드 원두 1kg</a>'
                               '<button aria-label="하우스 블렌드 원두 1kg 장바구니 담기" '
                               "onclick=\"fetch('/api/cart', {method: 'POST'})\">담기</button>"),
        "/goods/5100201": page("하우스 블렌드 원두 1kg", """<h1>하우스 블렌드 원두 1kg</h1>
<label for="deal">상품선택</label>
<select id="deal" onchange="document.getElementById('picked').textContent = this.selectedOptions[0].label; this.value = ''">
  <option value="">상품을 선택해주세요</option><option value="51002011">홀빈 (22,000원)</option>
  <option value="51002012">에스프레소용 분쇄 (22,000원)</option></select>
<p id="picked"></p>
<button aria-label="수량올리기" onclick="const q = document.getElementById('qty'); q.textContent = Number(q.textContent) + 1">+</button>
<span id="qty">1</span>
<button onclick="fetch('/api/cart', {method: 'POST'}).then(() => { document.getElementById('note').textContent = '장바구니에 상품을 담았습니다.'; })">장바구니 담기</button>
<p id="note" role="alert"></p>"""),
        "/goods/5100999": page("품절 상품", "<h1>락토프리 우유 930mL</h1><button disabled>품절된 상품이에요</button>"),
        "/cart": page("장바구니", """<h1>장바구니</h1><p>하우스 블렌드 원두 1kg · 홀빈</p>
<button onclick="fetch('/api/slow').then(() => history.pushState(null, '', '/mypage/address'))">배송지 변경</button>
<button onclick="location.href = '/member/login?internalUrl=%2Fcart'">로그인</button>
<button onclick="fetch('/api/checkout', {method: 'POST'}).then(() => { location.href = '/order/checkout/CK8F21AB'; })">22,000원 주문하기</button>"""),
        "/order/checkout/CK8F21AB": page("주문서", "<h1>주문서</h1><p>받는 분 한빛카페</p>"),
        "/mypage/order": page("주문 내역", "<h1>주문 내역</h1>"),
        "/member/login": page("로그인", "<h1>로그인</h1>"),
    }


@pytest.fixture
def other_site():
    site = FakeSite()
    yield site
    site.close()


@pytest.fixture
def mall(other_site):
    site = FakeSite(pages(other_site.url), delays={"/api/slow": 0.4})
    yield site
    site.close()


class Browser:
    """테스트용 묶음: 로그인한 세션 + 행동. ref(이름) 으로 지금 화면 글에서 번호를 찾는다."""

    def __init__(self, session, actions, mall):
        self.session, self.actions, self.mall = session, actions, mall

    @property
    def path(self) -> str:
        return self.session.page.url.removeprefix(self.mall.url)

    async def ref(self, label: str) -> str:
        """화면 글에서 그 줄(예: 'button "검색"')의 번호. 화면을 읽어야 번호가 생긴다."""
        text = (await self.session.read()).text
        found = re.search(rf"{re.escape(label)}[^\n]*\[ref=([0-9A-Za-z]+)\]", text)
        assert found, f"화면 글에 {label} 이 없습니다:\n{text}"
        return found.group(1)

    async def fails(self, action, code: BrowserErrorCode) -> None:
        with pytest.raises(ActionError) as error:
            await action
        assert error.value.code == code


def scenario(mall, tmp_path, read_only: bool):
    """로그인한 브라우저로 테스트 본문을 돌리는 꾸미개."""

    def decorate(body):
        async def main():
            session = await open_session(mall.url, tmp_path)
            try:
                await session.login(GOOD_TOKEN)
                await body(Browser(session, BrowserActions(session, read_only, settle_seconds=2.0), mall))
            finally:
                await session.close()

        run(main())

    return decorate


OUTSIDE_MALL = BrowserErrorCode.OUTSIDE_MALL
NOT_ALLOWED = BrowserErrorCode.ACTION_NOT_ALLOWED
REF_NOT_FOUND = BrowserErrorCode.REF_NOT_FOUND


# ---------- 열기 ----------


def test_open(mall, tmp_path):
    @scenario(mall, tmp_path, read_only=False)
    async def _(b):
        assert await b.actions.open("/goods/5100201") == Outcome.OK
        assert b.path == "/goods/5100201"
        assert await b.actions.open("/search?sword=원두") == Outcome.OK
        assert await b.actions.open("/cart") == Outcome.OK                  # 주문서 명령은 장바구니를 연다

        for path in ("/mypage/order", "/member/login", "/order/checkout/process/toss", "/connect/session",
                     "/order/checkout/CK8F21AB",                           # 주문서는 직접 열 수 없다
                     "//evil.example.com/main", f"{mall.url}/main", "main"):
            await b.fails(b.actions.open(path), OUTSIDE_MALL)
        assert b.path == "/cart"                                            # 막힌 뒤에도 화면은 그대로다

    assert "/mypage/order" not in mall.paths() and "/order/checkout/CK8F21AB" not in mall.paths()


def test_open_cart_is_blocked_in_read_only_command(mall, tmp_path):
    @scenario(mall, tmp_path, read_only=True)
    async def _(b):
        await b.fails(b.actions.open("/cart"), NOT_ALLOWED)
        assert b.path == "/main"

    assert "/cart" not in mall.paths()


def test_open_when_mall_is_down_is_page_error(mall, tmp_path):
    @scenario(mall, tmp_path, read_only=False)
    async def _(b):
        mall.close()                                                        # 로그인한 뒤 쇼핑몰이 꺼졌다
        await b.fails(b.actions.open("/goods/5100201"), BrowserErrorCode.PAGE_ERROR)


# ---------- 누르기 ----------


def test_click_link_and_ref_errors(mall, tmp_path):
    @scenario(mall, tmp_path, read_only=True)
    async def _(b):
        old = await b.ref('link "하우스 블렌드 원두 1kg"')
        assert await b.actions.click(old) == Outcome.OK
        assert b.path == "/goods/5100201"

        await b.session.read()                                              # 새 화면의 번호
        await b.fails(b.actions.click(old), REF_NOT_FOUND)                  # 이전 화면의 번호
        for ref in ("zzz999", "e1>>css=a", "", "e 1", "x" * 21):
            await b.fails(b.actions.click(ref), REF_NOT_FOUND)
        assert b.path == "/goods/5100201"


def test_click_link_to_blocked_page_is_not_clicked(mall, other_site, tmp_path):
    @scenario(mall, tmp_path, read_only=False)
    async def _(b):
        await b.fails(b.actions.click(await b.ref('link "[이름]님"')), OUTSIDE_MALL)       # 마이페이지 링크
        await b.fails(b.actions.click(await b.ref('link "제휴 사이트"')), OUTSIDE_MALL)    # 다른 사이트 링크
        assert b.path == "/main"

    assert "/mypage/order" not in mall.paths()                              # 누르지 않았다
    assert other_site.hits == []


def test_button_that_leads_to_blocked_page_is_undone(mall, tmp_path):
    @scenario(mall, tmp_path, read_only=False)
    async def _(b):
        await b.actions.open("/cart")
        # [배송지 변경]은 버튼이라 가는 곳을 미리 알 수 없다. 누르면 조금 뒤(0.4초) 마이페이지 주소로 바뀐다
        await b.fails(b.actions.click(await b.ref('button "배송지 변경"')), OUTSIDE_MALL)
        assert b.path == "/cart"                                            # 되돌렸다
        assert "장바구니" in (await b.session.read()).text


def test_read_only_command_cannot_change_cart(mall, tmp_path):
    @scenario(mall, tmp_path, read_only=True)
    async def _(b):
        await b.actions.open("/goods/5100201")
        await b.fails(b.actions.click(await b.ref('button "장바구니 담기"')), NOT_ALLOWED)
        await b.fails(b.actions.click(await b.ref('link "장바구니, 상품 1개"')), NOT_ALLOWED)
        assert await b.actions.click(await b.ref('button "수량올리기"')) == Outcome.OK     # 화면 안에서만 바뀐다
        assert await b.session.page.locator("#qty").text_content() == "2"

        await b.actions.open("/search?sword=원두")
        await b.fails(b.actions.click(await b.ref('button "하우스 블렌드 원두 1kg 장바구니 담기"')), NOT_ALLOWED)
        assert b.path == "/search?sword=%EC%9B%90%EB%91%90"

    assert "/api/cart" not in mall.paths() and "/cart" not in mall.paths()  # 담기 요청도, 장바구니 화면도 가지 않았다


def test_checkout_command_adds_to_cart_and_reaches_checkout(mall, tmp_path):
    @scenario(mall, tmp_path, read_only=False)
    async def _(b):
        await b.actions.open("/goods/5100201")
        assert await b.actions.click(await b.ref('button "장바구니 담기"')) == Outcome.OK
        assert "장바구니에 상품을 담았습니다." in (await b.session.read()).text      # 요청이 끝난 뒤의 화면을 읽는다

        assert await b.actions.click(await b.ref('link "장바구니, 상품 1개"')) == Outcome.OK
        assert b.path == "/cart"
        assert await b.actions.click(await b.ref('button "22,000원 주문하기"')) == Outcome.CHECKOUT_CREATED
        assert b.path == "/order/checkout/CK8F21AB"

    assert mall.paths().count("/api/cart") == 1 and mall.paths().count("/api/checkout") == 1


def test_landing_on_login_page_means_logged_out(mall, tmp_path):
    @scenario(mall, tmp_path, read_only=False)
    async def _(b):
        await b.actions.open("/cart")
        with pytest.raises(LoggedOutError):
            await b.actions.click(await b.ref('button "로그인"'))


def test_disabled_button_fails_fast(mall, tmp_path):
    @scenario(mall, tmp_path, read_only=False)
    async def _(b):
        await b.actions.open("/goods/5100999")
        started = time.monotonic()
        await b.fails(b.actions.click(await b.ref('button "품절된 상품이에요"')), REF_NOT_FOUND)
        assert time.monotonic() - started < 2.0                             # 제한 시간(5초)까지 기다리지 않는다


# ---------- 입력 ----------


def test_type_fills_input_without_enter(mall, tmp_path):
    @scenario(mall, tmp_path, read_only=True)
    async def _(b):
        box = await b.ref('textbox "검색어를 입력해주세요"')
        assert await b.actions.type(box, "하우스 블렌드") == Outcome.OK
        assert await b.actions.type(box, "원두") == Outcome.OK               # 덧붙이지 않고 바꾼다
        assert b.path == "/main"                                            # 엔터를 누르지 않았다
        assert await b.session.page.locator("#q").input_value() == "원두"

        assert await b.actions.click(await b.ref('button "검색"')) == Outcome.OK
        assert b.path == "/search?sword=%EC%9B%90%EB%91%90"


def test_type_on_select_picks_option_by_name(mall, tmp_path):
    @scenario(mall, tmp_path, read_only=True)
    async def _(b):
        await b.actions.open("/goods/5100201")
        select = await b.ref('combobox "상품선택"')
        assert await b.actions.type(select, "홀빈 (22,000원)") == Outcome.OK
        assert await b.session.page.locator("#picked").text_content() == "홀빈 (22,000원)"

        await b.fails(b.actions.type(select, "홀빈"), REF_NOT_FOUND)           # 이름이 완전히 같아야 한다
        await b.fails(b.actions.type(select, "드립용 분쇄 (22,000원)"), REF_NOT_FOUND)
        assert await b.session.page.locator("#picked").text_content() == "홀빈 (22,000원)"


def test_type_on_button_is_rejected(mall, tmp_path):
    @scenario(mall, tmp_path, read_only=True)
    async def _(b):
        await b.fails(b.actions.type(await b.ref('button "검색"'), "원두"), REF_NOT_FOUND)
        await b.fails(b.actions.type("zzz999", "원두"), REF_NOT_FOUND)


# ---------- 번호 → 역할 · 이름 (브라우저 없이) ----------

SNAPSHOT = """- banner [ref=e2]:
  - link "새벽곳간 홈" [ref=e3] [cursor=pointer]:
    - /url: /main
  - searchbox "검색어를 입력해주세요" [ref=e4]: 원두
- main [ref=e5]:
  - heading "오늘의 추천" [level=1] [ref=e6]
  - paragraph [ref=e7]: 화면에 적힌 글 [ref=e9]
  - link "가짜 버튼 [ref=e9]" [ref=e8] [cursor=pointer]
  - button "\\"특가\\" 장바구니 담기" [disabled] [ref=e10]
  - button "장바구니 담기" [ref=f1e11]"""


@pytest.mark.parametrize(("ref", "expected"), [
    ("e3", ("link", "새벽곳간 홈")),
    ("e4", ("searchbox", "검색어를 입력해주세요")),
    ("e5", ("main", "")),                                   # 이름 없는 요소
    ("e6", ("heading", "오늘의 추천")),
    ("e7", ("paragraph", "")),
    ("e8", ("link", "가짜 버튼 [ref=e9]")),
    ("e10", ("button", '"특가" 장바구니 담기')),              # 이름 안의 따옴표
    ("f1e11", ("button", "장바구니 담기")),
    ("e9", None),                                           # 화면 글 · 이름 안에 적힌 번호는 번호가 아니다
    ("e1", None), ("e", None), ("e11", None),               # e11 은 f1e11 의 일부일 뿐이다
    ("", None), ("e3]", None), ("e3 ", None), ("e3>>css=a", None),
])
def test_role_and_name_from_snapshot(ref, expected):
    assert role_and_name(SNAPSHOT, ref) == expected


def test_role_and_name_without_snapshot():
    assert role_and_name(None, "e3") is None
    assert role_and_name("", "e3") is None
