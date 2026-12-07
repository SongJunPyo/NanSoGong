"""화면에서 결과 읽기: 주문 내역 LIST_ORDERS (#462). executor/reading.py read_orders.

실행기가 직접 /mypage/order 를 열어 읽는다. 주소가 하나라서 경우마다 가짜 쇼핑몰 서버(tests/fake_mall_site.py)를 따로 띄운다.
주문 카드의 data-* 속성 · 제목 · 결과 없음 문구는 데모 쇼핑몰(demo-mall/src/lib/facts.js · app/mypage/order/page.js)과 같은 모양이다.
실제 Chromium 을 쓴다. Chromium 이 없으면 건너뛴다 (CI 는 ai.yml 이 설치한다).
"""

import json
import logging
import time
from datetime import UTC, datetime
from pathlib import Path

import pytest

pytest.importorskip("playwright")

from app.models.executor import COMMAND_ADAPTER  # noqa: E402
from executor import serve  # noqa: E402
from executor.reading import ReadFailed, order_data, ordered_before, read_orders  # noqa: E402
from tests.fake_mall_site import FakeSite, open_session, run  # noqa: E402

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "executor"
NOW = datetime(2026, 12, 7, 3, 0, tzinfo=UTC)
ORDERED_FROM = "2026-12-07T09:00:00+09:00"      # = 2026-12-07T00:00:00Z


def list_orders():
    """계약 폴더에 주문 내역 명령 예시가 없어 조회 예시를 주문 내역 명령으로 바꾼다."""
    raw = json.loads((CONTRACTS / "command.lookup-product.json").read_text(encoding="utf-8"))
    return COMMAND_ADAPTER.validate_python(raw | {"type": "LIST_ORDERS", "payload": {"orderedFrom": ORDERED_FROM}})


def order_card(order_no: str, checkout_id: str, ordered_at: str, paid: bool, **changed) -> str:
    """주문 카드 li. 값이 None 인 속성은 넣지 않는다 (쇼핑몰과 같다: 결제 금액 · 배송 상태는 결제 완료일 때만)."""
    facts = {"order": "true", "order-no": order_no, "checkout-id": checkout_id, "order-status": "ORDERED",
             "payment-status": "PAID" if paid else "PENDING", "delivery-status": "PREPARING" if paid else None,
             "ordered-at": ordered_at, "paid-amount": "50000" if paid else None} | changed
    written = " ".join(f'data-{k}="{v}"' for k, v in facts.items() if v is not None)
    lines = ('<span data-order-line data-product-id="5100201" data-option-id="51002011" data-qty="2"></span>'
             '<span data-order-line data-product-id="5100999" data-option-id="51009991" data-qty="1"></span>')
    # 화면의 배송지 글은 읽지 않는다
    return f"<li {written}><div hidden>{lines}</div><p>주문번호 {order_no}</p><p>배송지: 서울시 어딘가</p></li>"


CANCELED = "<li><p>주문번호 20261207-0009</p><p>결제 취소</p></li>"      # 결제 취소한 주문에는 data-order 가 없다
PAID = order_card("20261207-0001", "CKPAID", "2026-12-07T01:00:00.000Z", True)
PENDING = order_card("20261207-0002", "CKWAIT", "2026-12-07T02:00:00.000Z", False)
OLD = order_card("20261206-0001", "CKOLD", "2026-12-06T10:00:00.000Z", True)     # orderedFrom 이전


def orders_page(body: str) -> str:
    return (f"<!doctype html><title>마이페이지 - 새벽곳간</title><nav><a href='/mypage/order'>주문 내역</a></nav>"
            f"<main>{body}</main>")


def listing(*cards: str) -> str:
    return f"<h1>주문 내역</h1><ul>{''.join(cards)}</ul>"


EMPTY = "<h1>주문 내역</h1><p>아직 주문한 상품이 없어요</p>"
# 마이페이지는 저장소를 읽고 로그인을 확인한 뒤 제목과 목록을 같이 그린다 (MypageShell.jsx)
LATE = ("<script>setTimeout(() => document.querySelector('main').insertAdjacentHTML('beforeend', "
        + json.dumps(listing(PAID, PENDING)) + "), 300)</script>")
TO_LOGIN = "<script>setTimeout(() => location.replace('/member/login?internalUrl=%2Fmypage%2Forder'), 100)</script>"


def read_with(body: str, tmp_path, timeout_ms: int = 3000, reader=None):
    """주문 내역 화면이 body 인 가짜 쇼핑몰에서 읽는다."""
    site = FakeSite({"/mypage/order": orders_page(body), "/member/login": "<!doctype html><title>로그인</title><h1>로그인</h1>"})

    async def scenario():
        session = await open_session(site.url, tmp_path, timeout_ms=timeout_ms)
        try:
            if reader is not None:
                return await reader(list_orders(), session)
            return await read_orders(list_orders(), session, now=lambda: NOW)
        finally:
            await session.close()
    try:
        return run(scenario())
    finally:
        site.close()


# ---------- 값 변환 (브라우저 없음) ----------


def test_order_data_fills_item_status_for_ordered_orders_and_keeps_wrong_amount_text():
    data = order_data({"orderNo": "1", "orderStatus": "ORDERED", "paymentStatus": "PAID", "paidAmount": "5만원"},
                      [{"productId": "5100201", "optionId": "51002011", "qty": "2"}])

    assert data["paidAmount"] == "5만원"                    # 있는데 틀린 값은 없는 값으로 읽지 않는다 (모델 검사에서 걸린다)
    assert data["items"] == [{"productId": "5100201", "optionId": "51002011", "qty": 2, "status": "ORDERED", "reason": None}]


