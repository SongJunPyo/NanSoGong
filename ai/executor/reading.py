"""화면에서 결과 읽기 (#462). contracts/executor/README.md "data 모양".

데모 쇼핑몰이 화면에 넣어 둔 data-* 속성을 고정 코드로 읽는다 (demo-mall/README.md "실행기가 읽는 값", #516).
화면 문장을 해석하지 않고, 모델도 부르지 않는다. 읽은 값은 결과 모델로 검사한다.

- read_product: LOOKUP_PRODUCT. 상품 상세의 [data-goods] 블록과 그 안의 [data-option]
  - 블록이 나타남 → SUCCEEDED + 상품 (품절이면 inStock false · 도착 예정일 null)
  - "페이지를 찾을 수 없어요" 제목 → FAILED · PRODUCT_NOT_FOUND
- read_search: SEARCH_PRODUCTS. 검색 결과의 상품 카드 article[data-product-id] (첫 페이지, 최대 20개)
  - 카드가 있음 → SUCCEEDED + 카드 목록 (품절 카드도 넣는다). 같은 상품 번호는 처음 나온 카드만 남긴다
    (한바구니는 목록 위에 같은 검색 결과에서 뽑은 광고 카드가 있고, 광고와 목록을 가르는 속성이 없다)
  - 결과 없음 문구 → SUCCEEDED + 빈 목록
- read_checkout: CREATE_CHECKOUT. 주문서의 [data-checkout] 블록과 그 안의 [data-checkout-line] → 승인 범위와 대조
  (executor/scope_check.py). 주문자명 · 배송지는 읽지 않는다
  - 승인한 품목이 주문서에 없으면 그 상품 화면을 직접 열어 재고를 읽는다. 재고 없음(data-in-stock="false")일 때만
    품절로 인정한다 (AI 가 빠뜨린 품목을 품절로 보고하지 않는다). 쇼핑몰은 품절을 상품 단위로만 표시한다
  - 같음 → SUCCEEDED + 주문서 (품절 품목은 EXCLUDED), 다름 → FAILED · SCOPE_MISMATCH (링크를 보내지 않는다)
- read_orders: LIST_ORDERS. AI 워커 없이 실행기가 직접 주문 내역(/mypage/order)을 열어 [data-order] 카드와
  그 안의 [data-order-line] 을 읽는다
  - 제목 "주문 내역"(h1)이 나타남 → SUCCEEDED + orderedFrom 이후 주문 (주문이 없거나 결제 취소뿐이면 빈 목록).
    결제 취소한 주문은 쇼핑몰이 data-order 를 붙이지 않아 빠진다
  - 주문 시각을 먼저 읽어 orderedFrom 이전으로 확인된 주문은 다른 값을 보지 않고 건너뛴다. 오래된 주문 하나가 틀려서
    결제 확인 전체가 실패하면, Spring 이 끝내 발주를 주문 대기로 되돌려 결제된 발주를 다시 주문할 수 있게 된다
  - 주문 시각을 읽지 못하거나 기간 안의 주문 값이 틀리면 전체가 LOOKUP_ERROR 다 (잘못 읽은 채 "결제 안 됨"으로 판정하지 않는다)
  - 로그인 화면으로 넘어감 → NEEDS_AUTH · SESSION_EXPIRED. 제목과 로그인 화면을 함께 기다려 바로 판정한다
- 시간 안에 화면이 답 모양이 되지 않음 · 값이 빠지거나 틀림 · 명령과 다른 상품 · 주소와 다른 주문서 → FAILED · LOOKUP_ERROR
  (카드가 0개인 것만으로는 "결과 없음"과 "화면이 덜 뜸"을 가를 수 없어, 결과 없음은 문구로만 판정한다)
  주문서를 읽지 못한 경우는 쇼핑몰에 실제 주문서가 남으므로 오류 로그로 남긴다

🚨 가정 (쇼핑몰 화면이 바뀌면 여기도 고친다)
- 상품 상세의 이름(name)은 data-* 속성에 없어서 브라우저 탭 제목 "상품 이름 - 쇼핑몰 이름" 에서 마지막 " - " 앞을 읽는다
  (demo-mall/src/app/layout.js 의 title.template). 쇼핑몰에 data-name 이 생기면 그쪽으로 바꾼다
- 검색 카드의 이름은 카드의 접근성 이름(aria-label)이다 (ProductCard.jsx · hanbaguni/Listing.jsx)
- 결과 없음 문구는 새벽곳간 "검색된 상품이 없어요", 한바구니 "검색 결과가 없어요" 다
- 주문 내역의 제목 "주문 내역"(h1)은 마이페이지가 저장소를 읽고 로그인을 확인한 뒤 주문 목록과 같이 그려진다 (두 쇼핑몰 공통).
  그래서 제목이 보이면 목록도 다 그려진 것으로 본다
- 화면에는 주문 품목의 상태가 없다. 쇼핑몰은 ORDERED 주문만 만들고, 계약상 ORDERED 주문의 품목은 모두 ORDERED 라서
  그렇게 채운다. 다른 주문 상태가 오면 품목 상태를 알 수 없어 LOOKUP_ERROR 다
- 주문서 링크(checkoutUrl)는 실행기의 쇼핑몰 주소 + /order/checkout/{주문서 번호} 다. Spring 은 링크가 사장님 브라우저가 여는
  쇼핑몰 주소(app.purchase.partner-malls[].base-url)와 같은 출처인지 본다. 배포 환경과 실행기를 PC 에서 직접 띄운 경우는 같지만,
  내 PC docker compose 의 실행기는 host.docker.internal 로 쇼핑몰을 열어 Spring 이 링크를 거절한다

로그에는 명령 번호 · 이유 · 상품 · 옵션 번호만 남긴다. 판매자 이름 같은 화면 값은 남기지 않는다 (개인 판매자는 실명일 수 있다).
"""

