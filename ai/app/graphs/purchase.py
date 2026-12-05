"""발주 제안 그래프(app/graphs/purchase_item.py)가 쓰는 공통 부분: 결과 종류 · 한도 · 선택기(LLM) · 단위 환산 · 옵션 · 검색어 · 글자 줄이기.

- 후보 고르기만 선택기(LLM)가 한다: 검색 결과의 상품명을 보고 이 품목으로 쓸 수 있는 상품을 고른다. 가격 · 판매자는 보여 주지 않는다.
  선택기 답은 믿지 않는다: 검색 결과에 없는 번호는 그래프가 버리고, 조회는 쇼핑몰마다 MAX_CANDIDATE_LOOKUPS 번까지만 한다.
- 수량 · 금액 · 가격 기준 · 도착일 · 대체 허용 조건은 Spring 검증 API 가 다시 계산한다.
"""

from decimal import ROUND_CEILING, Decimal
from enum import StrEnum
from typing import Protocol

from langchain_core.exceptions import ModelRefusalError, OutputParserException
from langchain_core.language_models import BaseChatModel

from app.models.executor import Product
from app.models.purchase import CandidatePick, CandidateView, PurchaseContextItem, Substitutes
from app.models.purchase_item import CandidateLine
from app.prompts import render

MAX_CANDIDATE_LOOKUPS = 3                       # 품목 하나의 대안 후보를 다시 조회하는 횟수 한도 (거래처마다)
MAX_KEYWORD_LENGTH = 100                        # 실행기 SEARCH_PRODUCTS 검색어 길이 한도 (SearchProductsPayload)
MAX_CANDIDATES_SHOWN = 20                       # 품목 하나의 검색 결과 중 선택기(LLM)에 보여 주는 후보 수 한도
MAX_PROMPT_TEXT = 200                           # 프롬프트에 넣는 글 한 칸의 글자 수 한도 (쇼핑몰 상품명은 규격이 끝에 오는 일이 많아 넉넉히 둔다)
TITLE_MAX = 200                                 # 제안 제목 길이 한도 (Spring AgentSuggestionSaveRequest @Size). 넘으면 저장이 400 이다
SUMMARY_MAX = 500                               # 제안 요약 길이 한도 (같은 곳)
TITLE_NAME_MAX = 80                             # 제목에 쓰는 거래처명 · 품목명 길이 한도 (둘 다 한도까지 써도 제목이 TITLE_MAX 안이다)
ELLIPSIS = "…"
NOT_SET = "정하지 않음"
STORAGE_LABELS = {"ROOM": "실온", "REFRIGERATED": "냉장", "FROZEN": "냉동"}   # 보관 방식 코드 → 프롬프트에 쓰는 말

# 상품 포장 단위(실행기 packUnit, 쇼핑몰마다 표기가 다를 수 있다) → 품목 관리 단위로 바꾸는 배수
UNIT_FACTORS: dict[str, dict[str, Decimal]] = {
    "G": {"g": Decimal(1), "kg": Decimal(1000)},
    "ML": {"ml": Decimal(1), "l": Decimal(1000)},
    "EA": {"ea": Decimal(1), "개": Decimal(1)},
}


class PurchaseOutcome(StrEnum):
    SAVED = "SAVED"                             # 검증 통과 → PENDING 제안 저장 (승인할 수 있다)
    LOOKUP_STOPPED = "LOOKUP_STOPPED"           # 로그인 필요 · 조회 오류 → 품절과 구분해 멈춘다 (저장 안 함)
    NO_PLAN = "NO_PLAN"                         # 쓸 수 있는 후보가 없음 (저장 안 함)
    VALIDATION_FAILED = "VALIDATION_FAILED"     # Spring 검증 실패 (저장 안 함. 승인할 수 없다)


