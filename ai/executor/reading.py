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
- 둘 다 시간 안에 화면이 답 모양이 되지 않음 · 값이 빠지거나 틀림 · 명령과 다른 상품 → FAILED · LOOKUP_ERROR
  (카드가 0개인 것만으로는 "결과 없음"과 "화면이 덜 뜸"을 가를 수 없어, 결과 없음은 문구로만 판정한다)

🚨 가정 (쇼핑몰 화면이 바뀌면 여기도 고친다)
- 상품 상세의 이름(name)은 data-* 속성에 없어서 브라우저 탭 제목 "상품 이름 - 쇼핑몰 이름" 에서 마지막 " - " 앞을 읽는다
  (demo-mall/src/app/layout.js 의 title.template). 쇼핑몰에 data-name 이 생기면 그쪽으로 바꾼다
- 검색 카드의 이름은 카드의 접근성 이름(aria-label)이다 (ProductCard.jsx · hanbaguni/Listing.jsx)
- 결과 없음 문구는 새벽곳간 "검색된 상품이 없어요", 한바구니 "검색 결과가 없어요" 다

로그에는 명령 번호와 이유만 남긴다. 판매자 이름 같은 화면 값은 남기지 않는다 (개인 판매자는 실명일 수 있다).
"""

import logging
import re
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime

from playwright.async_api import Error as PlaywrightError
from pydantic import ValidationError

from app.models.executor import (
    RESULT_ADAPTER,
    ExecutorCommand,
    ExecutorResult,
    LookupProductCommand,
    ResultErrorCode,
    ResultStatus,
    SearchProductsCommand,
)
from executor.commands import failed_result
from executor.session import MallSession

logger = logging.getLogger(__name__)

GOODS = "[data-goods]"                          # 상품 상세의 값 블록 (보이지 않음. 화면이 뜬 뒤 한 번에 생긴다)
OPTION = "[data-option]"                        # 그 안의 옵션 하나
NOT_FOUND_HEADING = "페이지를 찾을 수 없어요"     # 없는 상품 화면 (demo-mall/src/app/not-found.js)
TITLE_SEPARATOR = " - "                         # 탭 제목 "상품 이름 - 쇼핑몰 이름"
CARD = "article[data-product-id]"               # 검색 결과의 상품 카드
NO_RESULTS = ("검색된 상품이 없어요", "검색 결과가 없어요")   # 결과 없음 문구 (새벽곳간 · 한바구니)

_DIGITS = re.compile(r"[0-9]+")
_BOOLS = {"true": True, "false": False}
# data-* 속성을 camelCase 이름으로 읽는다 (data-pack-qty → packQty). 계약 칸 이름과 같다
_DATASET = "el => ({ ...el.dataset })"
_DATASETS = "els => els.map((el) => ({ ...el.dataset }))"
_CARDS = "els => els.map((el) => ({ facts: { ...el.dataset }, name: el.getAttribute('aria-label') }))"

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
    except ValidationError as error:                # 오류 글에는 화면 값이 들어가 틀린 칸 이름만 남긴다
        fields = sorted({".".join(str(part) for part in e["loc"][-2:]) for e in error.errors()})
        raise ReadFailed(f"값이 계약과 다름: {', '.join(fields)}") from None


async def _read(command: ExecutorCommand, now: Now, read: Callable[[], Awaitable[ExecutorResult]]) -> ExecutorResult:
    """read 를 돌리고, 읽지 못하면(시간 초과 포함) FAILED · LOOKUP_ERROR 로 바꾼다."""
    try:
        try:
            return await read()
        except PlaywrightError as error:            # 오류 글에는 주소가 들어가 종류만 남긴다
            raise ReadFailed(type(error).__name__) from None
    except ReadFailed as failure:
        logger.warning("화면을 읽지 못해 LOOKUP_ERROR 로 보고합니다: %s %s %s",
                       command.command_id, command.type.value, failure)
        return failed_result(command, ResultErrorCode.LOOKUP_ERROR, now())


async def read_product(command: LookupProductCommand, session: MallSession, now: Now = _now) -> ExecutorResult:
    """지금 화면(상품 상세)에서 LOOKUP_PRODUCT 결과를 만든다. 기다리는 시간은 세션의 화면 대기 시간이다."""
    page = session.page
    goods = page.locator(GOODS)
    missing = page.get_by_role("heading", name=NOT_FOUND_HEADING)

    async def read() -> ExecutorResult:
        await goods.or_(missing).first.wait_for(state="attached")
        if await missing.count():
            return failed_result(command, ResultErrorCode.PRODUCT_NOT_FOUND, now())
        if await goods.count() != 1:
            raise ReadFailed("값 블록이 하나가 아님")
        facts = await goods.evaluate(_DATASET)
        options = await goods.locator(OPTION).evaluate_all(_DATASETS)
        data = product_data(facts, options, name_from_title(await page.title()))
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
