"""테스트용 가짜 실행기 + 메모리 쇼핑몰 (#38 · #459). 네트워크 · 실제 주문 없이 발주 그래프를 돌린다.

실행기 계약(contracts/executor/, app/models/executor.py)대로 명령을 받아 결과를 돌려준다.
- 명령 수신: handle(command, now)
- 처리 기록: received(받은 명령, 재전송 포함) · checkouts(만든 주문서) · orders(결제로 생긴 주문) · reports(보낸 결과)
- 실행기는 주문서까지만 만든다 (#457). 결제는 사장님이 주문서 링크로 쇼핑몰 화면에서 한다 → pay() 로 흉내 낸다
- 같은 commandId 재전송: 성공한 CREATE_CHECKOUT 은 같은 주문서를 돌려준다. 실패였으면 다시 처리한다 (아무것도 만들지 않았으므로)
- 같은 실행(executionId)으로 새 주문서를 만들면 결제 안 된 이전 주문서는 만료된다 (두 링크를 모두 결제하지 않게)
- 매장(계정)별로 주문서 · 주문 내역을 따로 둔다: 다른 매장의 주문서는 결제할 수 없고, LIST_ORDERS 는 그 매장 주문만 돌려준다
- 주문서를 만들기 전에 담을 품목(재고 있음)의 판매자 · 도착 기한 · 금액을 승인 범위와 비교한다 (다르면 SCOPE_MISMATCH)
- 한계: 로그인 · 조회 오류 · 조작 상한 상황(auth_error · lookup_error · step_limit)은 모든 매장이 하나를 같이 쓴다

목업 쇼핑몰(mock/mappings/shop.json)과 다른 점
- 상태를 기억한다: 결제하면 주문 내역에 남는다. 그래서 "주문서 → 사장님 결제 → 주문 내역으로 결제 확인" 흐름을 테스트할 수 있다
- 검색은 상품 이름에 검색어가 들어간 것만 돌려준다 (목업은 검색어와 무관하게 원두 3개)
상품 4개 · 가격 · 배송비 · 도착일은 목업 쇼핑몰 기본 응답과 같다 (tests/test_fake_executor.py 가 확인한다).
"""

from collections import defaultdict
from dataclasses import dataclass, field, replace
from datetime import date, datetime, timedelta, timezone
from uuid import UUID

from app.models.executor import (
    RESULT_ADAPTER,
    Checkout,
    CheckoutLine,
    CreateCheckoutCommand,
    ExecutorCommand,
    ExecutorResult,
    ListOrdersCommand,
    LookupProductCommand,
    Order,
    OrderStatus,
    PaymentStatus,
    ResultErrorCode,
    ResultStatus,
    SearchProductsCommand,
)

KST = timezone(timedelta(hours=9))              # 한국 시간 (서머타임 없음). 도착 예정일을 한국 날짜로 센다
CHECKOUT_TTL = timedelta(minutes=30)            # 주문서 만료 (#457)
CHECKOUT_URL = "https://fake-mall.example.com/checkout/{}"


@dataclass(frozen=True)
class ShopItem:
    """메모리 쇼핑몰의 상품 하나. lead_days = 오늘(한국 날짜)부터 도착까지 걸리는 날."""

    product_id: str
    name: str
    seller_name: str
    options: tuple[tuple[str, str], ...]        # (optionId, optionName)
    pack_qty: int
    pack_unit: str
    price: int
    shipping_fee: int
    lead_days: int
    in_stock: bool = True

    def option_ids(self) -> set[str]:
        return {option_id for option_id, _ in self.options}

    def delivery_date(self, now: datetime) -> date | None:
        """지금 주문하면 도착할 한국 날짜. 품절이면 None."""
        return (now.astimezone(KST).date() + timedelta(days=self.lead_days)) if self.in_stock else None

    def to_product(self, now: datetime) -> dict:
        delivery = self.delivery_date(now)
        return {
            "productId": self.product_id,
            "name": self.name,
            "sellerName": self.seller_name,
            "options": [{"optionId": o, "optionName": n} for o, n in self.options],
            "packQty": self.pack_qty,
            "packUnit": self.pack_unit,
            "price": self.price,
            "shippingFee": self.shipping_fee,
            "expectedDeliveryDate": delivery.isoformat() if delivery else None,
            "inStock": self.in_stock,
        }

    def to_summary(self) -> dict:
        return {
            "productId": self.product_id,
            "name": self.name,
            "sellerName": self.seller_name,
            "price": self.price,
            "shippingFee": self.shipping_fee,
            "inStock": self.in_stock,
        }


