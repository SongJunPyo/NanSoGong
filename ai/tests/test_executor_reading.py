"""화면에서 결과 읽기: 상품 조회 LOOKUP_PRODUCT · 검색 SEARCH_PRODUCTS (#462). executor/reading.py.

값 변환은 브라우저 없이, 화면 읽기는 가짜 쇼핑몰 서버(tests/fake_mall_site.py)와 실제 Chromium 으로 본다.
화면의 data-* 속성 · 탭 제목 · 카드 · 결과 없음 문구는 데모 쇼핑몰(demo-mall/src/lib/facts.js · GoodsFacts.jsx · app/layout.js ·
ProductCard.jsx · hanbaguni/Listing.jsx · 검색 화면)과 같은 모양이다.
Chromium 이 없으면 브라우저 테스트는 건너뛴다 (CI 는 ai.yml 이 Chromium 을 설치해 돌린다).
"""

import json
import logging
from datetime import UTC, datetime
from pathlib import Path

import pytest

pytest.importorskip("playwright")

from app.models.executor import COMMAND_ADAPTER  # noqa: E402
from executor import serve  # noqa: E402
from executor.reading import (  # noqa: E402
    ReadFailed,
    name_from_title,
    product_data,
    read_product,
    read_search,
    search_products,
)
from executor.running import Ending  # noqa: E402
from tests.fake_mall_site import FakeSite, open_session, run  # noqa: E402

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "executor"
NOW = datetime(2026, 12, 7, 10, 0, 4, tzinfo=UTC)


def command(name: str, product_id: str | None = None):
    raw = json.loads((CONTRACTS / name).read_text(encoding="utf-8"))
    if product_id is not None:
        raw["payload"]["productId"] = product_id
    return COMMAND_ADAPTER.validate_python(raw)


def lookup(product_id: str):
    return command("command.lookup-product.json", product_id)


def list_orders():
    """계약 폴더에 주문 내역 명령 예시가 없어 조회 예시를 주문 내역 명령으로 바꾼다."""
    raw = json.loads((CONTRACTS / "command.lookup-product.json").read_text(encoding="utf-8"))
    return COMMAND_ADAPTER.validate_python(raw | {"type": "LIST_ORDERS", "payload": {"orderedFrom": "2026-11-30T00:00:00+09:00"}})


def search(keyword: str = "원두"):
    """계약 폴더에 검색 명령 예시가 없어 조회 예시를 검색 명령으로 바꾼다."""
    raw = json.loads((CONTRACTS / "command.lookup-product.json").read_text(encoding="utf-8"))
    return COMMAND_ADAPTER.validate_python(raw | {"type": "SEARCH_PRODUCTS", "payload": {"keyword": keyword}})


def goods_block(**attrs) -> str:
    """[data-goods] 블록. 값이 None 인 속성은 넣지 않는다 (쇼핑몰과 같다)."""
    facts = {"product-id": "5100201", "seller-name": "새벽곳간", "pack-qty": "1000", "pack-unit": "g",
             "price": "22000", "shipping-fee": "3000", "free-shipping-min": "40000",
             "expected-delivery-date": "2026-12-08", "in-stock": "true"} | attrs
    written = " ".join(f'data-{k}="{v}"' for k, v in facts.items() if v is not None)
    options = ('<span data-option data-option-id="51002011" data-option-name="홀빈"></span>'
               '<span data-option data-option-id="51002012" data-option-name="에스프레소용 분쇄"></span>')
    return f"<div hidden data-goods {written}>{options}</div>"


def goods_page(block: str, title: str = "하우스 블렌드 원두 1kg - 새벽곳간") -> str:
    return f"<!doctype html><title>{title}</title><main><h1>하우스 블렌드 원두 1kg</h1>{block}</main>"


SOLD_OUT = ('<div hidden data-goods data-product-id="5100999" data-seller-name="새벽곳간" data-pack-qty="930" '
            'data-pack-unit="mL" data-price="3200" data-shipping-fee="0" data-in-stock="false">'
            '<span data-option data-option-id="51009991" data-option-name="기본"></span></div>')
# 상품 화면은 빌드 때 만들어 두고 값 블록은 화면이 뜬 뒤 그린다 (GoodsFacts.jsx). 늦게 생기는 경우
LATE = ("<script>setTimeout(() => document.querySelector('main').insertAdjacentHTML('beforeend', "
        + json.dumps(goods_block()) + "), 300)</script>")

