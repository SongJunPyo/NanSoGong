"""쇼핑몰 화면 판정 (#462). contracts/browser-tools/README.md 의 "갈 수 있는 화면" · "조회 · 검색 명령에서 막는 행동" · "명령 끝내기".

값만 받아 판정한다 (브라우저 없이 테스트한다). 실제 화면 이동을 막고 되돌리는 것은 브라우저 세션 쪽에서 한다.
- classify: 주소가 어느 화면인지. 목록에 있는 화면만 통과시키고 나머지는 모두 갈 수 없는 화면이다
- navigation_error: 그 화면으로 가도 되는지 (open 으로 열 때 · click 뒤 도착했을 때)
- click_error: 그 요소를 눌러도 되는지 (조회 · 검색 명령에서 장바구니 · 주문을 바꾸는 버튼)
- is_answer_page: finish 를 받았을 때 지금 화면이 그 명령의 답인지

화면 · 버튼 이름은 데모 쇼핑몰(demo-mall/) 기준이다. 쇼핑몰 화면 문구가 바뀌면 여기도 고친다.

🚨 가정
- 경로는 적힌 그대로 비교한다. 인코딩된 글자(%2F 등) · '..' · 끝의 '/' 가 있으면 갈 수 없는 화면으로 본다 (우회 경로를 풀어 읽지 않는다)
- 상품 번호 · 주문서 번호는 영문 · 숫자 · '-' · '_' 만 받는다
- 검색어는 앞뒤 공백만 빼고 완전히 같아야 답 화면이다 (비슷한 검색어의 결과를 답으로 받지 않는다)
- 검색 답 화면은 거르지 않은 첫 쪽이다. 쿼리에 sword 와 page=1(머리말 검색창이 붙인다) 밖의 칸(분류 · 배송 · 정렬 · 판매자 등)이
  있거나 2쪽 이상이면 일부 결과라서 답이 아니다 (필터 결과 0건을 "검색 결과 없음"으로 보고하지 않게)
"""

import re
from dataclasses import dataclass
from enum import StrEnum
from urllib.parse import parse_qs, urlsplit

from app.models.browser import BrowserErrorCode
from app.models.executor import ExecutorCommand, LookupProductCommand, SearchProductsCommand

_ID = re.compile(r"[0-9A-Za-z_-]+")
_DEFAULT_PORTS = {"http": 80, "https": 443}
# /order/checkout/{이 이름} 은 주문서가 아니다: 결제 화면(process/…) · 주문 완료(success)
_NOT_CHECKOUT_IDS = frozenset({"process", "success"})


class PageKind(StrEnum):
    MAIN = "MAIN"                   # /main
    SEARCH = "SEARCH"               # /search?sword=…
    GOODS = "GOODS"                 # /goods/{상품번호}
    CART = "CART"                   # /cart
    CHECKOUT = "CHECKOUT"           # /order/checkout/{주문서번호}. click 으로 도착하면 명령이 끝난다
    OUTSIDE = "OUTSIDE"             # 갈 수 없는 화면: 로그인 · 마이페이지 · 결제 · 연결 · 모르는 경로 · 다른 사이트


@dataclass(frozen=True)
class Page:
    kind: PageKind
    product_id: str | None = None   # GOODS
    checkout_id: str | None = None  # CHECKOUT
    keyword: str | None = None      # SEARCH. sword 가 없거나 여러 개면 None
    narrowed: bool = False          # SEARCH. 필터 · 정렬 · 2쪽 이상처럼 전체 결과의 일부만 보이는 화면


OUTSIDE = Page(PageKind.OUTSIDE)


def classify(mall_url: str, target: str) -> Page:
    """target 이 그 쇼핑몰의 어느 화면인지. target 은 '/' 로 시작하는 경로이거나 브라우저의 전체 주소다."""
    try:
        parts = urlsplit(target)
        if not (target.startswith("/") and not target.startswith("//")):
            origin = _origin(parts)
            if origin is None or origin != _origin(urlsplit(mall_url)):
                return OUTSIDE
    except ValueError:                              # 읽을 수 없는 주소 (틀린 포트 등)
        return OUTSIDE

    segments = parts.path.split("/")[1:]            # '/goods/1' → ['goods', '1']
    if segments == ["main"]:
        return Page(PageKind.MAIN)
    if segments == ["search"]:
        query = parse_qs(parts.query, keep_blank_values=True)
        swords = query.get("sword", [])
        narrowed = bool(set(query) - {"sword", "page"}) or query.get("page", ["1"]) != ["1"]
        return Page(PageKind.SEARCH, keyword=swords[0] if len(swords) == 1 else None, narrowed=narrowed)
    if segments == ["cart"]:
        return Page(PageKind.CART)
    if len(segments) == 2 and segments[0] == "goods" and _ID.fullmatch(segments[1]):
        return Page(PageKind.GOODS, product_id=segments[1])
    if (len(segments) == 3 and segments[:2] == ["order", "checkout"]
            and _ID.fullmatch(segments[2]) and segments[2] not in _NOT_CHECKOUT_IDS):
        return Page(PageKind.CHECKOUT, checkout_id=segments[2])
    return OUTSIDE