def default_catalog() -> list[ShopItem]:
    """목업 쇼핑몰과 같은 상품. P-1001 = 주 거래처 지정 상품, P-2001 · P-2002 = 대안."""
    whole = (("OPT-WHOLE", "홀빈"),)
    return [
        ShopItem("P-1001", "원두 (브라질 산토스) 1kg", "가나다 커피", whole, 1000, "g", 23000, 3000, 1),
        ShopItem("P-1002", "우유 1L x 10개", "가나다 유업", (("OPT-DEFAULT", "기본"),), 10000, "ml", 26000, 0, 1),
        ShopItem("P-2001", "브라질 산토스 원두 1kg", "라마바 로스터리", whole, 1000, "g", 24500, 2500, 2),
        ShopItem("P-2002", "산토스 원두 500g", "사아자 커피", whole, 500, "g", 12800, 3000, 3),
    ]


@dataclass
class StoredCheckout:
    """쇼핑몰 DB에 저장된 주문서 하나. 만든 계정(매장)만 열 수 있고, 한 번만 결제된다."""

    checkout: Checkout
    store_id: int
    execution_id: int
    lines: list[CheckoutLine]                   # 담긴 줄 (재고 있음)
    replaced: bool = False                      # 같은 실행의 새 주문서가 생겨 더는 결제할 수 없음
    order_no: str | None = None                 # 결제되면 생긴 주문번호


