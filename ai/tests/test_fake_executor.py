"""가짜 실행기가 계약 · 목업 쇼핑몰과 같게 시나리오별로 동작하는지 확인한다 (#38 · #459)."""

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
from tests.fake_executor import CHECKOUT_TTL, KST, FakeExecutor, default_catalog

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
OPTION_NAMES = {(i.product_id, o): n for i in default_catalog() for o, n in i.options}   # 승인할 때 본 옵션 이름
DELIVER_BY = NOW.date() + timedelta(days=7)                              # 승인한 도착 기한 (넉넉히)


def checkout(items, max_total=26000, command_id=None, deliver_by=DELIVER_BY, sellers=None, store_id=1,
             execution_id=501):
    """주문서 만들기 명령. 주문 대기에 모인 품목마다 승인이 다르다 (301, 302, ...)."""
    sellers = {**SELLERS, **(sellers or {})}
    payload = {
        "executionId": execution_id,
        "items": [
            {"approvalId": 301 + n, "productId": p, "optionId": o, "optionName": OPTION_NAMES.get((p, o), "없는 옵션"),
             "qty": q, "sellerName": sellers[p],
             "deliverBy": deliver_by.isoformat()}
            for n, (p, o, q) in enumerate(items)
        ],
        "maxTotalAmount": max_total,
    }
    return command("CREATE_CHECKOUT", payload, command_id=command_id, store_id=store_id)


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


# ---------- 로그인 · 조회 오류 · 조작 상한 · 만료: 품절과 구분 ----------


@pytest.mark.parametrize("code", [ResultErrorCode.AUTH_REQUIRED, ResultErrorCode.SESSION_EXPIRED])
@pytest.mark.parametrize("make", [lambda: lookup("P-1001"), lambda: search("원두"), list_orders, lambda: checkout(BEANS)])
def test_logged_out_needs_auth_for_every_command(executor, code, make):
    executor.log_out(code)

    result = executor.handle(make(), NOW)

    assert (result.status, result.error_code) == (ResultStatus.NEEDS_AUTH, code)
    assert executor.checkouts == {}


def test_checkout_sent_again_after_login_is_processed(executor):
    # 로그인 필요로 주문서를 만들지 못했으면, 같은 명령을 다시 보낼 때 다시 처리한다
    order = checkout(BEANS)
    executor.log_out()
    assert executor.handle(order, NOW).status == ResultStatus.NEEDS_AUTH

    executor.log_in()
    result = executor.handle(order, NOW + timedelta(minutes=1))

    assert result.status == ResultStatus.SUCCEEDED
    assert len(executor.checkouts) == 1


def test_checkout_sent_again_after_page_error_is_processed(executor):
    order = checkout(BEANS)
    executor.lookup_error = True
    assert executor.handle(order, NOW).error_code == ResultErrorCode.LOOKUP_ERROR

    executor.lookup_error = False

    assert executor.handle(order, NOW).status == ResultStatus.SUCCEEDED


def test_page_load_error_is_lookup_error_not_out_of_stock(executor):
    executor.lookup_error = True

    result = executor.handle(lookup("P-1001"), NOW)

    assert (result.status, result.error_code) == (ResultStatus.FAILED, ResultErrorCode.LOOKUP_ERROR)
    assert result.data is None                                           # 재고 여부를 말하지 않는다


@pytest.mark.parametrize(
    "make, code",
    [
        (lambda: lookup("P-1001"), ResultErrorCode.STEP_LIMIT),
        (lambda: search("원두"), ResultErrorCode.STEP_LIMIT),
        (lambda: checkout(BEANS), ResultErrorCode.STEP_LIMIT),
        (list_orders, None),                                             # 주문 내역 확인은 고정 코드라 상한이 없다
    ],
)
def test_step_limit_stops_only_ai_browser_commands(executor, make, code):
    executor.step_limit = True

    result = executor.handle(make(), NOW)

    assert result.error_code == code
    assert executor.checkouts == {}


