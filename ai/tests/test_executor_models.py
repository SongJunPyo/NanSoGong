"""실행기 명령 · 결과 계약 초안을 확인한다 (#38). 예시 JSON 은 contracts/executor/ 에 있다."""

import copy
import json
import re
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest
from pydantic import ValidationError

from app.models.executor import (
    COMMAND_ADAPTER,
    RESULT_ADAPTER,
    Checkout,
    CheckoutItem,
    CommandType,
    CreateCheckoutCommand,
    CreateCheckoutResult,
    LookupProductResult,
    Order,
    OrderedItem,
    OrderList,
    PlaceOrderCommand,
    PlaceOrderResult,
    Product,
    ProductSearch,
    ResultBase,
    ResultStatus,
)

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "executor"


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


def examples(prefix: str) -> list[str]:
    return sorted(p.name for p in CONTRACTS.glob(f"{prefix}.*.json"))


# ---------- 예시 JSON = 모델 모양 ----------


def test_examples_exist():
    assert examples("command") and examples("result")


@pytest.mark.parametrize("name", examples("command"))
def test_command_example_round_trips(name):
    example = load(name)

    command = COMMAND_ADAPTER.validate_python(example)

    # 다시 내보낸 모양이 예시와 완전히 같아야 한다 (칸 이름 · 빠진 칸 · 남는 칸이 하나라도 다르면 실패)
    assert COMMAND_ADAPTER.dump_python(command, mode="json") == example


@pytest.mark.parametrize("name", examples("result"))
def test_result_example_round_trips(name):
    example = load(name)

    result = RESULT_ADAPTER.validate_python(example)

    assert RESULT_ADAPTER.dump_python(result, mode="json") == example


@pytest.mark.parametrize("name", examples("command") + examples("result"))
def test_example_file_name_matches_type(name):
    # 파일 이름의 두 번째 부분(lookup-product) = type(LOOKUP_PRODUCT)
    assert load(name)["type"] == name.split(".")[1].upper().replace("-", "_")


# ---------- 명령 ----------


def line(drop: str | None = None, **changes) -> dict:
    """예시 주문의 첫 품목 줄(승인 범위가 다 들어 있음)에서 칸 하나만 바꾸거나 뺀다."""
    base = {**load("command.place-order.json")["payload"]["items"][0], **changes}
    base.pop(drop, None)
    return base


def place_order(**payload_changes) -> dict:
    body = load("command.place-order.json")
    body["payload"].update(payload_changes)
    return body


@pytest.mark.parametrize("field", ["executionId", "approvalId", "items", "maxTotalAmount"])
def test_place_order_needs_execution_approval_items_and_amount(field):
    body = place_order()
    del body["payload"][field]

    with pytest.raises(ValidationError):
        COMMAND_ADAPTER.validate_python(body)


@pytest.mark.parametrize("field", ["sellerName", "deliverBy"])
def test_order_line_needs_approved_seller_and_delivery_deadline(field):
    # 주문 직전에 승인 범위(판매자 · 배송 조건)와 비교하려면 명령에 들어 있어야 한다
    body = place_order(items=[line(drop=field)])

    with pytest.raises(ValidationError):
        COMMAND_ADAPTER.validate_python(body)


@pytest.mark.parametrize(
    "changes",
    [
        {"sellerName": ""},
        {"sellerName": "   "},                                   # 공백만
        {"sellerName": "가" * 101},
        {"deliverBy": "2026-12-32"},
        {"deliverBy": None},
        {"deliverBy": 0},                                       # 숫자를 1970-01-01 로 바꿔 읽지 않는다
        {"deliverBy": 1796169600},                              # 초 단위 시각도
        {"deliverBy": "2026-12-02T00:00:00Z"},                # 시각 문자열도
    ],
)
def test_order_line_seller_and_deadline_must_be_real_values(changes):
    body = place_order(items=[line(**changes)])

    with pytest.raises(ValidationError):
        COMMAND_ADAPTER.validate_python(body)


@pytest.mark.parametrize(
    "changes",
    [
        {"items": []},                                                                   # 품목 없음
        {"items": [line(qty=0)]},                                                       # 수량 0
        {"items": [line(qty=-1)]},                                                      # 수량 음수
        {"items": [line(qty=1.5)]},                                                     # 수량 소수
        {"items": [line(drop="optionId")]},                                             # 옵션 없음
        {"items": [line(), line()]},                                                    # 같은 상품 · 옵션 두 번
        {"maxTotalAmount": 0},                                                           # 승인 금액 0
    ],
)
def test_invalid_place_order_is_rejected(changes):
    with pytest.raises(ValidationError):
        COMMAND_ADAPTER.validate_python(place_order(**changes))