@dataclass
class FakeExecutor:
    """계약대로 동작하는 가짜 실행기. 아래 칸 · 메서드로 상황을 바꾼다."""

    items: dict[str, ShopItem] = field(default_factory=lambda: {i.product_id: i for i in default_catalog()})
    checkouts: dict[str, StoredCheckout] = field(default_factory=dict)           # checkoutId → 주문서
    # 결제로 생긴 주문. 매장(storeId)마다 따로 둔다 (다른 매장 주문을 결과 근거로 쓰지 않게)
    orders: defaultdict[int, list[Order]] = field(default_factory=lambda: defaultdict(list))
    received: list[ExecutorCommand] = field(default_factory=list)     # 받은 명령 (같은 명령 재전송 포함)
    reports: list[ExecutorResult] = field(default_factory=list)       # 보낸 결과

    # ---------- 상황 ----------
    auth_error: ResultErrorCode | None = None   # AUTH_REQUIRED · SESSION_EXPIRED 면 모든 명령이 NEEDS_AUTH
    lookup_error: bool = False                  # True 면 모든 명령이 FAILED · LOOKUP_ERROR (화면을 못 불러옴)
    step_limit: bool = False                    # True 면 AI 조작 명령(조회 · 검색 · 주문서)이 FAILED · STEP_LIMIT

    _checkouts_by_command: dict[UUID, tuple[CreateCheckoutCommand, ExecutorResult]] = field(default_factory=dict)
    _last_checkout_no: int = 0                  # 주문서 · 주문번호는 줄지 않는다 (테스트가 기록을 고쳐도 겹치지 않게)
    _last_order_no: int = 0

    def log_out(self, code: ResultErrorCode = ResultErrorCode.AUTH_REQUIRED) -> None:
        self.auth_error = code

    def log_in(self) -> None:
        self.auth_error = None

    def set_price(self, product_id: str, price: int) -> None:
        self.items[product_id] = replace(self.items[product_id], price=price)

    def set_stock(self, product_id: str, in_stock: bool) -> None:
        self.items[product_id] = replace(self.items[product_id], in_stock=in_stock)

    def set_seller(self, product_id: str, seller_name: str) -> None:
        self.items[product_id] = replace(self.items[product_id], seller_name=seller_name)

    def set_lead_days(self, product_id: str, lead_days: int) -> None:
        self.items[product_id] = replace(self.items[product_id], lead_days=lead_days)

    def all_orders(self) -> list[Order]:
        return [order for orders in self.orders.values() for order in orders]

    # ---------- 사장님 결제 (실행기 밖, 사장님 폰의 쇼핑몰 화면) ----------

    def pay(self, checkout_id: str, now: datetime, store_id: int) -> Order:
        """사장님이 주문서 링크를 열어 [결제하기]를 누른다. 실제 돈은 나가지 않는다 (데모).

        만든 계정만 열 수 있고, 만료 · 교체된 주문서는 결제할 수 없다. 두 번 눌러도 주문은 1건이다.
        """
        stored = self.checkouts.get(checkout_id)
        if stored is None or stored.store_id != store_id:
            raise ValueError("이 계정으로 열 수 없는 주문서입니다")
        if stored.order_no is not None:
            return next(o for o in self.orders[store_id] if o.order_no == stored.order_no)
        if stored.replaced or now >= stored.checkout.checkout_expires_at:
            raise ValueError("만료된 주문서입니다")

        self._last_order_no += 1
        order = Order.model_validate(
            {
                "orderNo": f"ORD-FAKE{self._last_order_no:04d}",
                "checkoutId": checkout_id,
                "orderStatus": OrderStatus.ORDERED,
                "paymentStatus": PaymentStatus.PAID,
                "deliveryStatus": "PREPARING",
                "orderedAt": now.isoformat(),
                "paidAmount": stored.checkout.total_amount,
                "items": [
                    {"productId": x.product_id, "optionId": x.option_id, "qty": x.qty, "status": "ORDERED"}
                    for x in stored.lines
                ],
            }
        )
        stored.order_no = order.order_no
        self.orders[store_id].append(order)
        return order

    # ---------- 명령 처리 ----------

    def handle(self, command: ExecutorCommand, now: datetime) -> ExecutorResult:
        """명령 하나를 처리하고 결과를 보고한다."""
        self.received.append(command)
        if isinstance(command, CreateCheckoutCommand) and command.command_id in self._checkouts_by_command:
            first, result = self._checkouts_by_command[command.command_id]
            # 같은 commandId 로 다른 내용을 보내는 것은 부르는 쪽 버그다. 처음 결과로 덮어 숨기지 않는다
            assert command == first, f"commandId {command.command_id} 로 다른 내용의 명령이 왔습니다"
        else:
            result = self._to_result(command, now, self._process(command, now))
            if isinstance(command, CreateCheckoutCommand) and result.status == ResultStatus.SUCCEEDED:
                self._checkouts_by_command[command.command_id] = (command, result)   # 링크가 둘 생기지 않게
        self.reports.append(result)
        return result

    @staticmethod
    def _to_result(command: ExecutorCommand, now: datetime, body: dict) -> ExecutorResult:
        # 결과도 계약 모델로 검사한다: 가짜가 계약에 어긋나는 결과를 만들면 여기서 바로 실패한다
        return RESULT_ADAPTER.validate_python(
            {"commandId": str(command.command_id), "storeId": command.store_id, "type": command.type,
             "finishedAt": now.isoformat(), **body}
        )

    def _process(self, command: ExecutorCommand, now: datetime) -> dict:
        if command.is_expired(now):
            return failed(ResultErrorCode.EXPIRED)
        if self.auth_error is not None:
            return {"status": ResultStatus.NEEDS_AUTH, "errorCode": self.auth_error, "data": None}
        if self.lookup_error:
            return failed(ResultErrorCode.LOOKUP_ERROR)
        if self.step_limit and not isinstance(command, ListOrdersCommand):     # 주문 내역 확인은 고정 코드
            return failed(ResultErrorCode.STEP_LIMIT)

        if isinstance(command, LookupProductCommand):
            item = self.items.get(command.payload.product_id)
            return succeeded(item.to_product(now)) if item else failed(ResultErrorCode.PRODUCT_NOT_FOUND)
        if isinstance(command, SearchProductsCommand):
            keyword = command.payload.keyword.lower()
            found = [i.to_summary() for i in self.items.values() if keyword in i.name.lower()]
            return succeeded({"keyword": command.payload.keyword, "products": found})    # 0건도 성공 (빈 목록)
        if isinstance(command, ListOrdersCommand):
            mine = self.orders.get(command.store_id, [])            # 읽기만 할 때 빈 매장 칸을 만들지 않는다
            orders = [o for o in mine if o.ordered_at >= command.payload.ordered_from]
            return succeeded({"orders": [o.model_dump(mode="json") for o in orders]})
        if isinstance(command, CreateCheckoutCommand):
            return self._create_checkout(command, now)
        raise AssertionError(f"모르는 명령: {command.type}")

    def _create_checkout(self, command: CreateCheckoutCommand, now: datetime) -> dict:
        lines = command.payload.items
        if any(line.product_id not in self.items for line in lines):
            return failed(ResultErrorCode.PRODUCT_NOT_FOUND)
        # 승인된 옵션을 고를 수 없으면 주문서가 승인 범위와 달라진다
        if any(line.option_id not in self.items[line.product_id].option_ids() for line in lines):
            return failed(ResultErrorCode.SCOPE_MISMATCH)

        orderable = [line for line in lines if self.items[line.product_id].in_stock]
        # 🚨 가정: 품목이 전부 품절이면 주문서에 승인한 품목을 하나도 담을 수 없으므로 SCOPE_MISMATCH
        if not orderable:
            return failed(ResultErrorCode.SCOPE_MISMATCH)
        # 담을 품목의 판매자가 바뀌었거나 도착 예정일이 승인 기한보다 늦어졌으면 주문서를 보내지 않는다.
        # 품절 품목은 담지 않으므로 비교하지 않는다 (그 품목 때문에 다른 품목까지 막지 않게)
        for x in orderable:
            item = self.items[x.product_id]
            if item.seller_name.strip() != x.seller_name or item.delivery_date(now) > x.deliver_by:
                return failed(ResultErrorCode.SCOPE_MISMATCH)
        # 🚨 가정: 주문서 금액 = Σ(가격 × 수량) + 상품마다 배송비 한 번 (목업 쇼핑몰 예시 금액과 같은 방식)
        shipping = sum(self.items[x.product_id].shipping_fee for x in orderable)
        total = sum(self.items[x.product_id].price * x.qty for x in orderable) + shipping
        if total > command.payload.max_total_amount:
            return failed(ResultErrorCode.SCOPE_MISMATCH)                  # 가격이 올라 승인 금액을 넘음

        # 같은 실행의 결제 안 된 이전 주문서는 만료시킨다 (두 링크를 모두 결제하지 않게)
        for old in self.checkouts.values():
            same_run = (old.store_id, old.execution_id) == (command.store_id, command.payload.execution_id)
            if same_run and old.order_no is None:
                old.replaced = True

        self._last_checkout_no += 1
        checkout_id = f"CK-FAKE{self._last_checkout_no:04d}"
        checkout = Checkout.model_validate(
            {
                "checkoutId": checkout_id,
                "checkoutUrl": CHECKOUT_URL.format(checkout_id),
                "checkoutExpiresAt": (now + CHECKOUT_TTL).isoformat(),
                "totalAmount": total,
                "shippingFee": shipping,
                "items": [checkout_item(x, self.items[x.product_id].in_stock) for x in lines],
            }
        )
        self.checkouts[checkout_id] = StoredCheckout(checkout, command.store_id, command.payload.execution_id, orderable)
        return succeeded(checkout.model_dump(mode="json"))


def checkout_item(line: CheckoutLine, in_stock: bool) -> dict:
    item = {"productId": line.product_id, "optionId": line.option_id, "qty": line.qty}
    return item | ({"status": "INCLUDED"} if in_stock else {"status": "EXCLUDED", "reason": "OUT_OF_STOCK"})


def succeeded(data: dict) -> dict:
    return {"status": ResultStatus.SUCCEEDED, "errorCode": None, "data": data}


def failed(code: ResultErrorCode) -> dict:
    return {"status": ResultStatus.FAILED, "errorCode": code, "data": None}
