"""실행기 화면 판정: 갈 수 있는 화면 · 조회 명령에서 막는 행동 · 답 화면 (#462, contracts/browser-tools/README.md)."""

import json
from pathlib import Path

import pytest

from app.models.browser import BrowserErrorCode
from app.models.executor import COMMAND_ADAPTER
from executor.pages import (
    OUTSIDE,
    Page,
    PageKind,
    classify,
    click_error,
    is_answer_page,
    is_mall_url,
    is_read_only,
    navigation_error,
)

MALL = "https://saebyeok-mall.example.com"
LOCAL_MALL = "http://localhost:3100"
CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "executor"
NOT_ALLOWED = BrowserErrorCode.ACTION_NOT_ALLOWED
OUTSIDE_MALL = BrowserErrorCode.OUTSIDE_MALL


def command(type_: str, payload: dict):
    base = json.loads((CONTRACTS / "command.lookup-product.json").read_text(encoding="utf-8"))
    return COMMAND_ADAPTER.validate_python(base | {"type": type_, "payload": payload})


LOOKUP = command("LOOKUP_PRODUCT", {"productId": "5100201"})
SEARCH = command("SEARCH_PRODUCTS", {"keyword": "하우스 블렌드 원두"})
LIST_ORDERS = command("LIST_ORDERS", {"orderedFrom": "2026-11-30T00:00:00+09:00"})
CHECKOUT = COMMAND_ADAPTER.validate_python(
    json.loads((CONTRACTS / "command.create-checkout.json").read_text(encoding="utf-8")))


# ---------- 갈 수 있는 화면 ----------


@pytest.mark.parametrize(("target", "page"), [
    ("/main", Page(PageKind.MAIN)),
    ("/main?ref=logo", Page(PageKind.MAIN)),
    ("/search?sword=원두", Page(PageKind.SEARCH, keyword="원두")),
    ("/search?sword=%EC%9B%90%EB%91%90&page=1", Page(PageKind.SEARCH, keyword="원두")),   # 머리말 검색창
    ("/search?sword=%EC%9B%90%EB%91%90&page=1&sorted_type=price_asc", Page(PageKind.SEARCH, keyword="원두", narrowed=True)),
    ("/search?sword=&category=유제품", Page(PageKind.SEARCH, keyword="", narrowed=True)),   # 머리말 분류 링크
    ("/search", Page(PageKind.SEARCH, keyword=None)),
    ("/search?sword=우유&sword=원두", Page(PageKind.SEARCH, keyword=None)),          # 검색어가 둘이면 무엇인지 모른다
    ("/goods/5100201", Page(PageKind.GOODS, product_id="5100201")),
    ("/goods/P-1001", Page(PageKind.GOODS, product_id="P-1001")),
    ("/cart", Page(PageKind.CART)),
    ("/order/checkout/CK8F21ABCD", Page(PageKind.CHECKOUT, checkout_id="CK8F21ABCD")),
    (f"{MALL}/goods/5100201#review", Page(PageKind.GOODS, product_id="5100201")),  # 브라우저의 전체 주소
    ("HTTPS://SAEBYEOK-MALL.EXAMPLE.COM:443/cart", Page(PageKind.CART)),           # 대소문자 · 기본 포트는 같은 사이트
])
def test_allowed_pages(target, page):
    assert classify(MALL, target) == page


@pytest.mark.parametrize("target", [
    "/", "/member/login", "/member/login?internalUrl=/cart", "/member/signup",
    "/mypage", "/mypage/order", "/mypage/address", "/mypage/payment",
    "/order/checkout/process/toss?orderNo=1", "/order/checkout/process", "/order/checkout/success?orderNo=1",
    "/order/checkout", "/order", "/connect/authorize", "/connect/session",
    "/api/connect/token", "/unknown", "",
    "/goods", "/goods/", "/goods/5100201/review", "/main/", "/cart/", "/Main", "/CART",
])
def test_other_pages_are_outside(target):
    assert classify(MALL, target) == OUTSIDE


@pytest.mark.parametrize("target", [
    "/goods/../mypage/order", "/main/../mypage", "/goods/..", "/goods/5100201%2F..%2Fmypage",
    "/%6Dypage/order", "/goods/51 00201", "/goods/5100201;x=1", "/\\evil.example.com/main", "/goods\\5100201",
    "/order/checkout/CK1/../../mypage",
])
def test_bypass_paths_are_outside(target):
    assert classify(MALL, target) == OUTSIDE