def test_smallest_valid_place_order():
    body = place_order(items=[line()], maxTotalAmount=1)

    command = COMMAND_ADAPTER.validate_python(body)

    assert isinstance(command, PlaceOrderCommand)
    assert command.payload.max_total_amount == 1


def test_lookup_command_cannot_carry_order_payload():
    # 조회 명령에 주문 내용을 실어 최종 주문처럼 쓰지 못한다 (type 마다 payload 모양이 정해져 있다)
    body = load("command.lookup-product.json")
    body["payload"] = place_order()["payload"]

    with pytest.raises(ValidationError):
        COMMAND_ADAPTER.validate_python(body)


def test_unknown_command_type_is_rejected():
    body = load("command.lookup-product.json")
    body["type"] = "CLICK"

    with pytest.raises(ValidationError):
        COMMAND_ADAPTER.validate_python(body)


def test_expires_at_must_be_after_issued_at():
    body = load("command.lookup-product.json")
    body["expiresAt"] = body["issuedAt"]

    with pytest.raises(ValidationError):
        COMMAND_ADAPTER.validate_python(body)


def test_command_is_expired_from_expires_at():
    command = COMMAND_ADAPTER.validate_python(load("command.lookup-product.json"))
    expires_at = command.expires_at

    assert not command.is_expired(expires_at - timedelta(seconds=1))
    assert command.is_expired(expires_at)


# ---------- 결과 ----------


def result(name: str, **changes) -> dict:
    body = load(name)
    body.update(changes)
    return body


def test_out_of_stock_is_succeeded_lookup_not_failure():
    # 품절은 조회에 성공한 결과다. 로그인 · 조회 오류(NEEDS_AUTH · FAILED)와 구분된다
    body = load("result.lookup-product.succeeded.json")
    body["data"]["inStock"] = False
    body["data"]["expectedDeliveryDate"] = None

    parsed = RESULT_ADAPTER.validate_python(body)

    assert isinstance(parsed, LookupProductResult)
    assert parsed.status == ResultStatus.SUCCEEDED
    assert parsed.data.in_stock is False


@pytest.mark.parametrize(
    "name, changes",
    [
        ("result.lookup-product.succeeded.json", {"errorCode": "LOOKUP_ERROR"}),            # 성공인데 오류 코드
        ("result.lookup-product.succeeded.json", {"data": None}),                           # 성공인데 data 없음
        ("result.list-orders.needs-auth.json", {"errorCode": "LOOKUP_ERROR"}),              # 인증 대기에 조회 오류 코드
        ("result.list-orders.needs-auth.json", {"errorCode": None}),                        # 인증 대기에 이유 없음
        ("result.list-orders.needs-auth.json", {"data": {"orders": []}}),                   # 인증 대기인데 data
        ("result.list-orders.needs-auth.json", {"status": "UNKNOWN", "errorCode": "RESPONSE_LOST"}),  # 조회에 UNKNOWN
        ("result.place-order.unknown.json", {"errorCode": "SESSION_EXPIRED"}),              # 결과 불명에 인증 코드
        ("result.place-order.unknown.json", {"status": "FAILED", "errorCode": "RESPONSE_LOST"}),  # 응답 유실을 실패로 단정
    ],
)
def test_status_and_error_code_must_match(name, changes):
    with pytest.raises(ValidationError):
        RESULT_ADAPTER.validate_python(result(name, **changes))


def test_partial_order_is_succeeded_with_item_status():
    parsed = RESULT_ADAPTER.validate_python(load("result.place-order.partial.json"))

    assert isinstance(parsed, PlaceOrderResult)
    assert [i.status for i in parsed.data.items] == ["ORDERED", "FAILED"]


def test_unpaid_order_cannot_be_succeeded():
    # 주문번호가 있어도 결제 완료가 확인되지 않으면 SUCCEEDED 가 아니다 → UNKNOWN(PAYMENT_PENDING)
    body = load("result.place-order.partial.json")
    body["data"].update(orderStatus="PROCESSING", paymentStatus="PENDING", paidAmount=None)

    with pytest.raises(ValidationError):
        RESULT_ADAPTER.validate_python(body)

    body.update(status="UNKNOWN", errorCode="PAYMENT_PENDING")
    assert RESULT_ADAPTER.validate_python(body).status == ResultStatus.UNKNOWN


