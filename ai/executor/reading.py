"""화면에서 결과 읽기 (#462). contracts/executor/README.md "data 모양".

데모 쇼핑몰이 화면에 넣어 둔 data-* 속성을 고정 코드로 읽는다 (demo-mall/README.md "실행기가 읽는 값", #516).
화면 문장을 해석하지 않고, 모델도 부르지 않는다. 읽은 값은 결과 모델로 검사한다.

- read_product: LOOKUP_PRODUCT. 상품 상세의 [data-goods] 블록과 그 안의 [data-option]
  - 블록이 나타남 → SUCCEEDED + 상품 (품절이면 inStock false · 도착 예정일 null)
  - "페이지를 찾을 수 없어요" 제목 → FAILED · PRODUCT_NOT_FOUND
  - 시간 안에 둘 다 없음 · 값이 빠지거나 틀림 · 명령과 다른 상품 → FAILED · LOOKUP_ERROR

🚨 가정: 상품 이름(name)은 data-* 속성에 없어서 브라우저 탭 제목 "상품 이름 - 쇼핑몰 이름" 에서 마지막 " - " 앞을 읽는다
(demo-mall/src/app/layout.js 의 title.template). 쇼핑몰에 data-name 이 생기면 그쪽으로 바꾼다.

로그에는 명령 번호와 이유만 남긴다. 판매자 이름 같은 화면 값은 남기지 않는다 (개인 판매자는 실명일 수 있다).
"""

import logging
import re
from collections.abc import Callable
from datetime import UTC, datetime

from playwright.async_api import Error as PlaywrightError
from pydantic import ValidationError

from app.models.executor import (
    RESULT_ADAPTER,
    CommandType,
    ExecutorResult,
    LookupProductCommand,
    ResultErrorCode,
    ResultStatus,
)
from executor.commands import failed_result
from executor.session import MallSession

logger = logging.getLogger(__name__)

GOODS = "[data-goods]"                          # 상품 상세의 값 블록 (보이지 않음. 화면이 뜬 뒤 한 번에 생긴다)
OPTION = "[data-option]"                        # 그 안의 옵션 하나
NOT_FOUND_HEADING = "페이지를 찾을 수 없어요"     # 없는 상품 화면 (demo-mall/src/app/not-found.js)
TITLE_SEPARATOR = " - "                         # 탭 제목 "상품 이름 - 쇼핑몰 이름"

_DIGITS = re.compile(r"[0-9]+")
_BOOLS = {"true": True, "false": False}
# 블록과 옵션의 data-* 속성을 camelCase 이름으로 읽는다 (data-pack-qty → packQty). 계약 칸 이름과 같다
_DATASET = "el => ({ ...el.dataset })"
_DATASETS = "els => els.map((el) => ({ ...el.dataset }))"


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


async def read_product(command: LookupProductCommand, session: MallSession,
                       now: Callable[[], datetime] = lambda: datetime.now(UTC)) -> ExecutorResult:
    """지금 화면(상품 상세)에서 LOOKUP_PRODUCT 결과를 만든다. 기다리는 시간은 세션의 화면 대기 시간이다."""
    page = session.page
    goods = page.locator(GOODS)
    missing = page.get_by_role("heading", name=NOT_FOUND_HEADING)
    try:
        try:
            await goods.or_(missing).first.wait_for(state="attached")
            if await missing.count():
                return failed_result(command, ResultErrorCode.PRODUCT_NOT_FOUND, now())
            if await goods.count() != 1:
                raise ReadFailed("값 블록이 하나가 아님")
            facts = await goods.evaluate(_DATASET)
            options = await goods.locator(OPTION).evaluate_all(_DATASETS)
            title = await page.title()
        except PlaywrightError as error:            # 시간 초과 포함. 오류 글에는 주소가 들어가 종류만 남긴다
            raise ReadFailed(type(error).__name__) from None
        data = product_data(facts, options, name_from_title(title))
        if data["productId"] != command.payload.product_id:
            raise ReadFailed("명령과 다른 상품")
        try:
            return RESULT_ADAPTER.validate_python({
                "commandId": command.command_id,
                "storeId": command.store_id,
                "type": CommandType.LOOKUP_PRODUCT,
                "status": ResultStatus.SUCCEEDED,
                "errorCode": None,
                "finishedAt": now(),
                "data": data,
            })
        except ValidationError as error:            # 오류 글에는 화면 값이 들어가 틀린 칸 이름만 남긴다
            fields = sorted({".".join(str(part) for part in e["loc"][-2:]) for e in error.errors()})
            raise ReadFailed(f"값이 계약과 다름: {', '.join(fields)}") from None
    except ReadFailed as failure:
        logger.warning("상품 화면을 읽지 못해 LOOKUP_ERROR 로 보고합니다: %s %s", command.command_id, failure)
        return failed_result(command, ResultErrorCode.LOOKUP_ERROR, now())
