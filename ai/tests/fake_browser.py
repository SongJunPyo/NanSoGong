"""가짜 브라우저 도구 (#461 테스트용). 실행기(#462) · 쇼핑몰 · 네트워크 없이 조작 루프를 돌린다.

메모리 속 데모 쇼핑몰(새벽곳간) 한 곳을 contracts/browser-tools/README.md 대로 흉내 낸다.
- 화면 문구는 demo-mall 과 같다 ("새벽곳간 홈", "검색어를 입력해주세요", "장바구니 담기", "…원 주문하기")
- 일부러 이름 · 주소를 **가리지 않은** 글을 준다. 루프가 직접 가리는지 보기 위해서다 (실행기가 놓친 경우)
- 갈 수 없는 화면 · 없는 ref · 상한 · 끝난 명령은 계약의 오류로 답한다. fail 에 넣은 코드를 차례로 먼저 던진다
  (행동 전에 실패). fail_after 에 넣은 코드는 행동을 한 뒤에 던진다 (누르기는 반영됐는데 화면을 못 읽은 경우)
- 조회 · 검색 명령(answer_page 가 있음)에서는 장바구니 화면 · 담기 · 주문 · 장바구니 수량 · 삭제를 ACTION_NOT_ALLOWED 로 막는다
"""

from collections.abc import Callable
from dataclasses import dataclass
from urllib.parse import parse_qs, quote, urlsplit

import httpx

from app.clients.browser import BrowserToolError
from app.models.browser import FINISHING_CODES, BrowserAction, BrowserErrorCode, BrowserRequest, BrowserResponse

BASE_URL = "https://saebyeok-mall.example.com"
COMMAND_ID = "7b1e4c2a-9d3f-4e8b-a6c1-2f5d8e9a0b14"
ACCOUNT_NAME = "한빛카페"                                   # 데모 쇼핑몰 시연 계정
ADDRESS = "서울특별시 성동구 가상로 12 1층 한빛카페"
PHONE = "010-0000-1234"
STATUS = {
    BrowserErrorCode.INVALID_ACTION: 400, BrowserErrorCode.NOT_ANSWER_PAGE: 400,
    BrowserErrorCode.INVALID_COMMAND_TOKEN: 401, BrowserErrorCode.OUTSIDE_MALL: 403, BrowserErrorCode.ACTION_NOT_ALLOWED: 403,
    BrowserErrorCode.REF_NOT_FOUND: 404, BrowserErrorCode.STEP_LIMIT: 409,
    BrowserErrorCode.COMMAND_FINISHED: 409, BrowserErrorCode.PAGE_ERROR: 502,
}


@dataclass(frozen=True)
class Product:
    product_id: str
    name: str
    price: int
    options: tuple[str, ...] = ()


PRODUCTS = {
    p.product_id: p
    for p in (
        Product("5100101", "서울우유 1L", 2650),
        Product("5100201", "하우스 블렌드 원두 1kg", 25000, ("홀빈", "에스프레소용 분쇄", "드립용 분쇄")),
        Product("5100202", "에티오피아 예가체프 원두 200g", 12800, ("홀빈", "드립용 분쇄")),
    )
}


def error(code: BrowserErrorCode) -> BrowserToolError:
    return BrowserToolError(STATUS[code], code, code in FINISHING_CODES)