import asyncio
import logging
import re
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime
from urllib.parse import quote, urlsplit

from playwright.async_api import Error as PlaywrightError
from pydantic import ValidationError

from app.models.executor import (
    RESULT_ADAPTER,
    CreateCheckoutCommand,
    ExecutorCommand,
    ExecutorResult,
    ListOrdersCommand,
    LookupProductCommand,
    OrderList,
    ResultErrorCode,
    ResultStatus,
    SearchProductsCommand,
)
from executor.commands import failed_result
from executor.pages import PageKind, classify
from executor.scope_check import ItemKey, ReadCheckout, check_scope
from executor.session import MallSession

logger = logging.getLogger(__name__)

GOODS = "[data-goods]"                          # 상품 상세의 값 블록 (보이지 않음. 화면이 뜬 뒤 한 번에 생긴다)
OPTION = "[data-option]"                        # 그 안의 옵션 하나
NOT_FOUND_HEADING = "페이지를 찾을 수 없어요"     # 없는 상품 화면 (demo-mall/src/app/not-found.js)
TITLE_SEPARATOR = " - "                         # 탭 제목 "상품 이름 - 쇼핑몰 이름"
CARD = "article[data-product-id]"               # 검색 결과의 상품 카드
NO_RESULTS = ("검색된 상품이 없어요", "검색 결과가 없어요")   # 결과 없음 문구 (새벽곳간 · 한바구니)
CHECKOUT = "[data-checkout]"                    # 주문서의 값 블록 (보이지 않음)
CHECKOUT_LINE = "[data-checkout-line]"          # 그 안의 상품 한 줄
CHECKOUT_PATH = "/order/checkout/"
ORDERS_PATH = "/mypage/order"
ORDERS_HEADING = "주문 내역"                     # 주문 내역 화면의 제목 (h1). 목록과 같이 그려진다
ORDER = "[data-order]"                          # 주문 카드 (결제 취소한 주문에는 없다)
ORDER_LINE = "[data-order-line]"                # 그 안의 품목 한 줄
LOGIN_PATH = "/member/login"                    # 로그인이 풀리면 마이페이지가 이 화면으로 보낸다

_DIGITS = re.compile(r"[0-9]+")
_BOOLS = {"true": True, "false": False}
# data-* 속성을 camelCase 이름으로 읽는다 (data-pack-qty → packQty). 계약 칸 이름과 같다
_DATASET = "el => ({ ...el.dataset })"
_DATASETS = "els => els.map((el) => ({ ...el.dataset }))"
_CARDS = "els => els.map((el) => ({ facts: { ...el.dataset }, name: el.getAttribute('aria-label') }))"
_ORDERS = ("els => els.map((el) => ({ facts: { ...el.dataset }, "
           "lines: [...el.querySelectorAll('[data-order-line]')].map((line) => ({ ...line.dataset })) }))")

Now = Callable[[], datetime]


def _now() -> datetime:
    return datetime.now(UTC)


class ReadFailed(Exception):
    """화면 값을 결과로 만들지 못했다 (LOOKUP_ERROR). 인자는 로그에 남길 이유 (화면 값은 넣지 않는다)."""


def _int(value: str | None) -> int | None:
    """속성 글자 → 정수. 숫자만 있을 때만 바꾸고 그 밖(빈 값 · 소수 · 부호)은 None (모델 검사에서 걸린다)."""
    return int(value) if value is not None and _DIGITS.fullmatch(value) else None


