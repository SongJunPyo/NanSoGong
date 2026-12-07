"""화면에서 결과 읽기: 주문서 CREATE_CHECKOUT → 승인 범위 대조 (#462). executor/reading.py read_checkout.

대조 규칙 자체는 test_executor_scope_check.py 가 본다. 여기는 화면에서 값을 읽어 대조에 넘기고 결과를 만드는 흐름을 본다.
가짜 쇼핑몰 서버(tests/fake_mall_site.py)와 실제 Chromium 을 쓴다. Chromium 이 없으면 건너뛴다 (CI 는 ai.yml 이 설치한다).
주문서 · 상품 화면의 data-* 속성은 데모 쇼핑몰(demo-mall/src/lib/facts.js · CheckoutView.jsx · GoodsFacts.jsx)과 같은 모양이다.
"""

import json
import logging
from datetime import UTC, datetime
from pathlib import Path

import pytest

pytest.importorskip("playwright")

from app.models.executor import COMMAND_ADAPTER  # noqa: E402
from executor import serve  # noqa: E402
from executor.reading import checkout_data, read_checkout  # noqa: E402
from executor.running import Ending  # noqa: E402
from tests.fake_mall_site import FakeSite, open_session, run  # noqa: E402

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "executor"
NOW = datetime(2026, 12, 7, 10, 0, 30, tzinfo=UTC)

BEANS = {"productId": "5100201", "optionId": "51002011", "optionName": "홀빈", "qty": 2,
         "sellerName": "새벽곳간", "deliverBy": "2026-12-09"}
MILK = {"productId": "5100999", "optionId": "51009991", "optionName": "기본", "qty": 1,
        "sellerName": "하늘목장", "deliverBy": "2026-12-09"}


def create_checkout(*items: dict, max_total: int = 60000):
    raw = json.loads((CONTRACTS / "command.create-checkout.json").read_text(encoding="utf-8"))
    items = [item | {"approvalId": 300 + i} for i, item in enumerate(items, 1)]
    raw["payload"] = raw["payload"] | {"items": items, "maxTotalAmount": max_total}
    return COMMAND_ADAPTER.validate_python(raw)


def line(item: dict, **changed) -> dict:
    """주문서 한 줄의 data-* 값 (승인한 품목 그대로, changed 만 바꾼다). 값이 None 이면 속성을 넣지 않는다."""
    return {"product-id": item["productId"], "option-id": item["optionId"], "option-name": item["optionName"],
            "qty": str(item["qty"]), "seller-name": item["sellerName"], "expected-delivery-date": "2026-12-08"} | changed


def _attrs(values: dict) -> str:
    return " ".join(f'data-{k}="{v}"' for k, v in values.items() if v is not None)


def checkout_block(checkout_id: str, lines: list[dict], total: str = "50000", fee: str = "3000") -> str:
    head = _attrs({"checkout-id": checkout_id, "checkout-expires-at": "2026-12-07T10:30:30.000Z",
                   "shipping-fee": fee, "total-amount": total})
    return f"<div hidden data-checkout {head}>{''.join(f'<span data-checkout-line {_attrs(v)}></span>' for v in lines)}</div>"


def checkout_page(block: str) -> str:
    # 실제 화면의 받는 분 · 배송지 글은 읽지 않는다
    return f"<!doctype html><title>주문서 - 새벽곳간</title><main><h1>주문서</h1><p>받는 분 한빛카페</p>{block}</main>"


def goods_page(product_id: str, in_stock: str) -> str:
    block = (f'<div hidden data-goods data-product-id="{product_id}" data-seller-name="하늘목장" data-pack-qty="930" '
             f'data-pack-unit="mL" data-price="3490" data-shipping-fee="0" data-in-stock="{in_stock}">'
             f'<span data-option data-option-id="{product_id}1" data-option-name="기본"></span></div>')
    return f"<!doctype html><title>상품 - 새벽곳간</title><main>{block}</main>"