def test_checkout_sent_again_after_step_limit_is_processed(executor):
    order = checkout(BEANS)
    executor.step_limit = True
    executor.handle(order, NOW)

    executor.step_limit = False

    assert executor.handle(order, NOW).status == ResultStatus.SUCCEEDED


def test_expired_command_is_not_processed(executor):
    old = checkout(BEANS)

    result = executor.handle(old, old.expires_at)                        # 만료 시각 정각에 도착

    assert (result.status, result.error_code) == (ResultStatus.FAILED, ResultErrorCode.EXPIRED)
    assert executor.checkouts == {}


# ---------- 주문서 만들기 ----------


def test_checkout_orders_nothing_until_owner_pays(executor):
    # 실행기는 주문서까지만 만든다. 결제는 사장님이 링크로 한다 (#457)
    result = executor.handle(checkout(BEANS), NOW)

    assert result.status == ResultStatus.SUCCEEDED
    assert result.data.checkout_url == f"https://fake-mall.example.com/checkout/{result.data.checkout_id}"
    assert result.data.checkout_expires_at == NOW + CHECKOUT_TTL
    assert (result.data.total_amount, result.data.shipping_fee) == (26000, 3000)
    assert executor.handle(list_orders(), NOW).data.orders == []         # 아직 주문 없음

    executor.pay(result.data.checkout_id, NOW + timedelta(minutes=5), store_id=1)

    [order] = executor.handle(list_orders(), NOW + timedelta(minutes=6)).data.orders
    assert (order.checkout_id, order.payment_status, order.paid_amount) == (
        result.data.checkout_id,
        PaymentStatus.PAID,
        26000,
    )
    assert order.order_status == OrderStatus.ORDERED


def test_same_checkout_command_sent_twice_gives_same_checkout(executor):
    command_id = uuid4()

    first = executor.handle(checkout(BEANS, command_id=command_id), NOW)
    again = executor.handle(checkout(BEANS, command_id=command_id), NOW + timedelta(seconds=30))

    assert again == first                                                # 같은 주문서 (링크가 둘 생기지 않는다)
    assert len(executor.checkouts) == 1
    assert len(executor.received) == 2 and len(executor.reports) == 2


def test_same_command_id_with_other_checkout_is_a_caller_bug(executor):
    command_id = uuid4()
    executor.handle(checkout(BEANS, command_id=command_id), NOW)

    with pytest.raises(AssertionError, match="다른 내용"):
        executor.handle(checkout(BEANS_AND_MILK, max_total=52000, command_id=command_id), NOW)


def test_price_rise_over_approved_amount_is_scope_mismatch(executor):
    executor.set_price("P-1001", 27000)                                  # 27,000 + 3,000 = 30,000 > 승인 26,000

    result = executor.handle(checkout(BEANS, max_total=26000), NOW)

    assert (result.status, result.error_code) == (ResultStatus.FAILED, ResultErrorCode.SCOPE_MISMATCH)
    assert executor.checkouts == {}


@pytest.mark.parametrize("max_total, status", [(49000, ResultStatus.SUCCEEDED), (48999, ResultStatus.FAILED)])
def test_total_is_price_times_qty_plus_one_shipping_fee(executor, max_total, status):
    # 원두 2개 = 23,000 × 2 + 배송비 3,000 한 번 = 49,000. 승인 금액과 같으면 주문서, 1원이라도 넘으면 안 만든다
    result = executor.handle(checkout([("P-1001", "OPT-WHOLE", 2)], max_total=max_total), NOW)

    assert result.status == status
    if status == ResultStatus.SUCCEEDED:
        assert result.data.total_amount == 49000


def test_seller_changed_after_approval_is_scope_mismatch(executor):
    # Spring 검증 뒤 (명령 전달 사이에) 판매자가 바뀜 → 승인 범위 밖이라 주문서를 보내지 않는다
    executor.set_seller("P-1001", "다른 판매자")

    result = executor.handle(checkout(BEANS), NOW)

    assert (result.status, result.error_code) == (ResultStatus.FAILED, ResultErrorCode.SCOPE_MISMATCH)
    assert executor.checkouts == {}