def _bool(value: str | None) -> bool | None:
    return _BOOLS.get(value) if value is not None else None


def name_from_title(title: str) -> str:
    """탭 제목에서 상품 이름. 제목 모양이 다르면 ReadFailed."""
    if TITLE_SEPARATOR not in title:
        raise ReadFailed("탭 제목에 쇼핑몰 이름이 없음")
    name = title.rsplit(TITLE_SEPARATOR, 1)[0].strip()
    if not name:
        raise ReadFailed("탭 제목에 상품 이름이 없음")
    return name


def product_data(facts: dict[str, str], options: list[dict[str, str]], name: str) -> dict:
    """[data-goods] · [data-option] 속성 → 계약 LOOKUP_PRODUCT data. 계약에 없는 칸(무료 배송 기준 등)은 버린다."""
    return {
        "productId": facts.get("productId"),
        "name": name,
        "sellerName": facts.get("sellerName"),
        "options": [{"optionId": o.get("optionId"), "optionName": o.get("optionName")} for o in options],
        "packQty": _int(facts.get("packQty")),
        "packUnit": facts.get("packUnit"),
        "price": _int(facts.get("price")),
        "shippingFee": _int(facts.get("shippingFee")),
        "expectedDeliveryDate": facts.get("expectedDeliveryDate"),
        "inStock": _bool(facts.get("inStock")),
    }


def search_products(cards: list[dict]) -> list[dict]:
    """검색 카드({ facts: data-* 속성, name: aria-label }) → 계약 SEARCH_PRODUCTS products. 같은 상품 번호는 처음 것만."""
    products, seen = [], set()
    for card in cards:
        facts = card["facts"]
        product_id = facts.get("productId")
        if product_id in seen:
            continue
        seen.add(product_id)
        products.append({
            "productId": product_id,
            "name": (card.get("name") or "").strip() or None,
            "sellerName": facts.get("sellerName"),
            "price": _int(facts.get("price")),
            "shippingFee": _int(facts.get("shippingFee")),
            "inStock": _bool(facts.get("inStock")),
        })
    return products


def checkout_data(facts: dict[str, str], lines: list[dict[str, str]], mall_url: str) -> dict:
    """[data-checkout] · [data-checkout-line] 속성 → ReadCheckout 모양. 링크는 쇼핑몰 주소 + 주문서 경로로 만든다."""
    checkout_id = facts.get("checkoutId") or ""
    return {
        "checkoutId": checkout_id,
        "checkoutUrl": f"{mall_url}{CHECKOUT_PATH}{quote(checkout_id, safe='')}",
        "checkoutExpiresAt": facts.get("checkoutExpiresAt"),
        "totalAmount": _int(facts.get("totalAmount")),
        "shippingFee": _int(facts.get("shippingFee")),
        "lines": [{
            "productId": line.get("productId"),
            "optionId": line.get("optionId"),
            "qty": _int(line.get("qty")),
            "sellerName": line.get("sellerName"),
            "expectedDeliveryDate": line.get("expectedDeliveryDate"),     # 없으면 None → 대조에서 늦은 것으로 본다
        } for line in lines],
    }


def _optional_int(value: str | None) -> int | str | None:
    """없으면 None, 숫자면 정수. 그 밖의 글자는 그대로 두어 모델 검사에서 걸리게 한다 (있는데 틀린 값을 없는 값으로 읽지 않는다)."""
    return int(value) if value is not None and _DIGITS.fullmatch(value) else value


def order_data(facts: dict[str, str], lines: list[dict[str, str]]) -> dict:
    """[data-order] · [data-order-line] 속성 → 계약 주문 하나. ORDERED 가 아닌 주문은 품목 상태를 몰라 ReadFailed."""
    if facts.get("orderStatus") != "ORDERED":
        raise ReadFailed("품목 상태를 알 수 없는 주문 상태")
    return {
        "orderNo": facts.get("orderNo"),
        "checkoutId": facts.get("checkoutId"),
        "orderStatus": "ORDERED",
        "paymentStatus": facts.get("paymentStatus"),
        "deliveryStatus": facts.get("deliveryStatus"),
        "orderedAt": facts.get("orderedAt"),
        "paidAmount": _optional_int(facts.get("paidAmount")),
        "items": [{"productId": line.get("productId"), "optionId": line.get("optionId"), "qty": _int(line.get("qty")),
                   "status": "ORDERED", "reason": None} for line in lines],
    }


