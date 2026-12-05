"""실행기 명령 · 결과 계약 초안 (#38). 예시 JSON: contracts/executor/

실행기 = 사장님 기기에서 쇼핑몰을 실제로 조작하는 프로그램. 형태 · 전달 방식은 미정이다 (docs/rules/architecture.md 미정 사항).
여기서는 주고받는 메시지 모양만 정한다.
- 명령: Python 그래프가 만들고, Spring 이 승인 · 현재 조건 · 실행 ID 를 검증한 뒤 실행기에 발급한다
- 결과: 실행기가 Spring 에 보고하고, Spring 이 Python 에 전달한다
- 최종 주문(PLACE_ORDER)은 조회 명령과 다른 종류로 분리한다 (docs/rules/ai.md 도구 권한 · 승인)
- 배송지 · 로그인 세션 · 쿠키 · 결제 인증값은 이 메시지에 넣지 않는다 (docs/rules/ai.md 인증 · 입력 데이터)
결과 data 의 모양은 목업 쇼핑몰(mock/mappings/shop.json) 응답과 같다. 금액은 원 단위 정수다.
수량 · 금액 · ID 숫자는 정수만 받는다 (strict). "2" · true · 2.0 처럼 바꿔 읽지 않는다: 주문 수량을 짐작하지 않기 위해서다.
"""

import re
from datetime import UTC, date, datetime
from enum import StrEnum
from typing import Annotated, Any, ClassVar, Literal
from uuid import UUID

from pydantic import AwareDatetime, BeforeValidator, Field, StringConstraints, TypeAdapter, model_validator

from app.models.base import CamelModel

Count = Annotated[int, Field(gt=0, strict=True)]          # 1 이상 정수 (수량 · ID)
Won = Annotated[int, Field(ge=0, strict=True)]            # 0 이상 원 단위 정수 (금액)


def _calendar_date(value):
    """날짜는 'YYYY-MM-DD' 문자열(또는 date)만 받는다. 숫자 · 시각 문자열을 날짜로 바꿔 읽지 않는다."""
    if isinstance(value, date) and not isinstance(value, datetime):
        return value
    if isinstance(value, str) and re.fullmatch(r"\d{4}-\d{2}-\d{2}", value):
        return value
    raise ValueError("날짜는 YYYY-MM-DD 형식이어야 합니다")


CalendarDate = Annotated[date, BeforeValidator(_calendar_date)]
SellerName = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=100)]

# ---------- 공통 값 ----------


class CommandType(StrEnum):
    LOOKUP_PRODUCT = "LOOKUP_PRODUCT"           # 상품 하나 조회 (주 거래처 지정 상품 확인)
    SEARCH_PRODUCTS = "SEARCH_PRODUCTS"         # 대안 검색
    LIST_ORDERS = "LIST_ORDERS"                 # 주문 내역 조회 (중복 주문 확인 · 결과 확인)
    PLACE_ORDER = "PLACE_ORDER"                 # 최종 주문. 승인된 실행에만 발급된다
    CREATE_CHECKOUT = "CREATE_CHECKOUT"         # 주문서 만들기 (결제는 하지 않는다, #457). 승인된 실행에만 발급된다


class ResultStatus(StrEnum):
    SUCCEEDED = "SUCCEEDED"     # 처리 완료. 품절(inStock false) · 부분 주문(PARTIALLY_ORDERED)도 여기다
    NEEDS_AUTH = "NEEDS_AUTH"   # 로그인 필요 · 세션 만료. 거래 불가가 아니다 → 재인증 대기
    FAILED = "FAILED"           # 확실히 처리하지 못했다. 주문도 나가지 않았다
    UNKNOWN = "UNKNOWN"         # 결과 불명 (주문만). 주문이 나갔을 수 있다 → LIST_ORDERS 로 먼저 확인, 재주문 금지


class ResultErrorCode(StrEnum):
    AUTH_REQUIRED = "AUTH_REQUIRED"             # NEEDS_AUTH: 로그인되어 있지 않음
    SESSION_EXPIRED = "SESSION_EXPIRED"         # NEEDS_AUTH: 로그인 세션 만료
    LOOKUP_ERROR = "LOOKUP_ERROR"               # FAILED: 쇼핑몰 화면을 불러오지 못함 (품절 아님, 나중에 다시)
    PRODUCT_NOT_FOUND = "PRODUCT_NOT_FOUND"     # FAILED: 상품이 없음
    SCOPE_MISMATCH = "SCOPE_MISMATCH"           # FAILED: 주문서 금액 · 품목 · 판매자 · 도착일이 승인 범위와 달라 주문하지 않음
    EXPIRED = "EXPIRED"                         # FAILED: expiresAt 이 지난 명령이라 처리하지 않음
    STEP_LIMIT = "STEP_LIMIT"                   # FAILED: AI 브라우저 조작이 행동 횟수 · 시간 상한을 넘겨 멈춤
    RESPONSE_LOST = "RESPONSE_LOST"             # UNKNOWN: 주문을 보낸 뒤 응답을 받지 못함 (data 없음)
    PAYMENT_PENDING = "PAYMENT_PENDING"         # UNKNOWN: 주문번호는 있으나 결제 완료가 확인되지 않음 (data = 주문)


