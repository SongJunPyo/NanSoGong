"""실행기 주문서 대조: 승인 범위와 주문서 비교 (#462, contracts/executor/README.md CREATE_CHECKOUT)."""

import json
from datetime import date, timedelta
from pathlib import Path

import pytest
from pydantic import ValidationError

from app.models.executor import COMMAND_ADAPTER, CreateCheckoutPayload
from executor.scope_check import ReadCheckout, ScopeIssue, ScopeIssueCode, check_scope

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "executor"
COMMAND = json.loads((CONTRACTS / "command.create-checkout.json").read_text(encoding="utf-8"))
RESULT = json.loads((CONTRACTS / "result.create-checkout.succeeded.json").read_text(encoding="utf-8"))

# 계약 예시의 승인 범위: 원두(P-1001 · 홀빈) 1개 + 우유(P-1002 · 기본) 1개, 도착 기한 12월 2일, 금액 상한 52,000원
PAYLOAD = COMMAND_ADAPTER.validate_python(COMMAND).payload
BEANS = ("P-1001", "OPT-WHOLE")
MILK = ("P-1002", "OPT-DEFAULT")
SELLERS = {BEANS: "가나다 커피", MILK: "가나다 유업"}
DELIVER_BY = date(2026, 12, 2)
MAX_TOTAL = 52000
DAY = timedelta(days=1)


def line(key, **changes) -> dict:
    """주문서 화면의 한 줄. 기본은 승인한 그대로(수량 1, 승인한 판매자, 기한 하루 전 도착)."""
    return {"productId": key[0], "optionId": key[1], "qty": 1, "sellerName": SELLERS.get(key, "모르는 판매자"),
            "expectedDeliveryDate": (DELIVER_BY - DAY).isoformat()} | changes


def read(lines=None, **changes) -> ReadCheckout:
    """주문서 화면에서 읽은 값. 기본은 두 품목이 모두 담긴 49,000원 주문서 (계약 예시 결과의 번호 · 링크 · 만료 시각)."""
    data = RESULT["data"]
    return ReadCheckout.model_validate(
        {"checkoutId": data["checkoutId"], "checkoutUrl": data["checkoutUrl"], "checkoutExpiresAt": data["checkoutExpiresAt"],
         "totalAmount": 49000, "shippingFee": 0, "lines": [line(BEANS), line(MILK)] if lines is None else lines} | changes
    )


def payload(**item_changes) -> CreateCheckoutPayload:
    """승인 범위의 모든 줄을 바꾼다 (예: qty=2)."""
    changed = json.loads(json.dumps(COMMAND["payload"]))
    for item in changed["items"]:
        item.update(item_changes)
    return CreateCheckoutPayload.model_validate(changed)


def codes(check) -> list[ScopeIssueCode]:
    return [issue.code for issue in check.issues]


# ---------- 같다 ----------


def test_matching_checkout_passes():
    check = check_scope(PAYLOAD, read())

    assert check.matched and check.issues == ()
    checkout = check.checkout
    assert (checkout.checkout_id, checkout.checkout_url) == (RESULT["data"]["checkoutId"], RESULT["data"]["checkoutUrl"])
    assert (checkout.total_amount, checkout.shipping_fee) == (49000, 0)
    assert [(i.product_id, i.option_id, i.qty, i.status, i.reason) for i in checkout.items] == [
        (*BEANS, 1, "INCLUDED", None), (*MILK, 1, "INCLUDED", None)]


def test_sold_out_item_is_excluded_like_contract_example():
    # 우유는 품절이라 담지 못했다. 고정 코드가 상품 화면에서 품절을 확인했다
    check = check_scope(PAYLOAD, read([line(BEANS)], totalAmount=26000, shippingFee=3000), sold_out={MILK})

    assert check.matched
    assert check.checkout.model_dump(mode="json") == RESULT["data"]        # 계약 예시 결과와 같은 모양


def test_result_items_follow_command_order():
    check = check_scope(PAYLOAD, read([line(MILK), line(BEANS)]))            # 화면 순서가 달라도 명령 순서로 낸다

    assert [(i.product_id, i.option_id) for i in check.checkout.items] == [BEANS, MILK]


def test_seller_name_ignores_surrounding_spaces():
    assert check_scope(PAYLOAD, read([line(BEANS, sellerName="  가나다 커피 "), line(MILK)])).matched


# ---------- 경계값: 금액 · 도착일 · 수량 ----------


@pytest.mark.parametrize(("total", "matched"), [(MAX_TOTAL - 1, True), (MAX_TOTAL, True), (MAX_TOTAL + 1, False)])
def test_total_up_to_limit_passes(total, matched):
    check = check_scope(PAYLOAD, read(totalAmount=total))

    assert check.matched == matched
    if not matched:
        assert check.issues == (ScopeIssue(ScopeIssueCode.TOTAL_EXCEEDED),) and check.checkout is None


@pytest.mark.parametrize(("arrival", "matched"), [(DELIVER_BY - DAY, True), (DELIVER_BY, True), (DELIVER_BY + DAY, False)])
def test_arrival_up_to_deadline_passes(arrival, matched):
    check = check_scope(PAYLOAD, read([line(BEANS, expectedDeliveryDate=arrival.isoformat()), line(MILK)]))

    assert check.matched == matched
    if not matched:
        assert check.issues == (ScopeIssue(ScopeIssueCode.ARRIVAL_LATE, *BEANS),)