@pytest.mark.parametrize("status", ["PROCESSING", "PARTIALLY_ORDERED", None])
def test_order_data_rejects_orders_whose_item_statuses_are_unknown(status):
    with pytest.raises(ReadFailed):
        order_data({"orderStatus": status}, [])


@pytest.mark.parametrize("value, before", [
    ("2026-12-06T23:59:59.999Z", True),
    ("2026-12-07T00:00:00.000Z", False),                    # orderedFrom 과 같은 시각은 기간 안
    ("2026-12-07T08:59:59+09:00", True),
    ("2026-12-06", False),                                  # 시간대가 없으면 확인하지 못한 것이다
    ("어제", False),
    ("", False),
    (None, False),
])
def test_ordered_before_skips_only_orders_confirmed_older(value, before):
    assert ordered_before(value, datetime.fromisoformat(ORDERED_FROM)) is before


# ---------- 화면 읽기 (실제 Chromium) ----------


def test_reads_orders_since_ordered_from_without_canceled_ones(tmp_path):
    result = read_with(listing(PAID, CANCELED, PENDING, OLD), tmp_path)

    assert (result.status, result.error_code, result.type, result.finished_at) == ("SUCCEEDED", None, "LIST_ORDERS", NOW)
    orders = result.data.model_dump(by_alias=True, mode="json")["orders"]
    assert [o["checkoutId"] for o in orders] == ["CKPAID", "CKWAIT"]
    assert orders[0] == {
        "orderNo": "20261207-0001", "checkoutId": "CKPAID", "orderStatus": "ORDERED", "paymentStatus": "PAID",
        "deliveryStatus": "PREPARING", "orderedAt": "2026-12-07T01:00:00Z", "paidAmount": 50000,
        "items": [{"productId": "5100201", "optionId": "51002011", "qty": 2, "status": "ORDERED", "reason": None},
                  {"productId": "5100999", "optionId": "51009991", "qty": 1, "status": "ORDERED", "reason": None}],
    }
    assert (orders[1]["paymentStatus"], orders[1]["paidAmount"], orders[1]["deliveryStatus"]) == ("PENDING", None, None)


@pytest.mark.parametrize("body", [EMPTY, listing(CANCELED), listing(OLD)], ids=["no-orders", "canceled-only", "old-only"])
def test_no_orders_to_report_is_succeeded_with_empty_list(tmp_path, body):
    result = read_with(body, tmp_path)

    assert (result.status, result.data.orders) == ("SUCCEEDED", [])


def test_waits_for_the_list_drawn_after_the_page_loads(tmp_path):
    result = read_with(LATE, tmp_path)

    assert [o.checkout_id for o in result.data.orders] == ["CKPAID", "CKWAIT"]


def test_old_orders_are_skipped_without_checking_their_other_values(tmp_path):
    """기간 밖 주문 하나가 틀려서 결제 확인 전체가 실패하면, Spring 이 결제된 발주까지 주문 대기로 되돌린다."""
    old_wrong = order_card("20261206-0002", "CKBAD", "2026-12-06T10:00:00.000Z", True, **{"paid-amount": "5만원"})
    old_processing = order_card("20261206-0003", "CKPROC", "2026-12-06T11:00:00.000Z", False, **{"order-status": "PROCESSING"})

    result = read_with(listing(PAID, old_wrong, old_processing), tmp_path)

    assert (result.status, [o.checkout_id for o in result.data.orders]) == ("SUCCEEDED", ["CKPAID"])


def test_sent_to_login_is_needs_auth_without_waiting_for_the_heading(tmp_path):
    started = time.monotonic()
    result = read_with(TO_LOGIN, tmp_path, timeout_ms=10000)

    assert (result.status, result.error_code, result.data) == ("NEEDS_AUTH", "SESSION_EXPIRED", None)
    assert time.monotonic() - started < 6                   # 제목 대기 시간(10초)을 다 쓰지 않는다


@pytest.mark.parametrize("body", [
    "",                                                                         # 제목이 끝내 없다
    listing(PAID, order_card("20261207-0002", "CKBAD", "2026-12-07T02:00:00.000Z", True, **{"paid-amount": "5만원"})),
    listing(order_card("20261207-0003", "CKPROC", "2026-12-07T01:00:00.000Z", False, **{"order-status": "PROCESSING"})),
    listing(PAID, order_card("20261207-0004", "CKWHEN", "어제", True)),     # 기간 안인지 알 수 없다
], ids=["no-heading", "wrong-amount", "processing", "unreadable-time"])
def test_unreadable_orders_are_lookup_error(tmp_path, caplog, body):
    with caplog.at_level(logging.WARNING, logger="executor.reading"):
        result = read_with(body, tmp_path, timeout_ms=1000)

    assert (result.status, result.error_code, result.data) == ("FAILED", "LOOKUP_ERROR", None)
    assert "LOOKUP_ERROR" in caplog.text and "서울시" not in caplog.text


def test_serve_reads_list_orders_without_an_ending(tmp_path):
    result = read_with(listing(PAID), tmp_path, reader=lambda cmd, session: serve.read_result(cmd, session, None))

    assert (result.status, [o.checkout_id for o in result.data.orders]) == ("SUCCEEDED", ["CKPAID"])