@pytest.mark.parametrize("lead_days, status", [(2, ResultStatus.SUCCEEDED), (3, ResultStatus.FAILED)])
def test_delivery_later_than_approved_deadline_is_scope_mismatch(executor, lead_days, status):
    # 승인한 도착 기한 = 12-02. 도착 예정일이 12-02 이면 주문서, 12-03 으로 늦어지면 보내지 않는다
    executor.set_lead_days("P-1001", lead_days)

    result = executor.handle(checkout(BEANS, deliver_by=NOW.date() + timedelta(days=2)), NOW)

    assert result.status == status
    assert len(executor.checkouts) == (1 if status == ResultStatus.SUCCEEDED else 0)


def test_out_of_stock_line_is_excluded_and_not_checked(executor):
    # 품절 품목은 담지 않으므로 판매자 · 도착 기한을 비교하지 않는다. 담기는 원두만 범위 안이면 주문서를 만든다
    executor.set_stock("P-1002", False)
    executor.set_lead_days("P-1002", 5)                                # 재고가 있었다면 기한(12-01)보다 늦음
    executor.set_seller("P-1002", "다른 판매자")

    result = executor.handle(checkout(BEANS_AND_MILK, max_total=52000, deliver_by=NOW.date() + timedelta(days=1)), NOW)

    assert result.status == ResultStatus.SUCCEEDED
    assert [(i.product_id, i.status, i.reason) for i in result.data.items] == [
        ("P-1001", "INCLUDED", None),
        ("P-1002", "EXCLUDED", "OUT_OF_STOCK"),
    ]
    assert result.data.total_amount == 26000                             # 담긴 원두만


def test_paid_order_has_only_included_lines(executor):
    executor.set_stock("P-1002", False)
    made = executor.handle(checkout(BEANS_AND_MILK, max_total=52000), NOW).data

    order = executor.pay(made.checkout_id, NOW, store_id=1)

    assert [i.product_id for i in order.items] == ["P-1001"]
    assert order.paid_amount == 26000


def test_unavailable_option_is_scope_mismatch(executor):
    result = executor.handle(checkout([("P-1001", "OPT-GROUND", 1)]), NOW)

    assert (result.status, result.error_code) == (ResultStatus.FAILED, ResultErrorCode.SCOPE_MISMATCH)


def test_all_items_out_of_stock_makes_no_checkout(executor):
    executor.set_stock("P-1001", False)

    result = executor.handle(checkout(BEANS), NOW)

    assert (result.status, result.error_code) == (ResultStatus.FAILED, ResultErrorCode.SCOPE_MISMATCH)
    assert executor.checkouts == {}


# ---------- 사장님 결제 ----------


def test_paying_twice_makes_one_order(executor):
    made = executor.handle(checkout(BEANS), NOW).data

    first = executor.pay(made.checkout_id, NOW + timedelta(minutes=1), store_id=1)
    again = executor.pay(made.checkout_id, NOW + timedelta(minutes=2), store_id=1)

    assert again == first
    assert len(executor.all_orders()) == 1


def test_expired_checkout_cannot_be_paid(executor):
    made = executor.handle(checkout(BEANS), NOW).data

    with pytest.raises(ValueError, match="만료"):
        executor.pay(made.checkout_id, made.checkout_expires_at, store_id=1)       # 만료 시각 정각
    assert executor.all_orders() == []


def test_other_account_cannot_pay_checkout(executor):
    made = executor.handle(checkout(BEANS, store_id=1), NOW).data

    with pytest.raises(ValueError, match="열 수 없는"):
        executor.pay(made.checkout_id, NOW, store_id=2)
    assert executor.all_orders() == []


def test_new_checkout_for_same_execution_replaces_old_link(executor):
    # 같은 실행으로 주문서를 다시 만들면 이전 링크는 결제할 수 없다 (두 링크를 모두 결제하지 않게)
    old = executor.handle(checkout(BEANS), NOW).data
    new = executor.handle(checkout(BEANS), NOW + timedelta(minutes=1)).data

    with pytest.raises(ValueError, match="만료"):
        executor.pay(old.checkout_id, NOW + timedelta(minutes=2), store_id=1)
    executor.pay(new.checkout_id, NOW + timedelta(minutes=2), store_id=1)

    assert [o.checkout_id for o in executor.all_orders()] == [new.checkout_id]