def ordered_before(value: str | None, ordered_from: datetime) -> bool:
    """주문 시각(data-ordered-at)이 ordered_from 이전으로 확인되면 True. 읽지 못하면 False (건너뛰지 않고 검사에서 걸리게 한다)."""
    try:
        at = datetime.fromisoformat(value) if value else None
    except ValueError:
        return False
    return at is not None and at.tzinfo is not None and at < ordered_from


def _bad_fields(error: ValidationError) -> str:
    """검사 오류의 틀린 칸 이름. 오류 글에는 화면 값이 들어가 칸 이름만 남긴다."""
    return ", ".join(sorted({".".join(str(part) for part in e["loc"][-2:]) for e in error.errors()}))


def _succeeded(command: ExecutorCommand, data: dict, now: Now) -> ExecutorResult:
    """SUCCEEDED 결과. 계약 모델에 맞지 않으면 ReadFailed."""
    try:
        return RESULT_ADAPTER.validate_python({
            "commandId": command.command_id,
            "storeId": command.store_id,
            "type": command.type,
            "status": ResultStatus.SUCCEEDED,
            "errorCode": None,
            "finishedAt": now(),
            "data": data,
        })
    except ValidationError as error:
        raise ReadFailed(f"값이 계약과 다름: {_bad_fields(error)}") from None


async def _read(command: ExecutorCommand, now: Now, read: Callable[[], Awaitable[ExecutorResult]]) -> ExecutorResult:
    """read 를 돌리고, 읽지 못하면(시간 초과 포함) FAILED · LOOKUP_ERROR 로 바꾼다."""
    try:
        try:
            return await read()
        except PlaywrightError as error:            # 오류 글에는 주소가 들어가 종류만 남긴다
            raise ReadFailed(type(error).__name__) from None
    except ReadFailed as failure:
        # 주문서를 읽지 못하면 쇼핑몰에 실제 주문서가 남는다 (계약에 "만들었지만 읽지 못함"이 없다)
        log = logger.error if isinstance(command, CreateCheckoutCommand) else logger.warning
        log("화면을 읽지 못해 LOOKUP_ERROR 로 보고합니다: %s %s %s", command.command_id, command.type.value, failure)
        return failed_result(command, ResultErrorCode.LOOKUP_ERROR, now())


async def _goods_facts(session: MallSession) -> tuple[dict[str, str], list[dict[str, str]]] | None:
    """지금 화면(상품 상세)의 [data-goods] 속성과 옵션들. 없는 상품 화면이면 None. 읽지 못하면 ReadFailed · PlaywrightError."""
    page = session.page
    goods = page.locator(GOODS)
    missing = page.get_by_role("heading", name=NOT_FOUND_HEADING)
    await goods.or_(missing).first.wait_for(state="attached")
    if await missing.count():
        return None
    if await goods.count() != 1:
        raise ReadFailed("값 블록이 하나가 아님")
    return await goods.evaluate(_DATASET), await goods.locator(OPTION).evaluate_all(_DATASETS)


async def read_product(command: LookupProductCommand, session: MallSession, now: Now = _now) -> ExecutorResult:
    """지금 화면(상품 상세)에서 LOOKUP_PRODUCT 결과를 만든다. 기다리는 시간은 세션의 화면 대기 시간이다."""
    async def read() -> ExecutorResult:
        found = await _goods_facts(session)
        if found is None:
            return failed_result(command, ResultErrorCode.PRODUCT_NOT_FOUND, now())
        facts, options = found
        data = product_data(facts, options, name_from_title(await session.page.title()))
        if data["productId"] != command.payload.product_id:
            raise ReadFailed("명령과 다른 상품")
        return _succeeded(command, data, now)

    return await _read(command, now, read)


async def read_search(command: SearchProductsCommand, session: MallSession, now: Now = _now) -> ExecutorResult:
    """지금 화면(검색 결과)에서 SEARCH_PRODUCTS 결과를 만든다. 검색어는 명령의 것을 돌려준다 (답 화면 판정에서 같은지 봤다)."""
    page = session.page
    cards = page.locator(CARD)
    empty = page.get_by_text(NO_RESULTS[0], exact=True).or_(page.get_by_text(NO_RESULTS[1], exact=True))

    async def read() -> ExecutorResult:
        await cards.or_(empty).first.wait_for(state="attached")
        products = search_products(await cards.evaluate_all(_CARDS))
        return _succeeded(command, {"keyword": command.payload.keyword, "products": products}, now)

    return await _read(command, now, read)