@pytest.mark.parametrize("target", [
    "https://evil.example.com/main",
    "//evil.example.com/main",                              # 주소 없는 꼴로 다른 사이트를 가리킨다
    "https://saebyeok-mall.example.com.evil.example.com/main",
    "https://saebyeok-mall.example.com@evil.example.com/main",
    "https://user:pw@saebyeok-mall.example.com/main",       # 계정 정보가 붙은 주소는 받지 않는다
    "http://saebyeok-mall.example.com/main",                # http 는 다른 사이트다
    "https://saebyeok-mall.example.com:8443/main",
    "https://saebyeok-mall.example.com:abc/main",
    "javascript:alert(1)", "data:text/html,x", "about:blank", "file:///etc/passwd", "main", "goods/5100201",
])
def test_other_sites_are_outside(target):
    assert classify(MALL, target) == OUTSIDE


def test_local_mall_with_port():
    assert classify(LOCAL_MALL, "http://localhost:3100/cart") == Page(PageKind.CART)
    assert classify(LOCAL_MALL, "http://localhost:3200/cart") == OUTSIDE       # 다른 쇼핑몰(한바구니)의 포트
    assert classify(LOCAL_MALL, "http://localhost/cart") == OUTSIDE


@pytest.mark.parametrize(("url", "same"), [
    (f"{MALL}/mypage/order", True),                         # 경로는 보지 않는다 (같은 사이트인지만)
    (f"{MALL}/_next/static/chunk.js", True),
    ("https://SAEBYEOK-MALL.example.com:443/api/connect/session", True),
    ("wss://saebyeok-mall.example.com/_next/webpack-hmr", True),    # 웹소켓은 https 와 같은 사이트로 본다
    ("ws://saebyeok-mall.example.com/ws", False),           # ws 는 http 다 → 다른 사이트
    ("https://cdn.jsdelivr.net/gh/font.css", False),        # 데모 쇼핑몰이 부르는 글꼴 CDN
    ("https://saebyeok-mall.example.com.evil.example.com/x", False),
    ("https://saebyeok-mall.example.com@evil.example.com/x", False),
    ("http://saebyeok-mall.example.com/main", False),
    ("https://saebyeok-mall.example.com:8443/main", False),
    ("https://saebyeok-mall.example.com:abc/main", False),
    ("/main", False),                                       # 요청 주소는 항상 전체 주소다
    ("data:text/html,x", False), ("blob:https://saebyeok-mall.example.com/1", False), ("", False),
])
def test_is_mall_url(url, same):
    assert is_mall_url(MALL, url) == same


def test_is_mall_url_local_ports():
    assert is_mall_url(LOCAL_MALL, "http://localhost:3100/_next/static/x.js")
    assert is_mall_url(LOCAL_MALL, "ws://localhost:3100/_next/webpack-hmr")
    assert not is_mall_url(LOCAL_MALL, "http://localhost:3200/main")
    assert not is_mall_url(LOCAL_MALL, "http://127.0.0.1:3100/main")       # 이름이 다르면 다른 사이트로 본다


# ---------- 그 화면으로 가도 되는지 ----------


@pytest.mark.parametrize(("target", "read_only", "by_click", "error"), [
    ("/main", True, False, None),
    ("/search?sword=원두", True, False, None),
    ("/goods/5100201", True, True, None),
    ("/cart", False, False, None),                          # 주문서 명령은 장바구니를 연다
    ("/cart", True, False, NOT_ALLOWED),                    # 조회 · 검색 명령은 장바구니를 열 수 없다
    ("/cart", True, True, NOT_ALLOWED),                     # 머리말 장바구니 링크로 도착해도 같다
    ("/order/checkout/CK8F21", False, True, None),          # [주문하기]를 눌러 도착 → 명령이 끝난다
    ("/order/checkout/CK8F21", False, False, OUTSIDE_MALL),  # 주문서는 open 으로 열 수 없다
    ("/order/checkout/CK8F21", True, True, NOT_ALLOWED),    # 조회 · 검색 명령은 주문서를 만들지 않는다
    ("/order/checkout/CK8F21", True, False, NOT_ALLOWED),
    ("/mypage/order", False, True, OUTSIDE_MALL),
    ("/mypage/order", True, False, OUTSIDE_MALL),
    ("/order/checkout/process/toss", False, True, OUTSIDE_MALL),    # 결제 화면
    ("https://evil.example.com/main", False, True, OUTSIDE_MALL),
])
def test_navigation_error(target, read_only, by_click, error):
    assert navigation_error(classify(MALL, target), read_only, by_click) == error


# ---------- 조회 · 검색 명령에서 막는 누르기 ----------

GOODS = Page(PageKind.GOODS, product_id="5100201")
RESULTS = Page(PageKind.SEARCH, keyword="원두")