def card(product_id: str, name: str | None = "하우스 블렌드 원두 1kg", **attrs) -> str:
    """검색 카드 article. 값이 None 인 속성은 넣지 않는다."""
    facts = {"product-id": product_id, "seller-name": "새벽곳간", "price": "22000", "shipping-fee": "3000",
             "free-shipping-min": "40000", "in-stock": "true"} | attrs
    written = " ".join(f'data-{k}="{v}"' for k, v in facts.items() if v is not None)
    label = f' aria-label="{name}"' if name is not None else ""
    return f"<article{label} {written}><h3>{name}</h3></article>"


def search_page(body: str) -> str:
    return f"<!doctype html><title>'원두' 검색결과 - 새벽곳간</title><main><h1>'원두'에 대한 검색결과</h1>{body}</main>"


# 한바구니처럼 목록 위에 같은 검색 결과에서 뽑은 광고 카드가 있다
MANY = (f"<section><h2>추천상품 광고</h2>{card('5100201')}</section>"
        f"<ul><li>{card('5100201')}</li><li>{card('5100202', '디카페인 원두 500g', **{'seller-name': '골목상회', 'shipping-fee': '0'})}</li>"
        f"<li>{card('5100999', '콜롬비아 원두 1kg', price='31000', **{'in-stock': 'false'})}</li></ul>")

# 읽기는 주소를 보지 않는다 (답 화면 판정은 executor/pages.py). 가짜 서버는 쿼리를 빼고 경로로 화면을 고르므로 경로를 나눈다
PAGES = {
    "/search-many": search_page(MANY),
    "/search-empty-saebyeok": search_page("<p>검색된 상품이 없어요</p><p>철자를 확인하거나 짧은 단어로 검색해 보세요.</p>"),
    "/search-empty-hanbaguni": search_page("<p>검색 결과가 없어요</p>"),
    "/search-blank": search_page(""),                                       # 카드도 결과 없음 문구도 없다
    "/search-price-text": search_page(card("5100201", price="22,000")),
    "/search-no-name": search_page(card("5100201", None)),
    "/goods/5100201": goods_page(goods_block()),
    "/goods/5100999": goods_page(SOLD_OUT, "락토프리 우유 930mL - 새벽곳간"),
    "/goods/5100300": goods_page(LATE),
    "/goods/5100404": "<!doctype html><title>상품을 찾을 수 없어요 - 새벽곳간</title><main><h1>페이지를 찾을 수 없어요</h1></main>",
    "/goods/5100500": goods_page(""),                                       # 값 블록이 끝내 없다
    "/goods/5100600": goods_page(goods_block(price="22,000")),
    "/goods/5100700": goods_page(goods_block(**{"seller-name": None})),
    "/goods/5100800": goods_page(goods_block(), "하우스 블렌드 원두 1kg"),    # 탭 제목에 쇼핑몰 이름이 없다
    "/goods/5100900": goods_page(goods_block() + goods_block()),
    "/goods/5101000": goods_page(goods_block(**{"expected-delivery-date": None})),   # 재고가 있는데 도착 예정일이 없다
}


@pytest.fixture(scope="module")
def mall():
    site = FakeSite(PAGES)
    yield site
    site.close()


def read_at(mall, tmp_path, path: str, cmd, timeout_ms: int = 3000):
    """그 화면을 열고 명령 종류에 맞는 읽기(read_product · read_search)로 읽는다."""
    reader = read_search if cmd.type == "SEARCH_PRODUCTS" else read_product

    async def scenario():
        session = await open_session(mall.url, tmp_path, timeout_ms=timeout_ms)
        try:
            await session.page.goto(f"{mall.url}{path}")
            return await reader(cmd, session, now=lambda: NOW)
        finally:
            await session.close()
    return run(scenario())


# ---------- 값 변환 (브라우저 없음) ----------


def test_product_data_turns_attribute_text_into_contract_values():
    facts = {"goods": "", "productId": "5100201", "sellerName": "새벽곳간", "packQty": "1000", "packUnit": "g",
             "price": "22000", "shippingFee": "0", "freeShippingMin": "40000",
             "expectedDeliveryDate": "2026-12-08", "inStock": "true"}

    data = product_data(facts, [{"option": "", "optionId": "51002011", "optionName": "홀빈"}], "원두 1kg")

    assert data == {"productId": "5100201", "name": "원두 1kg", "sellerName": "새벽곳간",
                    "options": [{"optionId": "51002011", "optionName": "홀빈"}], "packQty": 1000, "packUnit": "g",
                    "price": 22000, "shippingFee": 0, "expectedDeliveryDate": "2026-12-08", "inStock": True}


