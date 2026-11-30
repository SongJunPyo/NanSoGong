"""가짜 실행기가 계약 · 목업 쇼핑몰과 같게 시나리오별로 동작하는지 확인한다 (#38)."""

import json
import re
from datetime import datetime, timedelta, timezone
from pathlib import Path
from uuid import uuid4

import pytest

from app.models.executor import (
    COMMAND_ADAPTER,
    RESULT_ADAPTER,
    OrderStatus,
    PaymentStatus,
    Product,
    ResultErrorCode,
    ResultStatus,
)
from tests.fake_executor import KST, FakeExecutor, default_catalog

MOCK_SHOP = Path(__file__).resolve().parents[2] / "mock" / "mappings" / "shop.json"
NOW = datetime(2026, 11, 30, 10, 0, tzinfo=KST)


def command(type_: str, payload: dict, command_id=None, issued_at=NOW, ttl=timedelta(minutes=10), store_id=1):
    return COMMAND_ADAPTER.validate_python(
        {
            "commandId": str(command_id or uuid4()),
            "storeId": store_id,
            "type": type_,
            "issuedAt": issued_at.isoformat(),
            "expiresAt": (issued_at + ttl).isoformat(),
            "payload": payload,
        }
    )


def lookup(product_id: str, issued_at=NOW):
    return command("LOOKUP_PRODUCT", {"productId": product_id}, issued_at=issued_at)


def search(keyword: str):
    return command("SEARCH_PRODUCTS", {"keyword": keyword})


def list_orders(ordered_from=NOW - timedelta(days=1), store_id=1):
    return command("LIST_ORDERS", {"orderedFrom": ordered_from.isoformat()}, store_id=store_id)


SELLERS = {i.product_id: i.seller_name for i in default_catalog()}       # 승인할 때 본 판매자
DELIVER_BY = NOW.date() + timedelta(days=7)                              # 승인한 도착 기한 (넉넉히)


def place(items, max_total=26000, command_id=None, deliver_by=DELIVER_BY, sellers=None, store_id=1):
    sellers = {**SELLERS, **(sellers or {})}
    payload = {
        "executionId": 501,
        "approvalId": 301,
        "items": [
            {"productId": p, "optionId": o, "qty": q, "sellerName": sellers[p], "deliverBy": deliver_by.isoformat()}
            for p, o, q in items
        ],
        "maxTotalAmount": max_total,
    }
    return command("PLACE_ORDER", payload, command_id=command_id, store_id=store_id)


BEANS = [("P-1001", "OPT-WHOLE", 1)]                                     # 원두 1개 = 23,000 + 배송비 3,000
BEANS_AND_MILK = [("P-1001", "OPT-WHOLE", 1), ("P-1002", "OPT-DEFAULT", 1)]  # 26,000 + 26,000 (우유 배송비 0)


@pytest.fixture
def executor():
    return FakeExecutor()


# ---------- 목업 쇼핑몰과 같은 상품 ----------


def mock_default_products() -> dict[str, dict]:
    """목업 쇼핑몰의 상품 조회 기본 응답 (시나리오 헤더가 없는 규칙만). 도착일 템플릿은 NOW 의 한국 날짜 + N일로 바꾼다."""

    def delivery(match: re.Match) -> str:
        return (NOW.astimezone(KST).date() + timedelta(days=int(match.group(1)))).isoformat()

    products = {}
    for mapping in json.loads(MOCK_SHOP.read_text(encoding="utf-8"))["mappings"]:
        request = mapping["request"]
        if request["method"] != "GET" or not request.get("urlPath", "").startswith("/shop/v1/products/"):
            continue
        if "headers" in request:                                         # X-Mock-Scenario 규칙 (품절 · 가격 인상)
            continue
        body = re.sub(r"\{\{now offset='(\d+) days'[^}]*\}\}", delivery, mapping["response"]["body"])
        product = json.loads(body)
        products[product["productId"]] = product
    return products