@pytest.mark.parametrize(
    "payment_status, paid_amount",
    [("PAID", None), ("PENDING", 26000)],
)
def test_paid_amount_only_when_paid(payment_status, paid_amount):
    order = copy.deepcopy(load("result.place-order.partial.json")["data"])
    order.update(paymentStatus=payment_status, paidAmount=paid_amount)

    with pytest.raises(ValidationError):
        Order.model_validate(order)


def test_zero_paid_amount_is_allowed_when_paid():
    order = copy.deepcopy(load("result.place-order.partial.json")["data"])
    order["paidAmount"] = 0                                       # 쿠폰 등으로 0원 결제

    assert Order.model_validate(order).paid_amount == 0


def test_result_type_must_be_known():
    body = load("result.place-order.unknown.json")
    body["type"] = CommandType.PLACE_ORDER.value.lower()

    with pytest.raises(ValidationError):
        RESULT_ADAPTER.validate_python(body)


def test_finished_at_needs_offset():
    body = load("result.place-order.unknown.json")
    body["finishedAt"] = datetime(2026, 11, 30, 10, 5).isoformat()   # 오프셋 없는 시각

    with pytest.raises(ValidationError):
        RESULT_ADAPTER.validate_python(body)


# ---------- 목업 쇼핑몰 응답 = 결과 data 모양 ----------

MOCK_SHOP = Path(__file__).resolve().parents[2] / "mock" / "mappings" / "shop.json"
# 목업이 주문된 품목을 돌려주는 모양 그대로 (reason 칸 없음)
ORDERED_ITEM = '{"productId":"P-1001","optionId":"OPT-WHOLE","qty":1,"status":"ORDERED"}'


def mock_shop_bodies() -> list[tuple[str, str, dict]]:
    """목업 쇼핑몰의 성공 응답 본문. 시각 템플릿은 예시 값으로 바꾸고, 요청을 그대로 돌려주는 본문은 뺀다."""
    found = []
    for mapping in json.loads(MOCK_SHOP.read_text(encoding="utf-8"))["mappings"]:
        response, request = mapping["response"], mapping["request"]
        if not 200 <= response.get("status", 0) < 300:
            continue
        body = response.get("jsonBody") or response.get("body")
        if isinstance(body, str):
            # 요청 값을 돌려주는 칸: 정상 주문의 품목 · 결제 금액은 예시 주문 한 줄로, 그 밖(검색어)은 문자열로
            body = re.sub(r"\{\{#each .*?\{\{/each\}\}", ORDERED_ITEM, body)
            body = body.replace("{{{toJson (jsonPath request.body '$.checkoutTotalAmount')}}}", "26000")
            body = re.sub(r"\{\{\{[^}]*\}\}\}", '"x"', body)
            body = re.sub(r"\{\{now [^}]*format='yyyy-MM-dd'\}\}", "2026-12-01", body)
            body = re.sub(r"\{\{now[^}]*\}\}", "2026-11-30T01:00:00Z", body)
            body = re.sub(r"\{\{[^}]*\}\}", "x", body)
            body = json.loads(body)
        path = request.get("urlPath") or request.get("urlPathPattern")
        found.append((request["method"], path, body))
    return found


def data_model_for(method: str, path: str):
    if method == "GET" and path.startswith("/shop/v1/products/"):
        return Product
    if method == "GET" and path == "/shop/v1/products":
        return ProductSearch
    if method == "POST" and path == "/shop/v1/orders":
        return Order
    if method == "GET" and path == "/shop/v1/orders":
        return OrderList
    raise AssertionError(f"모르는 목업 경로: {method} {path}")


@pytest.mark.parametrize("method, path, body", mock_shop_bodies())
def test_mock_shop_response_is_valid_result_data(method, path, body):
    # 실행기는 쇼핑몰에서 읽은 내용을 그대로 data 에 담는다. 목업과 계약이 어긋나면 여기서 실패한다
    data_model_for(method, path).model_validate(body)