class FakeBrowser:
    def __init__(
        self,
        max_steps: int = 60,
        fail: list[BrowserErrorCode | None] | None = None,
        answer_page: Callable[[str], bool] | None = None,
        fail_after: list[BrowserErrorCode | None] | None = None,
        leak_checkout_page: bool = False,
    ):
        """answer_page: 조회 · 검색 명령이면 finish 를 받아 줄 화면인지 (None 이면 주문서 명령: finish 를 받지 않는다).
        leak_checkout_page: [주문하기] 때 명령을 끝내지 않고 주문서 화면 글을 준다 (실행기 규칙 위반 흉내)."""
        self.max_steps = max_steps
        self.fail = list(fail or [])
        self.fail_after = list(fail_after or [])
        self.answer_page = answer_page
        self.leak_checkout_page = leak_checkout_page
        self.path = "/main"                                 # 실행기가 로그인한 뒤의 첫 화면
        self.steps = 0
        self.finished = False
        self.search_input = ""
        self.option: str | None = None
        self.qty = 1
        self.notice: str | None = None
        self.cart: list[tuple[str, str | None, int]] = []
        self.checkout: list[tuple[str, str | None, int]] | None = None
        self.received: list[BrowserRequest] = []
        self.aborted = False                                # 그만두기(abort)로 끝났는지

    # ---------- 계약 ----------

    def send(self, request: BrowserRequest) -> BrowserResponse:
        self.received.append(request)
        if self.finished:
            raise error(BrowserErrorCode.COMMAND_FINISHED)
        if request.action == BrowserAction.ABORT:          # 그만두기: 바로 끝낸다 (상한 · fail 목록에 세지 않는다)
            self.finished = self.aborted = True
            return self._response()
        self.steps += 1
        if self.steps > self.max_steps:
            self.finished = True
            raise error(BrowserErrorCode.STEP_LIMIT)
        if self.fail:
            code = self.fail.pop(0)
            if code is not None:
                if code in FINISHING_CODES:
                    self.finished = True
                raise error(code)
        self.notice = None
        if request.action == BrowserAction.OPEN:
            self._go(request.path)
        elif request.action == BrowserAction.CLICK:
            self._refs().get(request.ref, self._missing)()
        elif request.action == BrowserAction.TYPE:
            if request.ref != "e2":
                raise error(BrowserErrorCode.REF_NOT_FOUND)
            self.search_input = request.text
        elif request.action == BrowserAction.FINISH:
            if self.answer_page is None:
                raise error(BrowserErrorCode.INVALID_ACTION)
            if not self.answer_page(self.path):
                raise error(BrowserErrorCode.NOT_ANSWER_PAGE)
            self.finished = True
        if self.fail_after:
            code = self.fail_after.pop(0)
            if code is not None:
                raise error(code)
        return self._response()

    # ---------- 화면 ----------

    def _go(self, path: str) -> None:
        parts = urlsplit(path)
        known = parts.path in ("/main", "/search", "/cart") or parts.path.startswith("/goods/")
        if not known:                                       # 마이페이지 · 로그인 · 주문서 · 결제 · 모르는 화면
            raise error(BrowserErrorCode.OUTSIDE_MALL)
        if self.answer_page is not None and parts.path == "/cart":   # 조회 · 검색 명령은 장바구니를 열 수 없다
            raise error(BrowserErrorCode.ACTION_NOT_ALLOWED)
        if parts.path != self.path.split("?")[0] or parts.path.startswith("/goods/"):
            self.option, self.qty = None, 1
        self.path = path

    def _changes(self, action: Callable[[], None]) -> Callable[[], None]:
        """장바구니 · 주문을 바꾸는 누르기. 조회 · 검색 명령이면 실행기가 거절한다 (계약 README 조회 · 검색 명령에서 막는 행동)."""

        def run() -> None:
            if self.answer_page is not None:
                raise error(BrowserErrorCode.ACTION_NOT_ALLOWED)
            action()

        return run

    def _missing(self) -> None:
        raise error(BrowserErrorCode.REF_NOT_FOUND)

    def _product(self) -> Product | None:
        return PRODUCTS.get(self.path.removeprefix("/goods/")) if self.path.startswith("/goods/") else None

    def _refs(self) -> dict[str, Callable[[], None]]:
        refs: dict[str, Callable[[], None]] = {
            "e1": lambda: self._go("/main"),
            "e3": lambda: self._go(f"/search?sword={quote(self.search_input)}"),
            "e4": lambda: self._go("/mypage/order"),          # 머리말 이름 링크: 마이페이지라 막힌다
            "e5": lambda: self._go("/cart"),
        }
        if self.path.startswith("/search"):
            for p in self._found():
                refs[f"p{p.product_id}"] = lambda p=p: self._go(f"/goods/{p.product_id}")
        product = self._product()
        if product:
            for i, option in enumerate(product.options, start=1):
                refs[f"o{i}"] = lambda option=option: setattr(self, "option", option)
            refs["q1"] = lambda: setattr(self, "qty", max(1, self.qty - 1))
            refs["q2"] = lambda: setattr(self, "qty", self.qty + 1)
            refs["c1"] = self._changes(self._add_to_cart)
        if self.path == "/cart" and self.cart:
            for i in range(len(self.cart)):
                refs[f"l{i}d"] = self._changes(lambda i=i: self._change_line(i, -1))
                refs[f"l{i}u"] = self._changes(lambda i=i: self._change_line(i, +1))
                refs[f"l{i}x"] = self._changes(lambda i=i: self._change_line(i, None))
            refs["e40"] = self._changes(self._order)
        return refs

    def _found(self) -> list[Product]:
        keyword = parse_qs(urlsplit(self.path).query).get("sword", [""])[0]
        words = keyword.split()
        return [p for p in PRODUCTS.values() if words and all(w in p.name for w in words)]

    def _add_to_cart(self) -> None:
        product = self._product()
        if product.options and self.option is None:
            self.notice = "옵션을 선택해주세요"
            return
        # 데모 쇼핑몰처럼 같은 상품 · 옵션은 한 줄로 합쳐 수량을 더한다 (demo-mall store.js addToCart)
        for i, (pid, option, qty) in enumerate(self.cart):
            if (pid, option) == (product.product_id, self.option):
                self.cart[i] = (pid, option, qty + self.qty)
                self.notice = "장바구니에 담았어요 (이미 담긴 상품이라 수량을 더했어요)"
                return
        self.cart.append((product.product_id, self.option, self.qty))
        self.notice = "장바구니에 담았어요"

    def _change_line(self, index: int, delta: int | None) -> None:
        """장바구니 줄 수량 바꾸기 (delta=None 이면 삭제). 수량은 1 아래로 내려가지 않는다."""
        pid, option, qty = self.cart[index]
        if delta is None:
            del self.cart[index]
        else:
            self.cart[index] = (pid, option, max(1, qty + delta))

    def _order(self) -> None:
        self.checkout = list(self.cart)
        self.path = "/order/checkout/CK-8F21"
        if not self.leak_checkout_page:
            self.finished = True                            # 실행기가 주문서 도착을 알아채고 명령을 끝낸다

    def _total(self) -> int:
        return sum(PRODUCTS[pid].price * qty for pid, _, qty in self.cart)

    def _text(self) -> tuple[str, str]:
        typed = f": {self.search_input}" if self.search_input else ""
        lines = [
            "- banner:",
            '  - link "새벽곳간 홈" [ref=e1]',
            f'  - searchbox "검색어를 입력해주세요"{typed} [ref=e2]',
            '  - button "검색" [ref=e3]',
            '  - navigation "내 메뉴":',
            f'    - link "{ACCOUNT_NAME}님" [ref=e4]',
            f'    - link "장바구니 {len(self.cart)}" [ref=e5]',
            "- main:",
        ]
        product = self._product()
        if self.path.startswith("/order/checkout/"):
            title = "주문서"
            lines += ['  - heading "주문서" [level=1]', f'  - text "보내는 분 {ACCOUNT_NAME}"', f'  - text "휴대폰 {PHONE}"',
                      f'  - text "{ADDRESS}"']
        elif self.path.startswith("/search"):
            keyword = parse_qs(urlsplit(self.path).query).get("sword", [""])[0]
            title = f"{keyword} 검색"
            lines.append(f"  - heading \"'{keyword}' 검색 결과\" [level=1]")
            found = self._found()
            lines += [f'  - link "{p.name}" [ref=p{p.product_id}]\n  - text "{p.price:,}원"' for p in found]
            if not found:
                lines.append('  - text "검색 결과가 없어요"')
        elif self.path.startswith("/goods/"):
            title = product.name if product else "상품 없음"
            if product is None:
                lines.append('  - heading "상품을 찾을 수 없어요" [level=1]')
            else:
                lines += [f'  - heading "{product.name}" [level=1]', f'  - text "{product.price:,}원"']
                lines += [f'  - button "{o}"{" [pressed]" if o == self.option else ""} [ref=o{i}]'
                          for i, o in enumerate(product.options, start=1)]
                lines += ['  - group "수량":', '    - button "수량내리기" [ref=q1]', f'    - text "{self.qty}"',
                          '    - button "수량올리기" [ref=q2]', '  - button "장바구니 담기" [ref=c1]']
        elif self.path == "/cart":
            title = "장바구니"
            lines.append('  - heading "장바구니" [level=1]')
            for i, (pid, option, qty) in enumerate(self.cart):
                product = PRODUCTS[pid]
                name = product.name + (f" · {option}" if option else "")
                lines += [f'  - text "{name}"', f'  - group "{product.name} 수량":',
                          f'    - button "수량내리기" [ref=l{i}d]', f'    - text "{qty}"', f'    - button "수량올리기" [ref=l{i}u]',
                          f'  - text "{product.price * qty:,}원"', f'  - button "{product.name} 삭제" [ref=l{i}x]']
            lines += ['  - heading "배송지" [level=3]', f'  - text "{ADDRESS}"', '  - button "배송지 변경" [ref=e30]']
            if self.cart:
                lines += ['  - complementary "결제 정보":', f'    - button "{self._total():,}원 주문하기" [ref=e40]']
        else:
            title = "새벽곳간"
            lines.append('  - heading "오늘의 추천" [level=2]')
        if self.notice:
            lines.append(f'  - alert "{self.notice}"')
        return f"{title} - 새벽곳간", "\n".join(lines)

    def _response(self) -> BrowserResponse:
        steps = {"used": self.steps, "limit": self.max_steps, "secondsLeft": 100}
        if self.finished:
            return BrowserResponse.model_validate({"commandId": COMMAND_ID, "page": None, "steps": steps, "finished": True})
        title, text = self._text()
        page = {"url": BASE_URL + self.path, "title": title, "text": text}
        return BrowserResponse.model_validate({"commandId": COMMAND_ID, "page": page, "steps": steps, "finished": False})


def executor_transport(browser: FakeBrowser, token: str) -> httpx.MockTransport:
    """가짜 브라우저를 실행기 HTTP API(POST /commands/{id}/browser) 뒤에 둔다. 토큰이 다르면 401.

    app/clients/browser.BrowserToolClient 에 transport 로 넣으면 요청 · 응답이 계약 JSON 그대로 오간다.
    """

    def handle(request: httpx.Request) -> httpx.Response:
        if request.url.path != f"/commands/{COMMAND_ID}/browser":
            return httpx.Response(404, json={"error": "모르는 주소"})
        if request.headers.get("X-Command-Token") != token:
            code = BrowserErrorCode.INVALID_COMMAND_TOKEN
            return httpx.Response(STATUS[code], json={"code": code.value, "message": "토큰이 맞지 않습니다", "finished": False})
        try:
            response = browser.send(BrowserRequest.model_validate_json(request.content))
        except BrowserToolError as exc:
            body = {"code": exc.code.value, "message": f"가짜 실행기 {exc.code.value}", "finished": exc.finished}
            return httpx.Response(exc.status, json=body)
        return httpx.Response(200, json=response.model_dump(mode="json"))

    return httpx.MockTransport(handle)