def test_unknown_arrival_is_late():
    check = check_scope(PAYLOAD, read([line(BEANS), line(MILK, expectedDeliveryDate=None)]))

    assert check.issues == (ScopeIssue(ScopeIssueCode.ARRIVAL_LATE, *MILK),)


@pytest.mark.parametrize("qty", [1, 3])
def test_qty_must_be_exactly_approved(qty):
    two_each = payload(qty=2)
    assert check_scope(two_each, read([line(BEANS, qty=2), line(MILK, qty=2)])).matched

    check = check_scope(two_each, read([line(BEANS, qty=qty), line(MILK, qty=2)]))    # 하나 적어도, 하나 많아도

    assert check.issues == (ScopeIssue(ScopeIssueCode.QTY_CHANGED, *BEANS),)


# ---------- 다르다 ----------


def test_seller_changed():
    check = check_scope(PAYLOAD, read([line(BEANS, sellerName="다른 커피"), line(MILK)]))

    assert check.issues == (ScopeIssue(ScopeIssueCode.SELLER_CHANGED, *BEANS),)


def test_unapproved_product_in_checkout():
    check = check_scope(PAYLOAD, read([line(BEANS), line(MILK), line(("P-9999", "OPT-DEFAULT"), sellerName="모르는 곳")]))

    assert check.issues == (ScopeIssue(ScopeIssueCode.UNAPPROVED_ITEM, "P-9999", "OPT-DEFAULT"),)


def test_other_option_of_approved_product_is_unapproved():
    ground = ("P-1001", "OPT-GROUND")                       # 같은 원두의 다른 옵션(분쇄)
    check = check_scope(PAYLOAD, read([line(ground, sellerName="가나다 커피"), line(MILK)]))

    assert set(check.issues) == {ScopeIssue(ScopeIssueCode.UNAPPROVED_ITEM, *ground),
                                 ScopeIssue(ScopeIssueCode.MISSING_ITEM, *BEANS)}


def test_duplicate_line():
    check = check_scope(PAYLOAD, read([line(BEANS), line(BEANS), line(MILK)]))

    assert check.issues == (ScopeIssue(ScopeIssueCode.DUPLICATE_ITEM, *BEANS),)


def test_missing_item_without_sold_out_check_is_mismatch():
    # AI 가 우유를 담지 않았는데 품절을 확인한 적이 없다 → 품절로 보고하지 않는다
    check = check_scope(PAYLOAD, read([line(BEANS)]))

    assert check.issues == (ScopeIssue(ScopeIssueCode.MISSING_ITEM, *MILK),)
    assert check.checkout is None


def test_sold_out_does_not_excuse_other_missing_item():
    check = check_scope(PAYLOAD, read([]), sold_out={MILK})

    assert set(check.issues) == {ScopeIssue(ScopeIssueCode.MISSING_ITEM, *BEANS), ScopeIssue(ScopeIssueCode.NOTHING_INCLUDED)}


def test_all_sold_out_is_mismatch():
    check = check_scope(PAYLOAD, read([], totalAmount=0), sold_out={BEANS, MILK})

    assert check.issues == (ScopeIssue(ScopeIssueCode.NOTHING_INCLUDED),)


def test_item_in_checkout_is_compared_even_if_reported_sold_out():
    # 품절이라고 확인했더라도 주문서에 담겨 있으면 주문서를 믿고 비교한다
    check = check_scope(PAYLOAD, read([line(BEANS), line(MILK, sellerName="다른 유업")]), sold_out={MILK})

    assert check.issues == (ScopeIssue(ScopeIssueCode.SELLER_CHANGED, *MILK),)


def test_all_issues_are_reported_together():
    check = check_scope(
        PAYLOAD,
        read([line(BEANS, qty=2, sellerName="다른 커피", expectedDeliveryDate=(DELIVER_BY + DAY).isoformat())],
             totalAmount=MAX_TOTAL + 1),
    )

    assert codes(check) == [ScopeIssueCode.QTY_CHANGED, ScopeIssueCode.SELLER_CHANGED, ScopeIssueCode.ARRIVAL_LATE,
                            ScopeIssueCode.MISSING_ITEM, ScopeIssueCode.TOTAL_EXCEEDED]
    assert not check.matched and check.checkout is None


# ---------- 화면에서 읽은 값 검사 ----------


@pytest.mark.parametrize("bad_line", [
    {"qty": 0},                                             # 수량은 1 이상
    {"qty": "2"},                                           # 글자를 숫자로 바꿔 읽지 않는다
    {"qty": 2.0},
    {"productId": ""},
    {"optionId": ""},
    {"expectedDeliveryDate": "12월 1일"},                   # 날짜는 YYYY-MM-DD 만
])
def test_read_line_rejects_bad_values(bad_line):
    with pytest.raises(ValidationError):
        read([line(BEANS, **bad_line)])


@pytest.mark.parametrize("bad", [
    {"totalAmount": -1},
    {"totalAmount": "49000"},
    {"totalAmount": 1000, "shippingFee": 3000},             # 배송비가 최종 금액보다 크다
    {"checkoutUrl": "javascript:alert(1)"},
    {"checkoutId": ""},
    {"checkoutExpiresAt": "2026-11-30T10:35:21"},           # 시간대가 없다
])
def test_read_checkout_rejects_bad_values(bad):
    with pytest.raises(ValidationError):
        read(**bad)