# 주문서 화면은 브라우저 저장소를 읽은 뒤 그린다 (CheckoutView.jsx). 늦게 생기는 경우
LATE = ("<script>setTimeout(() => document.querySelector('main').insertAdjacentHTML('beforeend', "
        + json.dumps(checkout_block("CKLATE", [line(BEANS), line(MILK)])) + "), 300)</script>")

PAGES = {
    "/order/checkout/CKBOTH": checkout_page(checkout_block("CKBOTH", [line(BEANS), line(MILK)])),
    "/order/checkout/CKBEANS": checkout_page(checkout_block("CKBEANS", [line(BEANS)], total="47000")),
    "/order/checkout/CKLATE": checkout_page(LATE),
    "/order/checkout/CKQTY": checkout_page(checkout_block("CKQTY", [line(BEANS, qty="3"), line(MILK)])),
    "/order/checkout/CKSELLER": checkout_page(checkout_block("CKSELLER", [line(BEANS, **{"seller-name": "골목상회"}), line(MILK)])),
    "/order/checkout/CKLATEDAY": checkout_page(checkout_block("CKLATEDAY", [line(BEANS, **{"expected-delivery-date": None}), line(MILK)])),
    "/order/checkout/CKTOTAL": checkout_page(checkout_block("CKTOTAL", [line(BEANS), line(MILK)], total="60001")),
    "/order/checkout/CKMONEY": checkout_page(checkout_block("CKMONEY", [line(BEANS), line(MILK)], total="5만원")),
    "/order/checkout/CKOTHER": checkout_page(checkout_block("CKBOTH", [line(BEANS), line(MILK)])),   # 주소와 다른 번호
    "/order/checkout/CKNONE": checkout_page(""),
    "/goods/5100999": goods_page("5100999", "false"),           # 품절
    "/goods/5100202": goods_page("5100202", "true"),            # 재고 있음
}


@pytest.fixture(scope="module")
def mall():
    site = FakeSite(PAGES)
    yield site
    site.close()


def read_at(mall, tmp_path, checkout_id: str, cmd, timeout_ms: int = 3000):
    """그 주문서 화면을 열고 read_checkout 으로 읽는다."""
    async def scenario():
        session = await open_session(mall.url, tmp_path, timeout_ms=timeout_ms)
        try:
            await session.page.goto(f"{mall.url}/order/checkout/{checkout_id}")
            return await read_checkout(cmd, session, now=lambda: NOW)
        finally:
            await session.close()
    return run(scenario())


def items_of(result) -> list[tuple]:
    return [(i.product_id, i.status.value, i.reason) for i in result.data.items]


# ---------- 값 변환 (브라우저 없음) ----------


def test_checkout_data_builds_the_link_from_the_mall_url_and_leaves_unreadable_values_empty():
    facts = {"checkout": "", "checkoutId": "CK8F21AB", "checkoutExpiresAt": "2026-12-07T10:30:30.000Z",
             "shippingFee": "3000", "totalAmount": "5만원"}
    lines = [{"checkoutLine": "", "productId": "5100201", "optionId": "51002011", "optionName": "홀빈", "qty": "2",
              "sellerName": "새벽곳간"}]

    data = checkout_data(facts, lines, "https://saebyeok.example.com")

    assert data["checkoutUrl"] == "https://saebyeok.example.com/order/checkout/CK8F21AB"
    assert (data["totalAmount"], data["shippingFee"]) == (None, 3000)
    assert data["lines"] == [{"productId": "5100201", "optionId": "51002011", "qty": 2, "sellerName": "새벽곳간",
                              "expectedDeliveryDate": None}]


# ---------- 화면 읽기 → 대조 (실제 Chromium) ----------


def test_checkout_within_scope_is_succeeded_with_its_link(mall, tmp_path):
    cmd = create_checkout(BEANS, MILK)

    result = read_at(mall, tmp_path, "CKBOTH", cmd)

    assert (result.status, result.error_code, result.finished_at) == ("SUCCEEDED", None, NOW)
    assert result.data.model_dump(by_alias=True, mode="json") == {
        "checkoutId": "CKBOTH", "checkoutUrl": f"{mall.url}/order/checkout/CKBOTH",
        "checkoutExpiresAt": "2026-12-07T10:30:30Z", "totalAmount": 50000, "shippingFee": 3000,
        "items": [
            {"productId": "5100201", "optionId": "51002011", "qty": 2, "status": "INCLUDED", "reason": None},
            {"productId": "5100999", "optionId": "51009991", "qty": 1, "status": "INCLUDED", "reason": None},
        ],
    }