def test_catalog_matches_mock_shop():
    fake = {i.product_id: i.to_product(NOW) for i in default_catalog()}
    for product in fake.values():
        Product.model_validate(product)                                  # 계약 모양

    assert fake == mock_default_products()                               # 가격 · 배송비 · 도착일(lead_days)까지 같다


# ---------- 조회 ----------


@pytest.mark.parametrize(
    "now, expected",
    [
        (NOW, "2026-12-01"),                                                     # 11-30 10:00 한국
        (datetime(2026, 11, 30, 16, 0, tzinfo=timezone.utc), "2026-12-02"),     # UTC 로는 11-30 이지만 한국은 12-01 01:00
    ],
)
def test_lookup_in_stock_gives_delivery_date_in_korea(executor, now, expected):
    result = executor.handle(lookup("P-1001", issued_at=now), now)

    assert result.status == ResultStatus.SUCCEEDED
    assert result.data.in_stock is True
    assert result.data.expected_delivery_date.isoformat() == expected           # 한국 날짜 + 1일


def test_out_of_stock_is_a_successful_lookup_not_a_failure(executor):
    executor.set_stock("P-1001", False)

    result = executor.handle(lookup("P-1001"), NOW)

    assert (result.status, result.error_code) == (ResultStatus.SUCCEEDED, None)
    assert result.data.in_stock is False
    assert result.data.expected_delivery_date is None


def test_unknown_product_is_not_found(executor):
    result = executor.handle(lookup("P-9999"), NOW)

    assert (result.status, result.error_code) == (ResultStatus.FAILED, ResultErrorCode.PRODUCT_NOT_FOUND)


@pytest.mark.parametrize("keyword, found", [("원두", ["P-1001", "P-2001", "P-2002"]), ("녹차", [])])
def test_search_returns_matching_products_or_empty_list(executor, keyword, found):
    result = executor.handle(search(keyword), NOW)

    assert result.status == ResultStatus.SUCCEEDED                       # 0건도 실패가 아니다
    assert [p.product_id for p in result.data.products] == found


def test_lookup_sent_again_is_read_fresh(executor):
    again = lookup("P-1001")
    executor.handle(again, NOW)
    executor.set_price("P-1001", 27000)

    assert executor.handle(again, NOW).data.price == 27000               # 조회는 기억하지 않고 새로 읽는다


# ---------- 로그인 · 조회 오류 · 만료: 품절과 구분 ----------


@pytest.mark.parametrize("code", [ResultErrorCode.AUTH_REQUIRED, ResultErrorCode.SESSION_EXPIRED])
@pytest.mark.parametrize("make", [lambda: lookup("P-1001"), lambda: search("원두"), list_orders, lambda: place(BEANS)])
def test_logged_out_needs_auth_for_every_command(executor, code, make):
    executor.log_out(code)

    result = executor.handle(make(), NOW)

    assert (result.status, result.error_code) == (ResultStatus.NEEDS_AUTH, code)
    assert executor.all_orders() == []


def test_order_sent_again_after_login_is_processed(executor):
    # 일시 오류(로그인 필요) 뒤에는 같은 명령을 다시 보내면 다시 처리한다 (주문이 나가지 않았으므로)
    order = place(BEANS)
    executor.log_out()
    assert executor.handle(order, NOW).status == ResultStatus.NEEDS_AUTH

    executor.log_in()
    result = executor.handle(order, NOW + timedelta(minutes=1))

    assert result.status == ResultStatus.SUCCEEDED
    assert len(executor.all_orders()) == 1


def test_order_sent_again_after_page_error_is_processed(executor):
    order = place(BEANS)
    executor.lookup_error = True
    assert executor.handle(order, NOW).error_code == ResultErrorCode.LOOKUP_ERROR

    executor.lookup_error = False

    assert executor.handle(order, NOW).status == ResultStatus.SUCCEEDED