def test_mock_shop_covers_every_data_model():
    models = {data_model_for(method, path) for method, path, _ in mock_shop_bodies()}

    assert models == {Product, ProductSearch, Order, OrderList}


def test_ordered_item_without_reason_is_read_as_null():
    item = OrderedItem.model_validate({"productId": "P-1001", "optionId": "OPT-WHOLE", "qty": 1, "status": "ORDERED"})

    assert item.model_dump(mode="json")["reason"] is None              # 내보낼 때는 키가 항상 있다


# ---------- 숫자는 정수만 ----------


@pytest.mark.parametrize("qty", ["2", True, 2.0])
def test_order_qty_must_be_real_integer(qty):
    with pytest.raises(ValidationError):
        COMMAND_ADAPTER.validate_python(place_order(items=[line(qty=qty)]))


@pytest.mark.parametrize("field, value", [("maxTotalAmount", 52000.0), ("executionId", "501"), ("approvalId", True)])
def test_order_ids_and_amount_must_be_real_integer(field, value):
    with pytest.raises(ValidationError):
        COMMAND_ADAPTER.validate_python(place_order(**{field: value}))


def test_result_money_must_be_real_integer():
    body = load("result.lookup-product.succeeded.json")
    body["data"]["price"] = "23000"

    with pytest.raises(ValidationError):
        RESULT_ADAPTER.validate_python(body)


# ---------- 결과 규칙 더 ----------


@pytest.mark.parametrize(
    "type_, error_code",
    [
        ("LIST_ORDERS", "SCOPE_MISMATCH"),          # 승인 범위 검사는 주문에만
        ("LIST_ORDERS", "PRODUCT_NOT_FOUND"),       # 주문 내역 조회에는 상품이 없다
        ("SEARCH_PRODUCTS", "PRODUCT_NOT_FOUND"),   # 검색 결과 0건은 실패가 아니라 빈 목록
        ("LOOKUP_PRODUCT", "SCOPE_MISMATCH"),
    ],
)
def test_error_code_must_fit_command_type(type_, error_code):
    body = result("result.list-orders.needs-auth.json", type=type_, status="FAILED", errorCode=error_code)

    with pytest.raises(ValidationError):
        RESULT_ADAPTER.validate_python(body)


def test_scope_mismatch_is_allowed_for_place_order():
    body = result("result.place-order.unknown.json", status="FAILED", errorCode="SCOPE_MISMATCH")

    assert RESULT_ADAPTER.validate_python(body).error_code == "SCOPE_MISMATCH"


def pending_order() -> dict:
    order = copy.deepcopy(load("result.place-order.partial.json")["data"])
    order.update(orderStatus="PROCESSING", paymentStatus="PENDING", paidAmount=None, items=[])
    return order


@pytest.mark.parametrize(
    "error_code, data",
    [
        ("PAYMENT_PENDING", None),                                          # 결제 확인 중인데 주문 정보 없음
        ("PAYMENT_PENDING", load("result.place-order.partial.json")["data"]),  # 이미 결제 완료(PAID)인 주문
        ("RESPONSE_LOST", pending_order()),                                 # 응답을 못 받았는데 주문 정보가 있음
    ],
)
def test_unknown_data_must_match_error_code(error_code, data):
    body = result("result.place-order.unknown.json", errorCode=error_code, data=data)

    with pytest.raises(ValidationError):
        RESULT_ADAPTER.validate_python(body)


def test_payment_pending_with_pending_order_is_unknown():
    body = result("result.place-order.unknown.json", errorCode="PAYMENT_PENDING", data=pending_order())

    assert RESULT_ADAPTER.validate_python(body).data.order_no == "ORD-PARTIAL01"


def item(status: str, reason: str | None = None) -> dict:
    return {"productId": "P-1001", "optionId": "OPT-WHOLE", "qty": 1, "status": status, "reason": reason}


@pytest.mark.parametrize(
    "order_status, items",
    [
        ("ORDERED", [item("ORDERED"), item("FAILED", "OUT_OF_STOCK")]),      # 다 주문됐다면서 실패 품목
        ("ORDERED", []),                                                      # 주문됐다면서 품목 없음
        ("PARTIALLY_ORDERED", [item("ORDERED")]),                             # 일부만이라면서 다 주문됨
        ("PARTIALLY_ORDERED", [item("FAILED", "OUT_OF_STOCK")]),              # 일부만이라면서 다 실패
    ],
)
def test_order_status_must_match_item_statuses(order_status, items):
    order = copy.deepcopy(load("result.place-order.partial.json")["data"])
    order.update(orderStatus=order_status, items=items)

    with pytest.raises(ValidationError):
        Order.model_validate(order)