STATUS_ERRORS = {
    ResultStatus.SUCCEEDED: set(),
    ResultStatus.NEEDS_AUTH: {ResultErrorCode.AUTH_REQUIRED, ResultErrorCode.SESSION_EXPIRED},
    ResultStatus.FAILED: {
        ResultErrorCode.LOOKUP_ERROR,
        ResultErrorCode.PRODUCT_NOT_FOUND,
        ResultErrorCode.SCOPE_MISMATCH,
        ResultErrorCode.EXPIRED,
        ResultErrorCode.STEP_LIMIT,
    },
    ResultStatus.UNKNOWN: {ResultErrorCode.RESPONSE_LOST, ResultErrorCode.PAYMENT_PENDING},
}

# 어느 명령에서나 날 수 있는 오류
COMMON_ERRORS = {
    ResultErrorCode.AUTH_REQUIRED,
    ResultErrorCode.SESSION_EXPIRED,
    ResultErrorCode.LOOKUP_ERROR,
    ResultErrorCode.EXPIRED,
}


class OrderLine(CamelModel):
    """주문할 품목 한 줄. 승인 범위(판매자 · 상품 · 옵션 · 수량 · 배송 조건)를 담는다.

    실행기는 주문 직전에 주문서와 비교해서 하나라도 다르면 주문하지 않는다 (SCOPE_MISMATCH).
    Spring 이 검증한 뒤 로그인 대기 · 명령 전달 사이에 판매자나 도착일이 바뀔 수 있기 때문이다.
    """

    product_id: str = Field(min_length=1)
    option_id: str = Field(min_length=1)
    qty: Count
    # 🚨 가정: 판매자는 이름으로 구분한다 (목업 쇼핑몰에 판매자 ID 가 없다). 앞뒤 공백을 지운 이름이 같아야 한다.
    #    실제 쇼핑몰에서 판매자 ID 를 얻으면 바꾼다
    seller_name: SellerName
    # 🚨 가정: 승인한 도착 기한 = 승인할 때 본 도착 예정일(한국 날짜)을 상한으로 쓴다. 주문서 도착 예정일이 더 늦으면 주문 안 함.
    #    Spring 이 approved_scope 의 어느 값으로 채울지는 발주 실행(#40) Spring 요청에서 맞춘다
    deliver_by: CalendarDate


class CheckoutLine(OrderLine):
    """주문서에 담을 품목 한 줄. 주문 대기에 여러 승인이 모이므로 줄마다 그 품목을 허락한 승인을 단다 (#457)."""

    approval_id: Count


def _check_unique_lines(items: list[OrderLine]) -> None:
    keys = [(i.product_id, i.option_id) for i in items]
    if len(set(keys)) != len(keys):
        raise ValueError("같은 상품 · 옵션이 두 번 있습니다")


# ---------- Python(→ Spring) → 실행기: 명령 ----------


class LookupProductPayload(CamelModel):
    product_id: str = Field(min_length=1)


class SearchProductsPayload(CamelModel):
    keyword: str = Field(min_length=1, max_length=100)


class ListOrdersPayload(CamelModel):
    ordered_from: AwareDatetime                 # 이 시각 이후 주문만 조회


class PlaceOrderPayload(CamelModel):
    execution_id: Count                         # Spring execution.execution_id
    approval_id: Count                          # 이 주문을 허락한 승인 (승인된 제안 버전)
    items: list[OrderLine] = Field(min_length=1)
    max_total_amount: Count                     # 승인한 최종 금액 (상품 + 배송비). 주문서 금액이 넘으면 SCOPE_MISMATCH

    @model_validator(mode="after")
    def check_unique_items(self) -> "PlaceOrderPayload":
        _check_unique_lines(self.items)
        return self