# 검증에서 떨어졌을 때 고칠 수 있는 코드 (계약 README 검증 응답). 그 밖의 코드 · 계획 전체의 문제는 작업을 실패로 끝낸다
#   지정 상품: 확인된 사유가 되어 대안을 찾는다 / 대안: 그 후보만 빼고 예비로 채운다
REVISABLE_DESIGNATED = frozenset({"PRICE_LIMIT_EXCEEDED", "ARRIVAL_TOO_LATE"})
REVISABLE_ALTERNATIVE = REVISABLE_DESIGNATED | {"SUBSTITUTE_NOT_ALLOWED"}
MAX_VALIDATIONS = 3                             # 한 작업에서 Spring 검증을 부르는 횟수 한도


class CandidatePickError(Exception):
    """선택기가 형식에 맞는 답을 주지 않았다 (모델 검사 실패 · 응답 없음 · 거절). 그 쇼핑몰만 대안 없이 넘어간다."""


class CandidatePicker(Protocol):
    """검색 결과에서 이 품목으로 쓸 수 있는 상품을 고르는 쪽. 실제로는 LLM, 테스트에서는 정해진 번호를 돌려주는 가짜."""

    def pick(self, item_name: str, substitutes: Substitutes | None, candidates: list[CandidateView]) -> list[str]:
        """쓸 수 있는 상품의 productId 를 잘 맞는 순서로. 없으면 빈 목록. 형식 오류면 CandidatePickError.

        받는 것은 품목명 · 대체 허용 조건 · 후보의 상품 번호 · 상품명뿐이다. 가격 · 수량 · 가격 기준 · 판매자는 넘기지 않는다.
        """
        ...


def units_per_order(product: Product, item_unit: str) -> Decimal | None:
    """상품 1개에 든 양을 품목 관리 단위로. 바꿀 수 없는 단위면 None."""
    factor = UNIT_FACTORS[item_unit].get(product.pack_unit.strip().lower())
    return None if factor is None else Decimal(product.pack_qty) * factor


def order_qty(need_qty: Decimal, per_order: Decimal) -> int:
    """필요량을 채우는 상품 개수 = ⌈필요량 ÷ 상품 1개에 든 양⌉ (Spring QTY_MISMATCH 와 같은 식)."""
    return int((need_qty / per_order).to_integral_value(rounding=ROUND_CEILING))


def pick_option(product: Product, wanted: str | None) -> tuple[bool, str | None]:
    """(옵션을 정했는지, 살 옵션). 정하지 못하면 (False, None) 이고 그 상품은 계획하지 않는다 (OPTION_UNKNOWN).

    - 설정한 옵션이 있으면: 상품에 그 옵션이 있을 때만 그것 (상품에 옵션이 없어도 정하지 못한 것이다)
    - 설정이 없으면: 상품에 옵션이 없으면 None(옵션 없이 산다, 연동 거래처 상품), 하나뿐이면 그것, 여럿이면 짐작하지 않는다
    Spring 검증 PRODUCT_MISMATCH 와 같은 기준이다 (docs/rules/domain.md 발주 제안: 옵션이 있으면 그중 하나, 없으면 null).
    """
    option_ids = [option.option_id for option in product.options]
    if wanted is not None:
        return (True, wanted) if wanted in option_ids else (False, None)
    if not option_ids:
        return True, None
    return (True, option_ids[0]) if len(option_ids) == 1 else (False, None)


def search_keyword(item: PurchaseContextItem) -> str:
    """구매 설정의 검색어, 비어 있으면 품목명 (계약 흐름 2). 둘 다 비면 빈 문자열 (검색하지 않는다)."""
    configured = (item.purchase_config.search_keyword if item.purchase_config else None) or ""
    return (configured.strip() or item.name.strip())[:MAX_KEYWORD_LENGTH]


def fits_item(item: PurchaseContextItem, line: CandidateLine) -> bool:
    """대안 후보가 품목의 필요일 · 최대 가격 안인지 미리 본다 (모르는 기준은 보지 않는다).

    Spring 검증이 같은 것을 다시 본다. 여기서 미리 거르는 것은, 맞지 않는 대안 하나 때문에 계획 전체가 검증에서 떨어지지 않게 하려는 것이다.
    """
    if item.needed_by is not None and line.expected_arrival > item.needed_by:
        return False
    max_price = item.purchase_config.max_unit_price if item.purchase_config else None
    return max_price is None or line.unit_price / line.units_per_order <= max_price