def _origin(parts) -> tuple[str, str, int] | None:
    """(scheme, host, port). http(s) 가 아니거나 host 가 없거나 계정 정보(user@)가 붙은 주소는 None."""
    if parts.scheme not in _DEFAULT_PORTS or not parts.hostname or parts.username or parts.password:
        return None
    return parts.scheme, parts.hostname.lower(), parts.port or _DEFAULT_PORTS[parts.scheme]


def is_mall_url(mall_url: str, url: str) -> bool:
    """url 이 그 쇼핑몰과 같은 사이트(주소 방식 · 호스트 · 포트)인지. 브라우저가 보내는 요청을 걸러낼 때 쓴다.

    웹소켓(ws · wss)은 http · https 로 본다. 경로는 보지 않는다 (화면 규칙은 classify 가 본다).
    """
    scheme, sep, rest = url.partition("://")
    if sep and scheme.lower() in ("ws", "wss"):
        url = ("http" if scheme.lower() == "ws" else "https") + sep + rest
    try:
        origin = _origin(urlsplit(url))
        return origin is not None and origin == _origin(urlsplit(mall_url))
    except ValueError:
        return False


def is_read_only(command: ExecutorCommand) -> bool:
    """승인 전의 조회 · 검색 명령. 쇼핑몰 상태(장바구니 · 주문)를 바꾸지 않는다."""
    return isinstance(command, (LookupProductCommand, SearchProductsCommand))


def navigation_error(page: Page, read_only: bool, by_click: bool) -> BrowserErrorCode | None:
    """그 화면으로 가도 되면 None. by_click = 누른 뒤 도착한 화면 (False 면 open 으로 여는 화면)."""
    if page.kind == PageKind.OUTSIDE:
        return BrowserErrorCode.OUTSIDE_MALL
    if page.kind == PageKind.CHECKOUT:
        if read_only:
            return BrowserErrorCode.ACTION_NOT_ALLOWED      # 조회 · 검색 명령은 주문서를 만들지 않는다
        return None if by_click else BrowserErrorCode.OUTSIDE_MALL   # 주문서는 [주문하기]를 눌러서만 도착한다
    if page.kind == PageKind.CART and read_only:
        return BrowserErrorCode.ACTION_NOT_ALLOWED
    return None


def click_error(current: Page, role: str, name: str, read_only: bool) -> BrowserErrorCode | None:
    """그 요소를 눌러도 되면 None. role · name 은 화면 글(접근성 트리)의 역할 · 이름이다.

    조회 · 검색 명령에서만 막는다. 상품 화면의 수량 조절처럼 화면 안에서만 바뀌는 행동은 막지 않는다.
    """
    if not read_only:
        return None
    name = name.strip()
    blocked = (
        current.kind == PageKind.CART                                   # 장바구니 화면에서는 무엇을 눌러도 장바구니가 바뀔 수 있다
        or (role == "button" and name.endswith("장바구니 담기"))          # 상품 상세 · 담기 창 · 검색 카드("○○ 장바구니 담기")
        or (role == "button" and name == "장바구니")                     # 한바구니 상품 화면의 담기 버튼 (HanBuyPanel)
        or (role == "button" and name == "구매하기")                     # 한바구니 바로 사기
        or (role == "button" and name.endswith("주문하기"))              # "49,000원 주문하기"
        or (role == "link" and name.startswith("장바구니"))              # 머리말 "장바구니, 상품 2개"
    )
    return BrowserErrorCode.ACTION_NOT_ALLOWED if blocked else None


def is_answer_page(command: ExecutorCommand, current: Page) -> bool:
    """finish 를 받았을 때 지금 화면이 그 명령의 답인지. 주문서 · 주문 내역 명령에는 답 화면이 없다."""
    if isinstance(command, LookupProductCommand):
        return current.kind == PageKind.GOODS and current.product_id == command.payload.product_id
    if isinstance(command, SearchProductsCommand):
        return (current.kind == PageKind.SEARCH and current.keyword is not None and not current.narrowed
                and current.keyword.strip() == command.payload.keyword.strip())
    return False