@pytest.mark.parametrize("status, reason", [("FAILED", None), ("ORDERED", "OUT_OF_STOCK")])
def test_reason_only_for_failed_item(status, reason):
    with pytest.raises(ValidationError):
        OrderedItem.model_validate(item(status, reason))


@pytest.mark.parametrize("in_stock, delivery_date", [(False, "2026-12-01"), (True, None)])
def test_delivery_date_only_when_in_stock(in_stock, delivery_date):
    product = copy.deepcopy(load("result.lookup-product.succeeded.json")["data"])
    product.update(inStock=in_stock, expectedDeliveryDate=delivery_date)

    with pytest.raises(ValidationError):
        Product.model_validate(product)


def test_is_expired_rejects_time_without_zone_and_defaults_to_now():
    command = COMMAND_ADAPTER.validate_python(load("command.lookup-product.json"))

    with pytest.raises(ValueError):
        command.is_expired(datetime(2026, 11, 30, 10, 0))                  # 시간대 없는 시각
    assert command.is_expired() is (datetime.now(UTC) >= command.expires_at)


def test_result_base_alone_gives_validation_error_not_crash():
    with pytest.raises(ValidationError):
        ResultBase.model_validate(result("result.place-order.unknown.json", status="FAILED", errorCode="SCOPE_MISMATCH"))


# ---------- 주문서 만들기 (CREATE_CHECKOUT, #457) ----------


def checkout_line(drop: str | None = None, **changes) -> dict:
    base = {**load("command.create-checkout.json")["payload"]["items"][0], **changes}
    base.pop(drop, None)
    return base


def create_checkout(**payload_changes) -> dict:
    body = load("command.create-checkout.json")
    body["payload"].update(payload_changes)
    return body


def failed_checkout(error_code: str) -> dict:
    return result("result.create-checkout.succeeded.json", status="FAILED", errorCode=error_code, data=None)


def test_checkout_lines_carry_their_own_approval():
    # 주문 대기에 여러 승인이 모이므로 승인은 줄마다 단다
    command = COMMAND_ADAPTER.validate_python(load("command.create-checkout.json"))

    assert isinstance(command, CreateCheckoutCommand)
    assert [i.approval_id for i in command.payload.items] == [301, 305]


@pytest.mark.parametrize(
    "changes",
    [
        {"items": [checkout_line(drop="approvalId")]},                       # 줄에 승인 없음
        {"items": [checkout_line(approvalId=0)]},
        {"items": [checkout_line(approvalId=True)]},                         # 정수만
        {"items": [checkout_line(drop="sellerName")]},                       # 승인 범위 대조 재료
        {"items": [checkout_line(drop="deliverBy")]},
        {"items": []},
        {"items": [checkout_line(), checkout_line(approvalId=305)]},         # 같은 상품 · 옵션 두 줄 (승인이 달라도)
        {"maxTotalAmount": 0},
    ],
)
def test_invalid_create_checkout_is_rejected(changes):
    with pytest.raises(ValidationError):
        COMMAND_ADAPTER.validate_python(create_checkout(**changes))


def test_create_checkout_needs_execution_id():
    body = create_checkout()
    del body["payload"]["executionId"]

    with pytest.raises(ValidationError):
        COMMAND_ADAPTER.validate_python(body)


def test_checkout_result_excludes_out_of_stock_line():
    parsed = RESULT_ADAPTER.validate_python(load("result.create-checkout.succeeded.json"))

    assert isinstance(parsed, CreateCheckoutResult)
    assert [(i.product_id, i.status, i.reason) for i in parsed.data.items] == [
        ("P-1001", "INCLUDED", None),
        ("P-1002", "EXCLUDED", "OUT_OF_STOCK"),
    ]


def test_checkout_needs_an_included_line():
    # 하나도 담지 못했으면 주문서가 아니다 (FAILED 로 돌려준다)
    checkout = copy.deepcopy(load("result.create-checkout.succeeded.json")["data"])
    checkout["items"] = [checkout_item("EXCLUDED", "OUT_OF_STOCK")]

    with pytest.raises(ValidationError):
        Checkout.model_validate(checkout)