class CreateCheckoutPayload(CamelModel):
    execution_id: Count                         # Spring execution.execution_id
    items: list[CheckoutLine] = Field(min_length=1)
    # 주문 대기에 모인 후보 금액(각자 단독 배송비 포함)의 합. 주문서 금액이 넘으면 SCOPE_MISMATCH
    max_total_amount: Count

    @model_validator(mode="after")
    def check_unique_items(self) -> "CreateCheckoutPayload":
        _check_unique_lines(self.items)
        return self


class CommandBase(CamelModel):
    command_id: UUID                            # 명령 하나의 ID. 결과가 같은 값으로 돌아온다
    store_id: Count
    issued_at: AwareDatetime
    expires_at: AwareDatetime                   # 이 시각이 지나면 실행기는 처리하지 않고 EXPIRED 로 돌려준다

    @model_validator(mode="after")
    def check_expiry(self) -> "CommandBase":
        if self.expires_at <= self.issued_at:
            raise ValueError("expiresAt 은 issuedAt 보다 뒤여야 합니다")
        return self

    def is_expired(self, now: datetime | None = None) -> bool:
        """now 를 주지 않으면 지금 시각. 시간대 없는 시각은 비교할 수 없어 거절한다."""
        now = now or datetime.now(UTC)
        if now.tzinfo is None:
            raise ValueError("now 에 시간대가 있어야 합니다")
        return now >= self.expires_at


class LookupProductCommand(CommandBase):
    type: Literal[CommandType.LOOKUP_PRODUCT]
    payload: LookupProductPayload


class SearchProductsCommand(CommandBase):
    type: Literal[CommandType.SEARCH_PRODUCTS]
    payload: SearchProductsPayload


class ListOrdersCommand(CommandBase):
    type: Literal[CommandType.LIST_ORDERS]
    payload: ListOrdersPayload


class PlaceOrderCommand(CommandBase):
    type: Literal[CommandType.PLACE_ORDER]
    payload: PlaceOrderPayload


class CreateCheckoutCommand(CommandBase):
    type: Literal[CommandType.CREATE_CHECKOUT]
    payload: CreateCheckoutPayload


ExecutorCommand = Annotated[
    LookupProductCommand | SearchProductsCommand | ListOrdersCommand | PlaceOrderCommand | CreateCheckoutCommand,
    Field(discriminator="type"),
]
COMMAND_ADAPTER = TypeAdapter(ExecutorCommand)


# ---------- 실행기 → (Spring →) Python: 결과 data ----------


class ProductOption(CamelModel):
    option_id: str
    option_name: str


class Product(CamelModel):
    product_id: str
    name: str
    seller_name: str
    options: list[ProductOption]
    pack_qty: Count                             # 포장 하나에 든 양 (packUnit 단위)
    pack_unit: str
    price: Won
    shipping_fee: Won
    expected_delivery_date: date | None         # 품절이면 null, 재고가 있으면 반드시 있다
    in_stock: bool                              # false = 품절 확인. 로그인 · 조회 오류는 여기로 오지 않는다

    @model_validator(mode="after")
    def check_delivery_date(self) -> "Product":
        if self.in_stock != (self.expected_delivery_date is not None):
            raise ValueError("expectedDeliveryDate 는 재고가 있을 때만, 그때는 반드시 있어야 합니다")
        return self


class ProductSummary(CamelModel):
    product_id: str
    name: str
    seller_name: str
    price: Won
    shipping_fee: Won
    in_stock: bool


class ProductSearch(CamelModel):
    keyword: str
    products: list[ProductSummary]


class OrderStatus(StrEnum):
    ORDERED = "ORDERED"                         # 모든 품목이 주문됨
    PARTIALLY_ORDERED = "PARTIALLY_ORDERED"     # 일부 품목만 주문됨. 품목별 status 를 본다
    PROCESSING = "PROCESSING"                   # 쇼핑몰이 아직 처리 중 (품목이 비어 있을 수 있다)


class PaymentStatus(StrEnum):
    PAID = "PAID"                               # 결제 완료 확인. 이때만 paidAmount 가 있다
    PENDING = "PENDING"


class DeliveryStatus(StrEnum):
    PREPARING = "PREPARING"
    SHIPPED = "SHIPPED"
    DELIVERED = "DELIVERED"


class OrderedItemStatus(StrEnum):
    ORDERED = "ORDERED"
    FAILED = "FAILED"