def test_other_execution_keeps_its_checkout(executor):
    first = executor.handle(checkout(BEANS, execution_id=501), NOW).data
    executor.handle(checkout(BEANS, execution_id=502), NOW)

    assert executor.pay(first.checkout_id, NOW, store_id=1).checkout_id == first.checkout_id


def test_paid_checkout_is_not_replaced_by_next_checkout(executor):
    paid = executor.handle(checkout(BEANS), NOW).data
    executor.pay(paid.checkout_id, NOW, store_id=1)
    executor.handle(checkout(BEANS), NOW + timedelta(minutes=1))

    assert executor.pay(paid.checkout_id, NOW + timedelta(minutes=2), store_id=1).checkout_id == paid.checkout_id


def test_checkout_and_order_numbers_never_repeat(executor):
    first = executor.handle(checkout(BEANS), NOW).data
    first_order = executor.pay(first.checkout_id, NOW, store_id=1).order_no
    executor.checkouts.clear()                                           # 테스트가 기록을 고쳐도
    executor.orders[1].clear()

    second = executor.handle(checkout(BEANS), NOW).data
    second_order = executor.pay(second.checkout_id, NOW, store_id=1).order_no

    assert first.checkout_id != second.checkout_id
    assert first_order != second_order


# ---------- 주문 내역 ----------


def paid_checkout(executor, store_id=1) -> str:
    made = executor.handle(checkout(BEANS, store_id=store_id), NOW).data
    return executor.pay(made.checkout_id, NOW, store_id=store_id).order_no


def test_order_list_shows_only_this_stores_orders(executor):
    paid_checkout(executor, store_id=1)

    other = executor.handle(list_orders(store_id=2), NOW)
    assert set(executor.orders) == {1}                                  # 조회만 해서는 매장 칸이 생기지 않는다
    mine = executor.handle(list_orders(store_id=1), NOW)

    assert other.store_id == 2 and other.data.orders == []              # 다른 매장 주문은 보이지 않는다
    assert len(mine.data.orders) == 1


def test_order_list_only_shows_orders_after_ordered_from(executor):
    paid_checkout(executor)

    later = executor.handle(list_orders(ordered_from=NOW + timedelta(seconds=1)), NOW + timedelta(minutes=1))

    assert later.data.orders == []


# ---------- 결과 = 계약 ----------


def test_every_kind_of_report_round_trips_through_contract(executor):
    executor.set_stock("P-1002", False)
    for cmd in (lookup("P-1001"), lookup("P-9999"), checkout(BEANS_AND_MILK, max_total=52000), list_orders()):
        executor.handle(cmd, NOW)
    executor.handle(checkout(BEANS, max_total=1), NOW)                   # FAILED · SCOPE_MISMATCH
    executor.handle(lookup("P-1001"), NOW + timedelta(hours=1))          # FAILED · EXPIRED
    executor.step_limit = True
    executor.handle(search("원두"), NOW)                                 # FAILED · STEP_LIMIT
    executor.step_limit = False
    executor.log_out(ResultErrorCode.SESSION_EXPIRED)
    executor.handle(list_orders(), NOW)                                  # NEEDS_AUTH

    kinds = {(r.status, r.error_code) for r in executor.reports}
    assert kinds == {
        (ResultStatus.SUCCEEDED, None),
        (ResultStatus.FAILED, ResultErrorCode.PRODUCT_NOT_FOUND),
        (ResultStatus.FAILED, ResultErrorCode.SCOPE_MISMATCH),
        (ResultStatus.FAILED, ResultErrorCode.EXPIRED),
        (ResultStatus.FAILED, ResultErrorCode.STEP_LIMIT),
        (ResultStatus.NEEDS_AUTH, ResultErrorCode.SESSION_EXPIRED),
    }
    for report in executor.reports:
        dumped = RESULT_ADAPTER.dump_python(report, mode="json")
        assert RESULT_ADAPTER.validate_python(dumped) == report