def checkout_item(status: str, reason: str | None = None) -> dict:
    return {"productId": "P-1001", "optionId": "OPT-WHOLE", "qty": 1, "status": status, "reason": reason}


@pytest.mark.parametrize("status, reason", [("EXCLUDED", None), ("INCLUDED", "OUT_OF_STOCK")])
def test_reason_only_for_excluded_checkout_line(status, reason):
    with pytest.raises(ValidationError):
        CheckoutItem.model_validate(checkout_item(status, reason))


@pytest.mark.parametrize(
    "url",
    ["", "mall-a.example.com/checkout/CK-8F21", "javascript:alert(1)", "https://mall-a.example.com/check out"],
)
def test_checkout_url_must_be_http_link(url):
    checkout = copy.deepcopy(load("result.create-checkout.succeeded.json")["data"])
    checkout["checkoutUrl"] = url

    with pytest.raises(ValidationError):
        Checkout.model_validate(checkout)


def test_checkout_url_is_kept_as_given():
    # URL 타입처럼 끝에 '/' 를 붙이지 않는다 (사장님에게 보내는 링크가 바뀌지 않게)
    checkout = Checkout.model_validate(load("result.create-checkout.succeeded.json")["data"])

    assert checkout.checkout_url == "https://mall-a.example.com/checkout/CK-8F21"


@pytest.mark.parametrize(
    "status, error_code",
    [("UNKNOWN", "RESPONSE_LOST"), ("UNKNOWN", "PAYMENT_PENDING")],
)
def test_create_checkout_has_no_unknown_result(status, error_code):
    # 실행기는 결제하지 않으므로 "돈이 나갔는지 모름"이 없다
    body = result("result.create-checkout.succeeded.json", status=status, errorCode=error_code, data=None)

    with pytest.raises(ValidationError):
        RESULT_ADAPTER.validate_python(body)


@pytest.mark.parametrize("error_code", ["SCOPE_MISMATCH", "PRODUCT_NOT_FOUND", "STEP_LIMIT", "EXPIRED"])
def test_create_checkout_failures(error_code):
    assert RESULT_ADAPTER.validate_python(failed_checkout(error_code)).error_code == error_code


@pytest.mark.parametrize(
    "type_, allowed",
    [("LOOKUP_PRODUCT", True), ("SEARCH_PRODUCTS", True), ("CREATE_CHECKOUT", True), ("LIST_ORDERS", False)],
)
def test_step_limit_only_for_ai_browser_commands(type_, allowed):
    # 상품 확인 · 검색 · 주문서 만들기는 AI 가 브라우저를 조작한다. 주문 내역 확인은 고정 코드다
    body = result("result.list-orders.needs-auth.json", type=type_, status="FAILED", errorCode="STEP_LIMIT")

    if allowed:
        assert RESULT_ADAPTER.validate_python(body).error_code == "STEP_LIMIT"
    else:
        with pytest.raises(ValidationError):
            RESULT_ADAPTER.validate_python(body)


def test_step_limit_is_a_failure_not_auth_wait():
    body = result("result.list-orders.needs-auth.json", type="CREATE_CHECKOUT", errorCode="STEP_LIMIT")

    with pytest.raises(ValidationError):
        RESULT_ADAPTER.validate_python(body)                           # NEEDS_AUTH 에 STEP_LIMIT


def test_paid_order_points_to_its_checkout():
    parsed = RESULT_ADAPTER.validate_python(load("result.list-orders.paid.json"))

    paid = parsed.data.orders[0]
    assert (paid.checkout_id, paid.payment_status, paid.paid_amount) == ("CK-8F21", "PAID", 26000)


def test_order_without_checkout_id_is_read_as_null():
    # 목업 쇼핑몰 주문에는 checkoutId 칸이 없다
    order = copy.deepcopy(load("result.list-orders.paid.json")["data"]["orders"][0])
    del order["checkoutId"]

    parsed = Order.model_validate(order)

    assert parsed.checkout_id is None
    assert parsed.model_dump(mode="json")["checkoutId"] is None        # 내보낼 때는 키가 항상 있다


def test_lookup_command_cannot_carry_checkout_payload():
    body = load("command.lookup-product.json")
    body["payload"] = create_checkout()["payload"]

    with pytest.raises(ValidationError):
        COMMAND_ADAPTER.validate_python(body)