class OrderedItem(CamelModel):
    product_id: str
    option_id: str
    qty: Count
    status: OrderedItemStatus
    # FAILED 일 때만 이유 (예: OUT_OF_STOCK). 쇼핑몰은 주문된 품목에 이 칸을 빼고 보내므로 빠지면 null 로 읽는다
    reason: str | None = None

    @model_validator(mode="after")
    def check_reason(self) -> "OrderedItem":
        if (self.status == OrderedItemStatus.FAILED) != (self.reason is not None):
            raise ValueError("reason 은 FAILED 품목에만, 그때는 반드시 있어야 합니다")
        return self


class Order(CamelModel):
    order_no: str
    # 이 주문을 만든 주문서 (사장님이 주문서 링크로 결제한 주문만 있다, #457). 결제 확인 때 이 값으로 주문을 찾는다.
    # 목업 쇼핑몰(mock/mappings/shop.json) 주문에는 이 칸이 없으므로, 빠지면 null 로 읽는다
    checkout_id: str | None = None
    order_status: OrderStatus
    payment_status: PaymentStatus
    delivery_status: DeliveryStatus | None
    ordered_at: AwareDatetime
    paid_amount: Won | None
    items: list[OrderedItem]

    @model_validator(mode="after")
    def check_payment(self) -> "Order":
        # 주문번호 · 버튼 클릭만으로 결제 완료라고 보지 않는다 (docs/rules/domain.md 주문 · 결제 · 입고 결과)
        if (self.payment_status == PaymentStatus.PAID) != (self.paid_amount is not None):
            raise ValueError("paidAmount 는 결제 완료(PAID)일 때만, 그때는 반드시 있어야 합니다")
        return self

    @model_validator(mode="after")
    def check_items_match_status(self) -> "Order":
        # 부분 성공이면 성공한 품목은 두고 실패한 품목만 다시 처리하므로, 주문 상태와 품목 상태가 맞아야 한다
        statuses = {i.status for i in self.items}
        expected = {
            OrderStatus.ORDERED: {OrderedItemStatus.ORDERED},
            OrderStatus.PARTIALLY_ORDERED: {OrderedItemStatus.ORDERED, OrderedItemStatus.FAILED},
        }.get(self.order_status)
        if expected is not None and statuses != expected:
            raise ValueError(f"{self.order_status} 주문의 품목 상태가 맞지 않습니다")
        return self


class OrderList(CamelModel):
    orders: list[Order]


class CheckoutItemStatus(StrEnum):
    INCLUDED = "INCLUDED"                       # 주문서에 담김
    EXCLUDED = "EXCLUDED"                       # 담지 못함 (예: 품절). 그 품목 때문에 다른 품목까지 막지 않는다


class CheckoutItem(CamelModel):
    product_id: str
    option_id: str
    qty: Count
    status: CheckoutItemStatus
    reason: str | None = None                   # EXCLUDED 일 때만 이유 (예: OUT_OF_STOCK)

    @model_validator(mode="after")
    def check_reason(self) -> "CheckoutItem":
        if (self.status == CheckoutItemStatus.EXCLUDED) != (self.reason is not None):
            raise ValueError("reason 은 EXCLUDED 품목에만, 그때는 반드시 있어야 합니다")
        return self


CheckoutUrl = Annotated[str, StringConstraints(pattern=r"^https?://\S+$", max_length=500)]


class Checkout(CamelModel):
    """실행기가 만든 주문서. 쇼핑몰 DB에 저장되어 있고, 사장님이 checkoutUrl 로 열어 쇼핑몰 화면에서 결제한다 (#457).

    주문자명 · 배송지는 담지 않는다 (금액 · 품목만). 결제는 이 결과가 아니라 LIST_ORDERS 로 확인한다.
    """

    checkout_id: str = Field(min_length=1)
    # 문자열 그대로 둔다 (URL 타입은 끝에 '/' 를 붙여 모양을 바꾼다)
    checkout_url: CheckoutUrl
    checkout_expires_at: AwareDatetime          # 이 시각이 지나면 결제할 수 없다
    total_amount: Won                           # 주문서 최종 금액 (담긴 상품 + 배송비)
    shipping_fee: Won
    items: list[CheckoutItem] = Field(min_length=1)

    @model_validator(mode="after")
    def check_included(self) -> "Checkout":
        # 하나도 담지 못했으면 주문서가 아니다 (그때는 FAILED 로 돌려준다)
        if all(i.status == CheckoutItemStatus.EXCLUDED for i in self.items):
            raise ValueError("주문서에 담긴(INCLUDED) 품목이 하나 이상 있어야 합니다")
        return self


# ---------- 실행기 → (Spring →) Python: 결과 ----------