@pytest.mark.parametrize(("current", "role", "name"), [
    (GOODS, "button", "장바구니 담기"),
    (RESULTS, "button", "[한빛로스터스] 하우스 블렌드 원두 1kg 장바구니 담기"),    # 검색 카드의 담기 버튼
    (RESULTS, "button", " 장바구니 담기 "),
    (GOODS, "button", "구매하기"),                                              # 한바구니 바로 사기
    (GOODS, "button", "장바구니"),                                              # 한바구니 담기 버튼
    (GOODS, "button", " 장바구니 "),                                            # 앞뒤 공백은 지우고 본다 (정확히 '장바구니'인지)
    (Page(PageKind.CART), "button", "49,000원 주문하기"),
    (GOODS, "link", "장바구니, 상품 2개"),                                      # 머리말 장바구니 링크
    (Page(PageKind.CART), "button", "수량올리기"),                              # 장바구니 화면에서는 무엇이든 막는다
    (Page(PageKind.CART), "button", "[새벽곳간] 무항생제 우유 1L 삭제"),
    (Page(PageKind.CART), "checkbox", "[새벽곳간] 무항생제 우유 1L 선택"),
])
def test_read_only_command_blocks_cart_and_order_clicks(current, role, name):
    assert click_error(current, role, name, read_only=True) == NOT_ALLOWED
    assert click_error(current, role, name, read_only=False) is None        # 주문서 명령은 누를 수 있다


@pytest.mark.parametrize(("current", "role", "name"), [
    (GOODS, "button", "수량올리기"),                         # 상품 화면의 수량은 화면 안에서만 바뀐다
    (GOODS, "button", "수량내리기"),
    (GOODS, "combobox", "상품선택"),                         # 옵션 고르기
    (GOODS, "button", "찜하기"),
    (RESULTS, "link", "[한빛로스터스] 하우스 블렌드 원두 1kg"),
    (RESULTS, "button", "검색"),
    (GOODS, "link", "새벽곳간 홈"),
    (GOODS, "link", "[새벽곳간] 장바구니 담기 좋은 우유"),      # 상품 이름에 같은 말이 있어도 링크는 막지 않는다
    (RESULTS, "link", "원두 주문하기 좋은 날"),
    (GOODS, "button", "구매하기 전 확인"),
    (GOODS, "button", "장바구니 보관함 안내"),                 # 이름이 정확히 '장바구니'인 버튼만 막는다
])
def test_read_only_command_allows_other_clicks(current, role, name):
    assert click_error(current, role, name, read_only=True) is None


def test_read_only_commands():
    assert is_read_only(LOOKUP) and is_read_only(SEARCH)
    assert not is_read_only(CHECKOUT) and not is_read_only(LIST_ORDERS)


# ---------- finish: 답 화면 ----------


@pytest.mark.parametrize(("target", "answer"), [
    ("/goods/5100201", True),
    (f"{MALL}/goods/5100201?tab=review", True),
    ("/goods/5100202", False),                              # 다른 상품
    ("/goods/510020", False),
    ("/search?sword=5100201", False),
    ("/main", False),
    ("/mypage/order", False),
])
def test_lookup_answer_page(target, answer):
    assert is_answer_page(LOOKUP, classify(MALL, target)) == answer


@pytest.mark.parametrize(("target", "answer"), [
    ("/search?sword=하우스 블렌드 원두", True),
    ("/search?sword=%ED%95%98%EC%9A%B0%EC%8A%A4+%EB%B8%94%EB%A0%8C%EB%93%9C+%EC%9B%90%EB%91%90&page=1", True),
    ("/search?sword= 하우스 블렌드 원두 ", True),              # 앞뒤 공백만 다르다
    ("/search?sword=하우스 블렌드", False),                   # 비슷한 검색어는 답이 아니다
    ("/search?sword=하우스블렌드원두", False),
    ("/search?sword=", False),
    ("/search", False),
    ("/search?sword=하우스 블렌드 원두&sword=우유", False),
    # 필터 · 정렬 · 2쪽 이상은 전체 결과의 일부라 답이 아니다
    ("/search?sword=하우스 블렌드 원두&category=원두/커피", False),
    ("/search?sword=하우스 블렌드 원두&delivery=DAWN&page=1", False),
    ("/search?sword=하우스 블렌드 원두&sorted_type=price_asc", False),
    ("/search?sword=하우스 블렌드 원두&page=2", False),
    ("/search?sword=하우스 블렌드 원두&page=", False),
    ("/goods/5100201", False),
    ("/main", False),
])
def test_search_answer_page(target, answer):
    assert is_answer_page(SEARCH, classify(MALL, target)) == answer


@pytest.mark.parametrize("target", ["/cart", "/order/checkout/CK8F21", "/goods/P-1001", "/main"])
def test_checkout_and_list_orders_have_no_answer_page(target):
    page = classify(MALL, target)
    assert not is_answer_page(CHECKOUT, page)
    assert not is_answer_page(LIST_ORDERS, page)