def text_length(text: str) -> int:
    """Spring(@Size)이 세는 글자 수. Java 는 이모지처럼 기본 평면 밖 글자를 2 로 센다 (Python len 은 1)."""
    return sum(2 if ord(char) > 0xFFFF else 1 for char in text)


def shorten(text: str, limit: int) -> str:
    """limit 안이면 그대로, 넘으면 끝을 잘라 … 를 붙인다 (… 를 넣어 limit 이하). 글자를 반으로 자르지 않는다."""
    if text_length(text) <= limit:
        return text
    kept, used = [], text_length(ELLIPSIS)
    for char in text:
        used += text_length(char)
        if used > limit:
            break
        kept.append(char)
    return "".join(kept).rstrip() + ELLIPSIS


def _one_line(text: str) -> str:
    """프롬프트 한 칸에 넣을 수 있게: 줄바꿈 · 칸 구분자(|)를 공백으로 바꾸고 길이를 자른다."""
    return " ".join(text.replace("|", " ").split())[:MAX_PROMPT_TEXT]


def table_safe(product_id: str) -> bool:
    """상품 번호를 프롬프트 표에 그대로 넣어도 되는지. 번호는 답과 그대로 맞춰 봐야 해서 고쳐 쓰지 않는다."""
    return not any(char in product_id for char in "\r\n|")


def build_pick_prompt(item_name: str, substitutes: Substitutes | None, candidates: list[CandidateView]) -> str:
    """대안 후보 고르기 프롬프트 (prompts/purchase-pick.md). 가격 · 배송비 · 수량 · 판매자는 넣지 않는다."""

    def condition(values: list[str] | None) -> str:
        return ", ".join(_one_line(value) for value in values) if values else NOT_SET

    storage_types = substitutes.storage_types if substitutes else None
    return render(
        "purchase-pick",
        max_picks=str(MAX_CANDIDATE_LOOKUPS),
        item_name=_one_line(item_name),
        brands=condition(substitutes.brands if substitutes else None),
        specs=condition(substitutes.specs if substitutes else None),
        storage_types=condition([STORAGE_LABELS[value] for value in storage_types] if storage_types else None),
        candidates="\n".join(f"{c.product_id} | {_one_line(c.name)}" for c in candidates),
    )


class LlmCandidatePicker:
    """LLM 구조화 출력으로 CandidatePick 을 받는다. 테스트에서는 쓰지 않는다 (실제 모델 = 과금).

    쿠폰 LlmConditionWriter 와 같은 방식: 형식 오류 · 모델 거절만 CandidatePickError 로 바꾸고,
    네트워크 · API 오류는 그대로 올려서 작업 실행기가 재시도한다. format_errors 는 회사 SDK 별 형식 실패 오류다.
    """

    def __init__(self, chat_model: BaseChatModel, format_errors: tuple[type[Exception], ...] = ()):
        self._structured = chat_model.with_structured_output(CandidatePick, method="json_schema")
        # ValueError: 구조화 출력 파서가 결과를 못 찾을 때 (ValidationError · OutputParserException 도 ValueError 다)
        self._format_errors = (ValueError, OutputParserException, ModelRefusalError, *format_errors)

    def pick(self, item_name: str, substitutes: Substitutes | None, candidates: list[CandidateView]) -> list[str]:
        candidates = [c for c in candidates if table_safe(c.product_id)]
        if not candidates:
            return []                           # 보여 줄 후보가 없으면 모델을 부르지 않는다 (과금)
        prompt = build_pick_prompt(item_name, substitutes, candidates)   # 프롬프트 파일 오류가 형식 오류로 숨지 않게 try 밖에서 만든다
        try:
            picked = self._structured.invoke(prompt)
        except self._format_errors as exc:
            raise CandidatePickError("모델 출력이 후보 선택 형식에 맞지 않습니다") from exc
        if not isinstance(picked, CandidatePick):   # 응답 없음(None) · 모델 객체가 아닌 값
            raise CandidatePickError("모델이 후보 선택을 돌려주지 않았습니다")
        return picked.product_ids