class ResultBase(CamelModel):
    """결과 공통. 직접 쓰지 않고 명령 종류별 결과(아래 4개)로 읽는다."""

    ERRORS: ClassVar[set[ResultErrorCode]] = COMMON_ERRORS    # 이 명령에서 날 수 있는 오류 코드

    command_id: UUID                            # 처리한 명령의 commandId
    store_id: Count
    type: CommandType
    status: ResultStatus
    error_code: ResultErrorCode | None
    finished_at: AwareDatetime
    data: Any

    @model_validator(mode="after")
    def check_status(self) -> "ResultBase":
        if self.status == ResultStatus.SUCCEEDED:
            if self.error_code is not None or self.data is None:
                raise ValueError("SUCCEEDED 는 errorCode 가 없고 data 가 있어야 합니다")
            return self
        if self.error_code not in STATUS_ERRORS[self.status]:
            raise ValueError(f"{self.status} 의 errorCode 는 {sorted(STATUS_ERRORS[self.status])} 중 하나여야 합니다")
        if self.error_code not in self.ERRORS:
            raise ValueError(f"{self.type} 결과에는 {self.error_code} 가 올 수 없습니다")
        # 주문이 확인된 경우(PAYMENT_PENDING)만 실패 · 불명 결과에 data 가 있다
        if (self.error_code == ResultErrorCode.PAYMENT_PENDING) != (self.data is not None):
            raise ValueError("data 는 PAYMENT_PENDING 일 때만, 그때는 반드시 있어야 합니다")
        return self


class LookupProductResult(ResultBase):
    # 상품 확인 · 검색 · 주문서 만들기는 AI 가 브라우저를 조작하므로 STEP_LIMIT 이 날 수 있다 (#457)
    ERRORS: ClassVar[set[ResultErrorCode]] = COMMON_ERRORS | {
        ResultErrorCode.PRODUCT_NOT_FOUND,
        ResultErrorCode.STEP_LIMIT,
    }

    type: Literal[CommandType.LOOKUP_PRODUCT]
    data: Product | None


class SearchProductsResult(ResultBase):
    ERRORS: ClassVar[set[ResultErrorCode]] = COMMON_ERRORS | {ResultErrorCode.STEP_LIMIT}

    type: Literal[CommandType.SEARCH_PRODUCTS]
    data: ProductSearch | None


class ListOrdersResult(ResultBase):
    type: Literal[CommandType.LIST_ORDERS]
    data: OrderList | None


class PlaceOrderResult(ResultBase):
    # UNKNOWN(RESPONSE_LOST · PAYMENT_PENDING)과 SCOPE_MISMATCH 는 주문에만 있다
    ERRORS: ClassVar[set[ResultErrorCode]] = COMMON_ERRORS | {
        ResultErrorCode.PRODUCT_NOT_FOUND,
        ResultErrorCode.SCOPE_MISMATCH,
        ResultErrorCode.RESPONSE_LOST,
        ResultErrorCode.PAYMENT_PENDING,
    }

    type: Literal[CommandType.PLACE_ORDER]
    data: Order | None

    @model_validator(mode="after")
    def check_order_done(self) -> "PlaceOrderResult":
        if self.data is None:
            return self
        confirmed = self.data.payment_status == PaymentStatus.PAID and self.data.order_status != OrderStatus.PROCESSING
        if self.status == ResultStatus.SUCCEEDED and not confirmed:
            raise ValueError("결제 완료가 확인되지 않은 주문은 SUCCEEDED 가 아니라 UNKNOWN(PAYMENT_PENDING) 입니다")
        if self.error_code == ResultErrorCode.PAYMENT_PENDING and confirmed:
            raise ValueError("결제 완료가 확인된 주문은 PAYMENT_PENDING 이 아니라 SUCCEEDED 입니다")
        return self


class CreateCheckoutResult(ResultBase):
    # 실행기는 결제하지 않으므로 결과 불명(UNKNOWN)이 없다. 응답이 끊겨도 돈은 나가지 않았다 → 다시 만들면 된다
    ERRORS: ClassVar[set[ResultErrorCode]] = COMMON_ERRORS | {
        ResultErrorCode.PRODUCT_NOT_FOUND,
        ResultErrorCode.SCOPE_MISMATCH,
        ResultErrorCode.STEP_LIMIT,
    }

    type: Literal[CommandType.CREATE_CHECKOUT]
    data: Checkout | None


ExecutorResult = Annotated[
    LookupProductResult | SearchProductsResult | ListOrdersResult | PlaceOrderResult | CreateCheckoutResult,
    Field(discriminator="type"),
]
RESULT_ADAPTER = TypeAdapter(ExecutorResult)