def test_page_load_error_is_lookup_error_not_out_of_stock(executor):
    executor.lookup_error = True

    result = executor.handle(lookup("P-1001"), NOW)

    assert (result.status, result.error_code) == (ResultStatus.FAILED, ResultErrorCode.LOOKUP_ERROR)
    assert result.data is None                                           # 재고 여부를 말하지 않는다


def test_expired_command_is_not_processed(executor):
    old = place(BEANS)

    result = executor.handle(old, old.expires_at)                        # 만료 시각 정각에 도착

    assert (result.status, result.error_code) == (ResultStatus.FAILED, ResultErrorCode.EXPIRED)
    assert executor.all_orders() == []


# ---------- 주문 ----------


def test_order_is_paid_and_shows_up_in_order_list(executor):
    result = executor.handle(place(BEANS), NOW)

    assert result.status == ResultStatus.SUCCEEDED
    assert (result.data.payment_status, result.data.paid_amount) == (PaymentStatus.PAID, 26000)
    listed = executor.handle(list_orders(), NOW).data.orders
    assert [o.order_no for o in listed] == [result.data.order_no]


def test_same_order_sent_twice_orders_once(executor):
    command_id = uuid4()

    first = executor.handle(place(BEANS, command_id=command_id), NOW)
    again = executor.handle(place(BEANS, command_id=command_id), NOW + timedelta(seconds=30))

    assert again == first                                                # 처음 결과를 그대로 돌려준다
    assert len(executor.all_orders()) == 1
    assert len(executor.received) == 2 and len(executor.reports) == 2


def test_same_command_id_with_other_order_is_a_caller_bug(executor):
    command_id = uuid4()
    executor.handle(place(BEANS, command_id=command_id), NOW)

    with pytest.raises(AssertionError, match="다른 내용"):
        executor.handle(place(BEANS_AND_MILK, max_total=52000, command_id=command_id), NOW)


def test_price_rise_over_approved_amount_is_scope_mismatch(executor):
    executor.set_price("P-1001", 27000)                                  # 27,000 + 3,000 = 30,000 > 승인 26,000

    result = executor.handle(place(BEANS, max_total=26000), NOW)

    assert (result.status, result.error_code) == (ResultStatus.FAILED, ResultErrorCode.SCOPE_MISMATCH)
    assert executor.all_orders() == []


@pytest.mark.parametrize("max_total, status", [(49000, ResultStatus.SUCCEEDED), (48999, ResultStatus.FAILED)])
def test_total_is_price_times_qty_plus_one_shipping_fee(executor, max_total, status):
    # 원두 2개 = 23,000 × 2 + 배송비 3,000 한 번 = 49,000. 승인 금액과 같으면 주문, 1원이라도 넘으면 안 함
    result = executor.handle(place([("P-1001", "OPT-WHOLE", 2)], max_total=max_total), NOW)

    assert result.status == status
    if status == ResultStatus.SUCCEEDED:
        assert result.data.paid_amount == 49000


def test_seller_changed_after_approval_is_scope_mismatch(executor):
    # Spring 검증 뒤 (로그인 대기 · 명령 전달 사이에) 판매자가 바뀜 → 승인 범위 밖이라 주문하지 않는다
    executor.set_seller("P-1001", "다른 판매자")

    result = executor.handle(place(BEANS), NOW)

    assert (result.status, result.error_code) == (ResultStatus.FAILED, ResultErrorCode.SCOPE_MISMATCH)
    assert executor.all_orders() == []