async def _sold_out(session: MallSession, product_ids: list[str]) -> set[str]:
    """그 상품 화면을 차례로 열어 재고 없음(data-in-stock="false")을 확인한 상품 번호. 열거나 읽지 못하면 확인하지 못한 것이다."""
    confirmed = set()
    for product_id in product_ids:
        try:
            await session.page.goto(f"{session.mall_url}/goods/{quote(product_id, safe='')}")
            found = await _goods_facts(session)
        except (PlaywrightError, ReadFailed) as error:
            logger.warning("품절을 확인하지 못했습니다: %s %s", product_id, type(error).__name__)
            continue
        if found is not None and found[0].get("productId") == product_id and found[0].get("inStock") == "false":
            confirmed.add(product_id)
    return confirmed


async def read_checkout(command: CreateCheckoutCommand, session: MallSession, now: Now = _now) -> ExecutorResult:
    """지금 화면(주문서)을 읽어 승인 범위와 대조하고 CREATE_CHECKOUT 결과를 만든다."""
    page = session.page
    block = page.locator(CHECKOUT)

    async def read() -> ExecutorResult:
        await block.first.wait_for(state="attached")
        if await block.count() != 1:
            raise ReadFailed("값 블록이 하나가 아님")
        facts = await block.evaluate(_DATASET)
        lines = await block.locator(CHECKOUT_LINE).evaluate_all(_DATASETS)
        here = classify(session.mall_url, page.url)
        if here.kind != PageKind.CHECKOUT or facts.get("checkoutId") != here.checkout_id:
            raise ReadFailed("주소와 다른 주문서")
        try:
            checkout = ReadCheckout.model_validate(checkout_data(facts, lines, session.mall_url))
        except ValidationError as error:
            raise ReadFailed(f"주문서 값이 틀림: {_bad_fields(error)}") from None

        approved: set[ItemKey] = {(item.product_id, item.option_id) for item in command.payload.items}
        left_out = approved - {(line.product_id, line.option_id) for line in checkout.lines}
        sold_out_products = await _sold_out(session, sorted({product_id for product_id, _ in left_out}))
        check = check_scope(command.payload, checkout, {key for key in left_out if key[0] in sold_out_products})
        if not check.matched:
            reasons = ", ".join(issue.code.value if issue.product_id is None
                                else f"{issue.code.value} {issue.product_id}/{issue.option_id}" for issue in check.issues)
            logger.warning("주문서가 승인 범위와 달라 SCOPE_MISMATCH 로 보고합니다: %s %s", command.command_id, reasons)
            return failed_result(command, ResultErrorCode.SCOPE_MISMATCH, now())
        return _succeeded(command, check.checkout.model_dump(by_alias=True), now)

    return await _read(command, now, read)


async def _orders_or_login(session: MallSession, heading) -> bool:
    """주문 내역 제목이 나타나면 True, 로그인 화면으로 넘어가면 False. 둘 다 시간 안에 없으면 그 오류(PlaywrightError)를 올린다."""
    shown = asyncio.ensure_future(heading.wait_for(state="attached"))
    sent = asyncio.ensure_future(
        session.page.wait_for_url(lambda url: urlsplit(url).path == LOGIN_PATH, wait_until="commit"))
    try:
        pending = {shown, sent}
        while pending:
            done, pending = await asyncio.wait(pending, return_when=asyncio.FIRST_COMPLETED)
            for wait in done:
                if wait.exception() is None:
                    return wait is shown
        raise shown.exception()
    finally:
        for wait in (shown, sent):
            wait.cancel()
        await asyncio.gather(shown, sent, return_exceptions=True)


async def read_orders(command: ListOrdersCommand, session: MallSession, now: Now = _now) -> ExecutorResult:
    """주문 내역 화면을 직접 열어 LIST_ORDERS 결과를 만든다. 로그인한 뒤 부른다."""
    page = session.page
    heading = page.get_by_role("heading", name=ORDERS_HEADING, exact=True, level=1)

    async def read() -> ExecutorResult:
        await page.goto(f"{session.mall_url}{ORDERS_PATH}")
        if not await _orders_or_login(session, heading):
            return failed_result(command, ResultErrorCode.SESSION_EXPIRED, now(), ResultStatus.NEEDS_AUTH)
        cards = await page.locator(ORDER).evaluate_all(_ORDERS)
        since = command.payload.ordered_from
        try:
            orders = [order_data(c["facts"], c["lines"]) for c in cards if not ordered_before(c["facts"].get("orderedAt"), since)]
            recent = OrderList.model_validate({"orders": orders})
        except ValidationError as error:
            raise ReadFailed(f"주문 값이 틀림: {_bad_fields(error)}") from None
        return _succeeded(command, recent.model_dump(by_alias=True), now)

    return await _read(command, now, read)