def test_waits_for_the_checkout_block_drawn_after_the_page_loads(mall, tmp_path):
    assert read_at(mall, tmp_path, "CKLATE", create_checkout(BEANS, MILK)).status == "SUCCEEDED"


def test_left_out_item_confirmed_sold_out_on_its_page_is_excluded(mall, tmp_path):
    result = read_at(mall, tmp_path, "CKBEANS", create_checkout(BEANS, MILK))

    assert result.status == "SUCCEEDED"
    assert items_of(result) == [("5100201", "INCLUDED", None), ("5100999", "EXCLUDED", "OUT_OF_STOCK")]
    assert "/goods/5100999" in mall.paths()                     # 실행기가 그 상품 화면을 직접 열어 확인했다


@pytest.mark.parametrize("other_id", ["5100202", "5100404"], ids=["in-stock", "no-product-page"])
def test_left_out_item_not_confirmed_sold_out_is_scope_mismatch(mall, tmp_path, caplog, other_id):
    other = MILK | {"productId": other_id, "optionId": f"{other_id}1"}

    with caplog.at_level(logging.WARNING, logger="executor.reading"):
        result = read_at(mall, tmp_path, "CKBEANS", create_checkout(BEANS, other), timeout_ms=1000)

    assert (result.status, result.error_code, result.data) == ("FAILED", "SCOPE_MISMATCH", None)
    assert f"MISSING_ITEM {other_id}/{other_id}1" in caplog.text


@pytest.mark.parametrize("checkout_id, reason", [
    ("CKQTY", "QTY_CHANGED 5100201/51002011"),
    ("CKSELLER", "SELLER_CHANGED 5100201/51002011"),
    ("CKLATEDAY", "ARRIVAL_LATE 5100201/51002011"),             # 도착 예정일을 읽지 못하면 늦은 것으로 본다
    ("CKTOTAL", "TOTAL_EXCEEDED"),
])
def test_checkout_outside_scope_is_scope_mismatch_with_reason_codes_only(mall, tmp_path, caplog, checkout_id, reason):
    with caplog.at_level(logging.WARNING, logger="executor.reading"):
        result = read_at(mall, tmp_path, checkout_id, create_checkout(BEANS, MILK))

    assert (result.status, result.error_code, result.data) == ("FAILED", "SCOPE_MISMATCH", None)
    assert reason in caplog.text
    assert "골목상회" not in caplog.text and "새벽곳간" not in caplog.text      # 판매자 이름은 남기지 않는다


@pytest.mark.parametrize("checkout_id", ["CKMONEY", "CKOTHER", "CKNONE"],
                         ids=["amount-text", "other-checkout-id", "no-block"])
def test_unreadable_checkout_is_lookup_error_logged_as_error(mall, tmp_path, caplog, checkout_id):
    with caplog.at_level(logging.WARNING, logger="executor.reading"):
        result = read_at(mall, tmp_path, checkout_id, create_checkout(BEANS, MILK), timeout_ms=1000)

    assert (result.status, result.error_code, result.data) == ("FAILED", "LOOKUP_ERROR", None)
    assert [r.levelname for r in caplog.records if "LOOKUP_ERROR" in r.getMessage()] == ["ERROR"]   # 실제 주문서가 남는다


def test_serve_reads_checkout_that_ended_on_the_checkout_page(mall, tmp_path):
    async def scenario():
        session = await open_session(mall.url, tmp_path)
        try:
            await session.page.goto(f"{mall.url}/order/checkout/CKBOTH")
            return await serve.read_result(create_checkout(BEANS, MILK), session, Ending.CHECKOUT_CREATED)
        finally:
            await session.close()

    result = run(scenario())
    assert (result.status, result.type) == ("SUCCEEDED", "CREATE_CHECKOUT")