@pytest.mark.parametrize("lead_days, status", [(2, ResultStatus.SUCCEEDED), (3, ResultStatus.FAILED)])
def test_delivery_later_than_approved_deadline_is_scope_mismatch(executor, lead_days, status):
    # 승인한 도착 기한 = 12-02. 도착 예정일이 12-02 이면 주문, 12-03 으로 늦어지면 주문하지 않는다
    executor.set_lead_days("P-1001", lead_days)

    result = executor.handle(place(BEANS, deliver_by=NOW.date() + timedelta(days=2)), NOW)

    assert result.status == status
    assert len(executor.all_orders()) == (1 if status == ResultStatus.SUCCEEDED else 0)


def test_out_of_stock_line_is_not_checked_for_seller_or_deadline(executor):
    # 품절 품목은 주문하지 않으므로 판매자 · 도착 기한을 비교하지 않는다. 주문되는 원두만 범위 안이면 부분 주문
    executor.set_stock("P-1002", False)
    executor.set_lead_days("P-1002", 5)                                # 재고가 있었다면 기한(12-01)보다 늦음
    executor.set_seller("P-1002", "다른 판매자")

    result = executor.handle(place(BEANS_AND_MILK, max_total=52000, deliver_by=NOW.date() + timedelta(days=1)), NOW)

    assert result.status == ResultStatus.SUCCEEDED
    assert result.data.order_status == OrderStatus.PARTIALLY_ORDERED


def test_unavailable_option_is_scope_mismatch(executor):
    result = executor.handle(place([("P-1001", "OPT-GROUND", 1)]), NOW)

    assert (result.status, result.error_code) == (ResultStatus.FAILED, ResultErrorCode.SCOPE_MISMATCH)


def test_partial_order_keeps_ordered_items_and_marks_failed_ones(executor):
    executor.set_stock("P-1002", False)

    result = executor.handle(place(BEANS_AND_MILK, max_total=52000), NOW)

    assert result.status == ResultStatus.SUCCEEDED
    assert result.data.order_status == OrderStatus.PARTIALLY_ORDERED
    assert [(i.product_id, i.status, i.reason) for i in result.data.items] == [
        ("P-1001", "ORDERED", None),
        ("P-1002", "FAILED", "OUT_OF_STOCK"),
    ]
    assert result.data.paid_amount == 26000                              # 주문된 원두만 결제


def test_all_items_out_of_stock_is_not_ordered(executor):
    executor.set_stock("P-1001", False)

    result = executor.handle(place(BEANS), NOW)

    assert (result.status, result.error_code) == (ResultStatus.FAILED, ResultErrorCode.SCOPE_MISMATCH)
    assert executor.all_orders() == []


def test_lost_response_order_is_found_in_order_list_so_no_reorder(executor):
    # #40 이 따를 흐름: 응답 유실 → 재주문하지 않고 주문 내역부터 확인 → 이미 들어간 주문을 찾는다
    executor.lose_next_order_response = True

    result = executor.handle(place(BEANS), NOW)
    listed = executor.handle(list_orders(), NOW + timedelta(minutes=1)).data.orders

    assert (result.status, result.error_code, result.data) == (ResultStatus.UNKNOWN, ResultErrorCode.RESPONSE_LOST, None)
    assert len(listed) == 1 and listed[0].payment_status == PaymentStatus.PAID
    assert len(executor.all_orders()) == 1


def test_lost_response_happens_only_once(executor):
    executor.lose_next_order_response = True
    executor.handle(place(BEANS), NOW)

    assert executor.handle(place(BEANS), NOW).status == ResultStatus.SUCCEEDED


def test_pending_payment_is_unknown_until_confirmed(executor):
    executor.hold_next_payment = True

    result = executor.handle(place(BEANS), NOW)

    assert (result.status, result.error_code) == (ResultStatus.UNKNOWN, ResultErrorCode.PAYMENT_PENDING)
    # 목업 쇼핑몰 · 계약 예시와 같은 모양: 처리 중, 품목은 아직 비어 있음
    assert (result.data.order_status, result.data.payment_status, result.data.items) == (
        OrderStatus.PROCESSING,
        PaymentStatus.PENDING,
        [],
    )

    executor.confirm_payment(result.data.order_no)                       # 결제 확인이 늦게 끝남

    [order] = executor.handle(list_orders(), NOW + timedelta(minutes=5)).data.orders
    assert (order.order_status, order.payment_status, order.paid_amount) == (
        OrderStatus.ORDERED,
        PaymentStatus.PAID,
        26000,
    )
    assert [i.product_id for i in order.items] == ["P-1001"]


