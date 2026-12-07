"""주문서 대조 (#462, #457 결정 7). AI 가 [주문하기]로 만든 주문서를 실행기 고정 코드가 승인 범위와 비교한다.

contracts/executor/README.md 의 CREATE_CHECKOUT 규칙을 따른다. AI 가 말한 값은 쓰지 않는다.
- 입력: 명령의 승인 범위(payload), 주문서 화면에서 읽은 값(ReadCheckout), 고정 코드가 상품 화면에서 품절을 확인한 품목(sold_out)
- 출력: 같으면 Spring 에 보낼 주문서(Checkout), 다르면 이유 목록 → 결과는 FAILED · SCOPE_MISMATCH 이고 링크를 보내지 않는다
화면에서 값을 읽는 코드는 따로 있다. 여기는 값만 받아 판정한다 (브라우저 없이 테스트한다).

모르는 것은 통과시키지 않는다.
- 승인한 품목이 주문서에 없으면 품절을 확인한 것만 EXCLUDED 로 둔다. 확인하지 못했으면 다른 것으로 본다 (AI 가 빠뜨린 품목을 품절로 보고하지 않는다)
- 담긴 품목의 도착 예정일을 읽지 못했으면 늦은 것으로 본다 (Spring 의 보내기 직전 대조와 같다)
- 같은 상품 · 옵션 줄이 두 번 있으면 다른 것으로 본다
- 담긴 품목이 하나도 없으면 다른 것으로 본다 (tests/fake_executor.py 와 같다)

이유 목록은 실행기 로그용이다. 계약의 결과에는 이유를 실을 칸이 없다 (data 가 null).
🚨 한계: 그래서 Spring 은 어느 품목이 달랐는지 알 수 없다. 결과에 싣는 방법은 발주 실행(#408) 계약에서 정한다.
"""

from collections.abc import Collection
from dataclasses import dataclass
from enum import StrEnum

from pydantic import AwareDatetime, Field, model_validator

from app.models.base import CamelModel
from app.models.executor import CalendarDate, Checkout, CheckoutUrl, Count, CreateCheckoutPayload, Won

ItemKey = tuple[str, str]                       # (productId, optionId)
OUT_OF_STOCK = "OUT_OF_STOCK"                   # EXCLUDED 줄의 이유


class ReadLine(CamelModel):
    """주문서 화면의 상품 한 줄. 화면에서 읽은 그대로다."""

    product_id: str = Field(min_length=1)
    option_id: str = Field(min_length=1)
    qty: Count
    seller_name: str                            # 비교할 때 앞뒤 공백을 뺀다
    expected_delivery_date: CalendarDate | None  # 한국 날짜. 읽지 못했으면 None


class ReadCheckout(CamelModel):
    """주문서 화면에서 읽은 값. 주문자명 · 배송지는 읽지 않는다 (docs/rules/ai.md 인증 · 입력 데이터)."""

    checkout_id: str = Field(min_length=1)
    checkout_url: CheckoutUrl                   # 사장님에게 보낼 링크
    checkout_expires_at: AwareDatetime
    total_amount: Won                           # 최종 금액 (담긴 상품 + 배송비)
    shipping_fee: Won
    lines: list[ReadLine]

    @model_validator(mode="after")
    def check_amounts(self) -> "ReadCheckout":
        if self.shipping_fee > self.total_amount:
            raise ValueError("배송비가 최종 금액보다 클 수 없습니다 (화면을 잘못 읽었다)")
        return self


class ScopeIssueCode(StrEnum):
    UNAPPROVED_ITEM = "UNAPPROVED_ITEM"         # 주문서에 승인하지 않은 상품 · 옵션이 있다
    DUPLICATE_ITEM = "DUPLICATE_ITEM"           # 같은 상품 · 옵션 줄이 두 번 있다
    MISSING_ITEM = "MISSING_ITEM"               # 승인한 품목이 주문서에 없고 품절 확인도 안 됐다
    QTY_CHANGED = "QTY_CHANGED"                 # 수량이 다르다 (많아도 적어도)
    SELLER_CHANGED = "SELLER_CHANGED"           # 판매자 이름이 다르다
    ARRIVAL_LATE = "ARRIVAL_LATE"               # 도착 예정일이 승인한 기한보다 늦거나 모른다
    TOTAL_EXCEEDED = "TOTAL_EXCEEDED"           # 최종 금액이 상한을 넘는다
    NOTHING_INCLUDED = "NOTHING_INCLUDED"       # 승인한 품목이 하나도 담기지 않았다


@dataclass(frozen=True)
class ScopeIssue:
    code: ScopeIssueCode
    product_id: str | None = None               # 주문서 전체의 문제(금액 · 담긴 품목 없음)면 None
    option_id: str | None = None


@dataclass(frozen=True)
class ScopeCheck:
    checkout: Checkout | None                   # 같으면 결과 data, 다르면 None
    issues: tuple[ScopeIssue, ...]

    @property
    def matched(self) -> bool:
        return not self.issues


def check_scope(payload: CreateCheckoutPayload, read: ReadCheckout, sold_out: Collection[ItemKey] = ()) -> ScopeCheck:
    """주문서가 승인 범위 안인지 본다. sold_out 은 고정 코드가 상품 화면에서 품절을 확인한 품목이다."""
    approved = {(line.product_id, line.option_id): line for line in payload.items}
    included: set[ItemKey] = set()
    issues: list[ScopeIssue] = []

    for line in read.lines:
        key = (line.product_id, line.option_id)
        want = approved.get(key)
        if want is None:
            issues.append(ScopeIssue(ScopeIssueCode.UNAPPROVED_ITEM, *key))
            continue
        if key in included:
            issues.append(ScopeIssue(ScopeIssueCode.DUPLICATE_ITEM, *key))
            continue
        included.add(key)
        if line.qty != want.qty:
            issues.append(ScopeIssue(ScopeIssueCode.QTY_CHANGED, *key))
        if line.seller_name.strip() != want.seller_name:
            issues.append(ScopeIssue(ScopeIssueCode.SELLER_CHANGED, *key))
        if line.expected_delivery_date is None or line.expected_delivery_date > want.deliver_by:
            issues.append(ScopeIssue(ScopeIssueCode.ARRIVAL_LATE, *key))

    # 주문서에 없는 품목: 품절을 확인한 것만 빠진 것으로 인정한다. 품절 품목의 판매자 · 도착일은 비교하지 않는다
    for key in approved:
        if key not in included and key not in sold_out:
            issues.append(ScopeIssue(ScopeIssueCode.MISSING_ITEM, *key))
    if not included:
        issues.append(ScopeIssue(ScopeIssueCode.NOTHING_INCLUDED))
    if read.total_amount > payload.max_total_amount:
        issues.append(ScopeIssue(ScopeIssueCode.TOTAL_EXCEEDED))

    if issues:
        return ScopeCheck(None, tuple(issues))
    checkout = Checkout.model_validate(
        {
            "checkoutId": read.checkout_id,
            "checkoutUrl": read.checkout_url,
            "checkoutExpiresAt": read.checkout_expires_at,
            "totalAmount": read.total_amount,
            "shippingFee": read.shipping_fee,
            "items": [_result_item(line.product_id, line.option_id, line.qty, key in included)
                      for key, line in approved.items()],
        }
    )
    return ScopeCheck(checkout, ())


def _result_item(product_id: str, option_id: str, qty: int, included: bool) -> dict:
    item = {"productId": product_id, "optionId": option_id, "qty": qty}
    return item | ({"status": "INCLUDED", "reason": None} if included else {"status": "EXCLUDED", "reason": OUT_OF_STOCK})