@pytest.mark.parametrize("text", ["22,000", "22000.5", "-1", "", " 1", None])
def test_product_data_leaves_non_digit_numbers_empty(text):
    assert product_data({"price": text}, [], "원두")["price"] is None


@pytest.mark.parametrize("text, expected", [("true", True), ("false", False), ("TRUE", None), ("", None), (None, None)])
def test_product_data_reads_only_true_or_false(text, expected):
    assert product_data({"inStock": text}, [], "원두")["inStock"] is expected


@pytest.mark.parametrize("title, name", [
    ("하우스 블렌드 원두 1kg - 새벽곳간", "하우스 블렌드 원두 1kg"),
    ("콜드브루 - 디카페인 1L - 한바구니", "콜드브루 - 디카페인 1L"),          # 이름 안의 " - " 는 남긴다
])
def test_name_from_title_takes_text_before_the_mall_name(title, name):
    assert name_from_title(title) == name


@pytest.mark.parametrize("title", ["하우스 블렌드 원두 1kg", " - 새벽곳간", ""])
def test_name_from_title_rejects_titles_without_name_or_mall(title):
    with pytest.raises(ReadFailed):
        name_from_title(title)


def test_search_products_keeps_the_first_card_of_each_product():
    cards = [
        {"facts": {"productId": "5100201", "sellerName": "새벽곳간", "price": "22000", "shippingFee": "3000",
                   "freeShippingMin": "40000", "inStock": "true"}, "name": " 원두 1kg "},
        {"facts": {"productId": "5100201", "sellerName": "새벽곳간", "price": "1", "shippingFee": "0", "inStock": "false"},
         "name": "광고와 같은 상품"},
    ]

    assert search_products(cards) == [{"productId": "5100201", "name": "원두 1kg", "sellerName": "새벽곳간",
                                       "price": 22000, "shippingFee": 3000, "inStock": True}]


@pytest.mark.parametrize("name", [None, "", "   "])
def test_search_products_leaves_missing_card_name_empty(name):
    assert search_products([{"facts": {"productId": "5100201"}, "name": name}])[0]["name"] is None


# ---------- 화면 읽기 (실제 Chromium) ----------


def test_reads_product_page_into_succeeded_result(mall, tmp_path):
    result = read_at(mall, tmp_path, "/goods/5100201", lookup("5100201"))

    assert result.status == "SUCCEEDED" and result.error_code is None
    assert (result.command_id, result.store_id, result.finished_at) == (lookup("5100201").command_id, 1, NOW)
    assert result.data.model_dump(by_alias=True, mode="json") == {
        "productId": "5100201", "name": "하우스 블렌드 원두 1kg", "sellerName": "새벽곳간",
        "options": [{"optionId": "51002011", "optionName": "홀빈"},
                    {"optionId": "51002012", "optionName": "에스프레소용 분쇄"}],
        "packQty": 1000, "packUnit": "g", "price": 22000, "shippingFee": 3000,
        "expectedDeliveryDate": "2026-12-08", "inStock": True,
    }


def test_sold_out_product_is_succeeded_with_no_delivery_date(mall, tmp_path):
    result = read_at(mall, tmp_path, "/goods/5100999", lookup("5100999"))

    assert result.status == "SUCCEEDED"
    assert (result.data.in_stock, result.data.expected_delivery_date, result.data.shipping_fee) == (False, None, 0)
    assert [o.option_name for o in result.data.options] == ["기본"]


def test_waits_for_the_block_drawn_after_the_page_loads(mall, tmp_path):
    result = read_at(mall, tmp_path, "/goods/5100300", lookup("5100201"))

    assert result.status == "SUCCEEDED" and result.data.price == 22000


def test_not_found_page_is_product_not_found(mall, tmp_path):
    result = read_at(mall, tmp_path, "/goods/5100404", lookup("5100404"))

    assert (result.status, result.error_code, result.data) == ("FAILED", "PRODUCT_NOT_FOUND", None)