def test_order_numbers_never_repeat(executor):
    first = executor.handle(place(BEANS), NOW).data.order_no
    executor.orders[1].pop()                                             # 테스트가 주문 내역을 고쳐도

    second = executor.handle(place(BEANS), NOW).data.order_no

    assert first != second


def test_order_list_shows_only_this_stores_orders(executor):
    executor.handle(place(BEANS, store_id=1), NOW)

    other = executor.handle(list_orders(store_id=2), NOW)
    assert set(executor.orders) == {1}                                  # 조회만 해서는 매장 칸이 생기지 않는다
    mine = executor.handle(list_orders(store_id=1), NOW)

    assert other.store_id == 2 and other.data.orders == []              # 다른 매장 주문은 보이지 않는다
    assert len(mine.data.orders) == 1


def test_other_stores_lost_order_is_not_taken_as_mine(executor):
    # 매장 1 의 주문이 응답 유실 → 매장 2 가 주문 내역을 확인해도 그 주문을 자기 주문 성공으로 보지 않는다
    executor.lose_next_order_response = True
    executor.handle(place(BEANS, store_id=1), NOW)

    assert executor.handle(list_orders(store_id=2), NOW).data.orders == []
    assert len(executor.handle(list_orders(store_id=1), NOW).data.orders) == 1


def test_order_list_only_shows_orders_after_ordered_from(executor):
    executor.handle(place(BEANS), NOW)

    later = executor.handle(list_orders(ordered_from=NOW + timedelta(seconds=1)), NOW + timedelta(minutes=1))

    assert later.data.orders == []


# ---------- 결과 = 계약 ----------


def test_every_kind_of_report_round_trips_through_contract(executor):
    executor.set_stock("P-1002", False)
    for cmd in (lookup("P-1001"), lookup("P-9999"), place(BEANS_AND_MILK, max_total=52000), list_orders()):
        executor.handle(cmd, NOW)
    executor.lose_next_order_response = True
    executor.handle(place(BEANS), NOW)                                   # UNKNOWN · RESPONSE_LOST
    executor.hold_next_payment = True
    executor.handle(place(BEANS), NOW)                                   # UNKNOWN · PAYMENT_PENDING
    executor.handle(place(BEANS, max_total=1), NOW)                      # FAILED · SCOPE_MISMATCH
    executor.handle(lookup("P-1001"), NOW + timedelta(hours=1))          # FAILED · EXPIRED
    executor.log_out(ResultErrorCode.SESSION_EXPIRED)
    executor.handle(list_orders(), NOW)                                  # NEEDS_AUTH

    kinds = {(r.status, r.error_code) for r in executor.reports}
    assert kinds >= {
        (ResultStatus.SUCCEEDED, None),
        (ResultStatus.FAILED, ResultErrorCode.PRODUCT_NOT_FOUND),
        (ResultStatus.FAILED, ResultErrorCode.SCOPE_MISMATCH),
        (ResultStatus.FAILED, ResultErrorCode.EXPIRED),
        (ResultStatus.UNKNOWN, ResultErrorCode.RESPONSE_LOST),
        (ResultStatus.UNKNOWN, ResultErrorCode.PAYMENT_PENDING),
        (ResultStatus.NEEDS_AUTH, ResultErrorCode.SESSION_EXPIRED),
    }
    for report in executor.reports:
        dumped = RESULT_ADAPTER.dump_python(report, mode="json")
        assert RESULT_ADAPTER.validate_python(dumped) == report