@pytest.mark.parametrize("path, product_id", [
    ("/goods/5100500", "5100500"),      # 값 블록이 시간 안에 생기지 않음
    ("/goods/5100600", "5100201"),      # 숫자가 아닌 가격
    ("/goods/5100700", "5100201"),      # 판매자 이름 없음
    ("/goods/5100800", "5100201"),      # 탭 제목 모양이 다름
    ("/goods/5100900", "5100201"),      # 값 블록이 둘
    ("/goods/5101000", "5100201"),      # 재고가 있는데 도착 예정일 없음
    ("/goods/5100201", "5100999"),      # 명령과 다른 상품
], ids=["no-block", "price-text", "no-seller", "title", "two-blocks", "no-delivery-date", "other-product"])
def test_unreadable_page_is_lookup_error_without_screen_values_in_log(mall, tmp_path, caplog, path, product_id):
    with caplog.at_level(logging.WARNING, logger="executor.reading"):
        result = read_at(mall, tmp_path, path, lookup(product_id), timeout_ms=1000)

    assert (result.status, result.error_code, result.data) == ("FAILED", "LOOKUP_ERROR", None)
    assert "LOOKUP_ERROR" in caplog.text
    assert "새벽곳간" not in caplog.text and "22,000" not in caplog.text     # 판매자 이름 · 화면 값은 남기지 않는다


def test_reads_search_cards_once_each_with_sold_out_ones(mall, tmp_path):
    result = read_at(mall, tmp_path, "/search-many", search("원두"))

    assert (result.status, result.error_code, result.type) == ("SUCCEEDED", None, "SEARCH_PRODUCTS")
    assert result.data.model_dump(by_alias=True, mode="json") == {"keyword": "원두", "products": [
        {"productId": "5100201", "name": "하우스 블렌드 원두 1kg", "sellerName": "새벽곳간",
         "price": 22000, "shippingFee": 3000, "inStock": True},
        {"productId": "5100202", "name": "디카페인 원두 500g", "sellerName": "골목상회",
         "price": 22000, "shippingFee": 0, "inStock": True},
        {"productId": "5100999", "name": "콜롬비아 원두 1kg", "sellerName": "새벽곳간",
         "price": 31000, "shippingFee": 3000, "inStock": False},
    ]}


@pytest.mark.parametrize("path", ["/search-empty-saebyeok", "/search-empty-hanbaguni"])
def test_no_results_message_is_succeeded_with_no_products(mall, tmp_path, path):
    result = read_at(mall, tmp_path, path, search("없는상품"))

    assert result.status == "SUCCEEDED"
    assert (result.data.keyword, result.data.products) == ("없는상품", [])


@pytest.mark.parametrize("path", ["/search-blank", "/search-price-text", "/search-no-name"],
                         ids=["no-cards-no-message", "price-text", "no-name"])
def test_unreadable_search_page_is_lookup_error(mall, tmp_path, caplog, path):
    with caplog.at_level(logging.WARNING, logger="executor.reading"):
        result = read_at(mall, tmp_path, path, search(), timeout_ms=1000)

    assert (result.status, result.error_code, result.data) == ("FAILED", "LOOKUP_ERROR", None)
    assert "LOOKUP_ERROR" in caplog.text and "새벽곳간" not in caplog.text


# ---------- 명령 종류별로 나누기 (executor/serve.py read_result) ----------


@pytest.mark.parametrize("path, cmd", [("/goods/5100201", lookup("5100201")), ("/search-many", search())],
                         ids=["lookup", "search"])
def test_serve_reads_lookup_and_search_that_ended_on_the_answer_page(mall, tmp_path, path, cmd):
    async def scenario():
        session = await open_session(mall.url, tmp_path)
        try:
            await session.page.goto(f"{mall.url}{path}")
            return await serve.read_result(cmd, session, Ending.ANSWER)
        finally:
            await session.close()

    result = run(scenario())
    assert (result.status, result.type) == ("SUCCEEDED", cmd.type)


@pytest.mark.parametrize("cmd, ending", [
    (list_orders(), None),                                                  # 주문 내역은 아직 읽지 못한다
    (lookup("5100201"), Ending.ABORTED),                                    # 답 화면 · 주문서 화면에서 끝나지 않은 명령은 읽지 않는다
    (search(), Ending.ABORTED),
    (command("command.create-checkout.json"), Ending.ABORTED),
])
def test_serve_reports_lookup_error_for_commands_it_cannot_read_yet(cmd, ending):
    result = run(serve.read_result(cmd, None, ending))

    assert (result.command_id, result.type) == (cmd.command_id, cmd.type)
    assert (result.status, result.error_code, result.data) == ("FAILED", "LOOKUP_ERROR", None)
