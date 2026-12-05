"""발주 제안 그래프 (#39). docs/rules/ai.md 발주 제안, contracts/purchase-suggest/README.md.

    START ─(이미 끝난 작업)────────────────────────────────────────────→ END
      └→ load_context → check_item ─(지정 상품 사용 가능 · 계획에서 뺌)─┐
                          ↑  │ (품절 · 상품 없음 · 지정 안 함 = 확인된 사유)   │
                          │  └→ search_alternative → pick_candidates → lookup_candidate ↺ (후보마다, 최대 3번)
                          └──(다음 품목)──────────────────────────────┘
                          └→ make_plan ─(계획에 넣을 품목 없음)──────────→ END  NO_PLAN (저장 안 함)
                                └→ validate ─(통과)→ save → END  SAVED (PENDING)
                                      └─(실패)→ revise ─(고칠 수 없음 · 검증 3번째)─→ END  VALIDATION_FAILED (저장 안 함)
                                                  └─(고침)→ 대안 찾기(search_alternative …) 또는 make_plan → validate
                                                            (고치고 나서 남은 줄이 없으면 make_plan 에서 NO_PLAN)
    조회 · 검색 어디서든 로그인 필요 · 조회 오류면 → END  LOOKUP_STOPPED (저장 안 함)

대안을 찾는 확인된 사유는 둘로 나뉜다: 상품 조회에서 아는 것(품절 · 상품 없음 · 지정 상품 없음)과
Spring 검증에서 아는 것(지정 상품이 가격 기준 초과 · 도착 늦음). 뒤쪽은 revise 가 검증 결과를 보고 대안 찾기로 보낸다.
- 검증에서 대안 줄이 떨어지면(가격 · 도착 · 대체 조건) 조회해 둔 다음 후보로 바꾼다. 그 밖의 검증 실패는 고치지 않고 실패로 끝낸다.
  검증은 MAX_VALIDATIONS 번까지만 부른다.
- 대안은 사유가 확인된 품목만 찾는다. 로그인 필요 · 조회 오류는 품절이 아니다.
  대안을 찾지 않고 작업을 멈춘다 (docs/rules/domain.md 발주 · 구매 3).
- 대안은 주 거래처(이 작업의 거래처) 안에서 먼저 찾는다. 쓸 수 있는 대안이 없을 때만 사장님이 지정한 쇼핑몰
  (맥락 alternativeSuppliers, 품목당 MAX_ALTERNATIVE_SUPPLIERS 곳까지)을 모두 찾아 총비용이 가장 싼 것을 고른다 (#422).
  다른 쇼핑몰에서 고른 품목은 이 작업의 계획에 넣지 않고 handoffs 에 남긴다 (한 제안 = 한 거래처).
  🚨 handoffs 를 Spring 에 넘기는 방법은 #422 에서 정한다. 그 전까지는 근거(evidence.checks)에만 남는다.
- 후보 고르기만 선택기(LLM)가 한다: 검색 결과의 상품명을 보고 이 품목으로 쓸 수 있는 상품을 고른다. 가격 · 판매자는 보여 주지 않는다.
  선택기 답은 믿지 않는다: 검색 결과에 없는 번호 · 품절 · 지정 상품은 버리고, 조회는 품목당 MAX_CANDIDATE_LOOKUPS 번까지만 한다.
- 싼 것 고르기는 코드가 한다: 다시 조회한 후보 중 쓸 수 있는 것(필요일 · 최대 가격 안)에서 배송비를 포함한 총비용이 가장 싼 것.
  한 주문에 같은 상품이 두 줄 들어가지 않게, 다른 품목의 지정 상품 · 이미 계획한 상품은 후보에서 뺀다.
  두 품목의 지정 상품 · 옵션이 같으면 검증 전에 앞 품목만 계획하고 뒤 품목은 뺀다 (DUPLICATE_PRODUCT).
- 수량 · 금액 · 가격 기준 · 도착일 · 대체 허용 조건은 Spring 검증 API 가 다시 계산한다.
- 조회 · 검색 · 후보 고르기는 한 번에 한 단계씩 한다. 호출 하나가 최대 1분까지 걸릴 수 있어, 단계마다 체크포인트 · 작업 기한 연장이 되게 한다.
- 검증을 통과한 계획만 저장한다. 쿠폰과 달리 보류(NEEDS_FIX) 제안을 만들지 않는다 (승인할 수 없는 제안을 남기지 않는다).
- 같은 jobId(thread)로 다시 실행해도, 이미 끝난 작업이면 아무것도 하지 않는다 (중복 저장 방지).
"""

import logging
from datetime import UTC, datetime
from decimal import ROUND_CEILING, Decimal
from enum import StrEnum
from typing import Any, Protocol, TypedDict

from langchain_core.exceptions import ModelRefusalError, OutputParserException
from langchain_core.language_models import BaseChatModel
from langchain_core.runnables import RunnableConfig
from langgraph.graph import END, START, StateGraph
from pydantic import ValidationError

from app.clients.spring import SpringClient
from app.models.executor import (
    LookupProductPayload,
    LookupProductResult,
    Product,
    ResultErrorCode,
    ResultStatus,
    SearchProductsPayload,
)
from app.models.purchase import (
    Alternative,
    CandidatePick,
    CandidateView,
    PlanItem,
    ProductLookupRequest,
    ProductSearchRequest,
    PurchaseContext,
    PurchaseContextItem,
    PurchasePayload,
    PurchasePlan,
    PurchaseValidation,
    Substitutes,
)
from app.models.suggestion import SuggestionSave
from app.prompts import render
from app.tracing import TRACE_ID_KEY

logger = logging.getLogger(__name__)

ENTRY_NODE = "load_context"                     # 처음 실행하는 노드 (작업 실행기가 첫 진행 보고에 쓴다)
GRAPH_VERSION = "purchase-suggest/2"            # 2: 지정 쇼핑몰 대안 (#422)
MAX_CANDIDATE_LOOKUPS = 3                       # 품목 하나의 대안 후보를 다시 조회하는 횟수 한도 (거래처마다)
MAX_ALTERNATIVE_SUPPLIERS = 3                   # 품목 하나의 대안을 찾는 지정 쇼핑몰 수 한도 (쇼핑몰마다 검색 · 선택기 1번 · 조회 최대 3번)
MAX_KEYWORD_LENGTH = 100                        # 실행기 SEARCH_PRODUCTS 검색어 길이 한도 (SearchProductsPayload)
MAX_CANDIDATES_SHOWN = 20                       # 품목 하나의 검색 결과 중 선택기(LLM)에 보여 주는 후보 수 한도
MAX_PROMPT_TEXT = 200                           # 프롬프트에 넣는 글 한 칸의 글자 수 한도 (쇼핑몰 상품명은 규격이 끝에 오는 일이 많아 넉넉히 둔다)
TITLE_MAX = 200                                 # 제안 제목 길이 한도 (Spring AgentSuggestionSaveRequest @Size). 넘으면 저장이 400 이다
SUMMARY_MAX = 500                               # 제안 요약 길이 한도 (같은 곳)
TITLE_NAME_MAX = 80                             # 제목에 쓰는 거래처명 · 품목명 길이 한도 (둘 다 한도까지 써도 제목이 TITLE_MAX 안이다)
SUMMARY_NAME_MAX = 40                           # 요약에 쓰는 품목명 길이 한도 (가장 긴 사유여도 묶음마다 한 품목은 들어간다)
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
    NO_PLAN = "NO_PLAN"                         # 필요량이 있는 품목 중 계획에 넣을 수 있는 것이 없음 (저장 안 함)
    VALIDATION_FAILED = "VALIDATION_FAILED"     # Spring 검증 실패 (저장 안 함. 승인할 수 없다)


class CheckOutcome(StrEnum):
    """품목마다 지정 상품을 확인한 결과 (evidence.checks[].outcome, 계약 README 제안 저장).

    planned 와 함께 읽는다: 대안을 찾는 사유(SEARCHABLE)는 planned=true 면 대안 상품으로 계획했고, false 면 쓸 수 있는 대안이 없었다.
    """

    OK = "OK"
    OUT_OF_STOCK = "OUT_OF_STOCK"                   # 조회 성공 · 품절
    PRODUCT_NOT_FOUND = "PRODUCT_NOT_FOUND"         # 상품 없음 · 거래 중단
    NO_DESIGNATED_PRODUCT = "NO_DESIGNATED_PRODUCT"  # 지정 상품을 정하지 않아 검색으로 고른다
    PRICE_LIMIT_EXCEEDED = "PRICE_LIMIT_EXCEEDED"   # 지정 상품이 Spring 검증에서 가격 기준을 넘음
    ARRIVAL_TOO_LATE = "ARRIVAL_TOO_LATE"           # 지정 상품이 Spring 검증에서 필요일까지 못 옴
    DESIGNATED_URL_ONLY = "DESIGNATED_URL_ONLY"     # 주소만 있음. 주소로 조회할 방법이 정해지기 전까지 검색으로 바꿔 사지 않는다
    UNIT_UNKNOWN = "UNIT_UNKNOWN"                   # 상품 포장 단위를 품목 관리 단위로 바꿀 수 없음
    OPTION_UNKNOWN = "OPTION_UNKNOWN"               # 살 옵션을 정할 수 없음 (설정한 옵션이 상품에 없음 · 설정이 없고 상품 옵션이 여럿)
    PRODUCT_DATA_INVALID = "PRODUCT_DATA_INVALID"   # 조회 결과를 계획에 쓸 수 없음 (다른 상품 번호 · 빈 이름 · 빈 판매자)
    DUPLICATE_PRODUCT = "DUPLICATE_PRODUCT"         # 앞 품목이 같은 상품 · 옵션을 이미 계획함 (한 주문에 한 줄만, Spring 검증과 같은 코드)


# 대안을 찾아도 되는 확인된 사유 (계약 alternative.reason). 앞 셋은 상품 조회에서, 뒤 둘은 Spring 검증에서 안다
SEARCHABLE = frozenset({
    CheckOutcome.OUT_OF_STOCK,
    CheckOutcome.PRODUCT_NOT_FOUND,
    CheckOutcome.NO_DESIGNATED_PRODUCT,
    CheckOutcome.PRICE_LIMIT_EXCEEDED,
    CheckOutcome.ARRIVAL_TOO_LATE,
})
# 검증에서 떨어졌을 때 고칠 수 있는 코드 (계약 README 검증 실패 뒤). 그 밖의 코드 · 품목 번호 없는 문제는 작업을 실패로 끝낸다
#   지정 상품 줄: 확인된 사유가 되어 대안을 찾는다 / 대안 줄: 그 대안을 버리고 조회해 둔 다음 후보로 바꾼다
REVISABLE_DESIGNATED = frozenset({"PRICE_LIMIT_EXCEEDED", "ARRIVAL_TOO_LATE"})
REVISABLE_ALTERNATIVE = REVISABLE_DESIGNATED | {"SUBSTITUTE_NOT_ALLOWED"}
MAX_VALIDATIONS = 3                             # 한 작업에서 Spring 검증을 부르는 횟수 한도
# 대안 찾기 단계(state.alt.stage) → 그 단계를 하는 노드
ALT_STAGES = {"SEARCH": "search_alternative", "PICK": "pick_candidates", "LOOKUP": "lookup_candidate"}


class CandidatePickError(Exception):
    """선택기가 형식에 맞는 답을 주지 않았다 (모델 검사 실패 · 응답 없음 · 거절). 그 품목만 대안 없이 넘어간다."""


class CandidatePicker(Protocol):
    """검색 결과에서 이 품목으로 쓸 수 있는 상품을 고르는 쪽. 실제로는 LLM, 테스트에서는 정해진 번호를 돌려주는 가짜."""

    def pick(self, item_name: str, substitutes: Substitutes | None, candidates: list[CandidateView]) -> list[str]:
        """쓸 수 있는 상품의 productId 를 잘 맞는 순서로. 없으면 빈 목록. 형식 오류면 CandidatePickError.

        받는 것은 품목명 · 대체 허용 조건 · 후보의 상품 번호 · 상품명뿐이다. 가격 · 수량 · 가격 기준 · 판매자는 넘기지 않는다.
        """
        ...


class PurchaseState(TypedDict, total=False):
    """그래프가 단계마다 주고받는 값. 체크포인트(DB)에 저장되므로 Pydantic 객체 대신 JSON 으로 바꾼 dict 를 담는다."""

    # 시작할 때 넣는 값
    job_id: int
    workflow_key: str
    # 단계를 지나며 채워지는 값
    context: dict[str, Any]
    checks: list[dict[str, Any]]                # 필요량이 있는 품목마다 { itemId, productRef, outcome, planned }. 확인한 순서
    lines: list[dict[str, Any]]                 # 계획에 넣을 줄 (PlanItem JSON)
    # 지금 대안을 찾는 품목 (없으면 None):
    # { itemId, reason, designatedRef, stage: SEARCH · PICK · LOOKUP, found: [CandidateView], candidates: [productId], lines: [PlanItem],
    #   supplierId: 지금 찾는 지정 쇼핑몰 (주 거래처면 None), malls: 아직 찾지 않은 지정 쇼핑몰, mallLines: [{ supplierId, line }] }
    alt: dict[str, Any] | None
    # 지정 쇼핑몰에서 고른 품목 (이 작업의 계획에는 넣지 않는다): [{ itemId, supplierId, reason, designatedRef, line: PlanItem }]
    handoffs: list[dict[str, Any]]
    queue: list[dict[str, Any]]                 # 검증에서 떨어져 대안을 찾아야 하는 품목들 (alt 와 같은 모양, 차례로 alt 가 된다)
    spares: dict[str, list[dict[str, Any]]]     # 품목 번호(글자) → 조회해 두고 쓰지 않은 대안 줄 (총비용이 싼 순서)
    plan: dict[str, Any]                        # 검증에 보낼 계획 (계획에 넣을 줄이 있을 때만)
    validation: dict[str, Any]                  # 마지막 검증 결과
    validations: int                            # 검증을 부른 횟수
    stop_reason: str                            # LOOKUP_STOPPED 일 때 실행기 결과 코드 (로그 · 디버깅용)
    outcome: str
    suggestion_id: int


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


def needed_items(context: PurchaseContext) -> list[PurchaseContextItem]:
    """필요량이 0 보다 큰 품목 (맥락 순서). 필요량이 None(모름)이거나 0 이면 계획에 넣지 않는다."""
    return [item for item in context.items if item.need_qty is not None and item.need_qty > 0]


def alternative_mall_ids(context: PurchaseContext) -> list[int]:
    """대안을 찾을 지정 쇼핑몰 (맥락 순서, MAX_ALTERNATIVE_SUPPLIERS 곳까지). 작업 거래처 자신 · 같은 쇼핑몰 두 번은 건너뛴다."""
    ids = [context.supplier.supplier_id]
    for mall in context.alternative_suppliers:
        if mall.supplier_id not in ids:
            ids.append(mall.supplier_id)
    return ids[1:MAX_ALTERNATIVE_SUPPLIERS + 1]


def search_keyword(item: PurchaseContextItem) -> str:
    """구매 설정의 검색어, 비어 있으면 품목명 (계약 흐름 2). 둘 다 비면 빈 문자열 (검색하지 않는다)."""
    configured = (item.purchase_config.search_keyword if item.purchase_config else None) or ""
    return (configured.strip() or item.name.strip())[:MAX_KEYWORD_LENGTH]


def by_total_cost(lines: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """필요량을 채우는 총비용(수량 × 가격 + 배송비)이 싼 순서. 같으면 먼저 온(선택기가 더 맞다고 한) 줄이 앞이다.

    수량은 이미 상품 포장을 관리 단위로 바꿔 올림한 값이다 (docs/rules/domain.md 발주 · 구매 4: 배송비를 포함한 총비용으로 비교).
    """
    return sorted(lines, key=total_cost)


def total_cost(line: dict[str, Any]) -> Decimal:
    """줄 하나로 필요량을 채우는 총비용 = 수량 × 가격 + 배송비."""
    return line["qty"] * line["unitPrice"] + line["shippingFee"]


def fits_item(item: PurchaseContextItem, line: PlanItem) -> bool:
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


def list_within(label: str, entries: list[str], budget: int) -> str:
    """'label: 가, 나 외 2개'. budget 안에 드는 만큼만 앞에서부터 나열하고 나머지는 개수로 줄인다 (첫 항목은 항상 쓴다)."""
    shown = len(entries)
    while True:
        text = f"{label}: {', '.join(entries[:shown])}"
        if shown < len(entries):
            text += f" 외 {len(entries) - shown}개"
        if shown == 1 or text_length(text) <= budget:
            return text
        shown -= 1


def build_title(context: PurchaseContext, plan: PurchasePlan) -> str:
    """예) 쿠팡 발주 (원두 외 1개). 긴 거래처명 · 품목명은 줄여 제목 한도(TITLE_MAX) 안에 맞춘다."""
    names = {item.item_id: item.name for item in context.items}
    supplier = shorten(context.supplier.name, TITLE_NAME_MAX)
    first = shorten(names[plan.items[0].item_id], TITLE_NAME_MAX)
    rest = len(plan.items) - 1
    return f"{supplier} 발주 ({first} 외 {rest}개)" if rest else f"{supplier} 발주 ({first})"


# 지정 상품을 쓰지 못한 이유 (요약 문장용)
REASON_TEXT = {
    CheckOutcome.OUT_OF_STOCK: "지정 상품 품절",
    CheckOutcome.PRODUCT_NOT_FOUND: "지정 상품 없음",
    CheckOutcome.NO_DESIGNATED_PRODUCT: "지정 상품을 정하지 않음",
    CheckOutcome.PRICE_LIMIT_EXCEEDED: "지정 상품이 가격 기준을 넘음",
    CheckOutcome.ARRIVAL_TOO_LATE: "지정 상품이 필요일까지 오지 않음",
    CheckOutcome.DESIGNATED_URL_ONLY: "지정 상품 주소만 있음",
    CheckOutcome.UNIT_UNKNOWN: "상품 포장 단위 확인 필요",
    CheckOutcome.OPTION_UNKNOWN: "상품 옵션 확인 필요",
    CheckOutcome.PRODUCT_DATA_INVALID: "상품 정보 확인 필요",
    CheckOutcome.DUPLICATE_PRODUCT: "다른 품목과 같은 상품",
}
REPLACED_LABEL = "대안 상품으로 고른 품목"
MISSING_LABEL = "이번 발주에서 빠진 품목"
SUMMARY_SEPARATOR = " / "


def build_summary(context: PurchaseContext, checks: list[dict[str, Any]]) -> str | None:
    """대안으로 고른 품목과 계획에서 빠진 품목. 둘 다 없으면 None.

    예) 대안 상품으로 고른 품목: 원두 (지정 상품 품절) / 이번 발주에서 빠진 품목: 우유 (지정 상품 없음, 대안 없음)

    요약 한도(SUMMARY_MAX)를 넘으면 뒤쪽 품목을 '외 N개'로 줄인다. 품목마다의 결과는 줄이지 않고 evidence.checks 에 다 남는다.
    """
    names = {item.item_id: shorten(item.name, SUMMARY_NAME_MAX) for item in context.items}
    malls = {mall.supplier_id: shorten(mall.name, SUMMARY_NAME_MAX) for mall in context.alternative_suppliers}
    replaced, missing = [], []
    for check in checks:
        outcome = CheckOutcome(check["outcome"])
        if outcome == CheckOutcome.OK:
            continue
        text = REASON_TEXT[outcome]
        if check["planned"]:
            replaced.append(f"{names[check['itemId']]} ({text})")
        elif check.get("alternativeSupplierId"):    # 지정 쇼핑몰에서 대안을 찾아 이 발주에서는 뺐다 (#422)
            missing.append(f"{names[check['itemId']]} ({text}, {malls[check['alternativeSupplierId']]}에 대안 있음)")
        elif check.get("rejectedCode"):         # 대안을 찾았지만 Spring 검증에서 떨어졌다 ("대안 없음"과 구분한다)
            missing.append(f"{names[check['itemId']]} ({text}, 찾은 대안이 조건에 맞지 않음)")
        else:
            missing.append(f"{names[check['itemId']]} ({text}{', 대안 없음' if outcome in SEARCHABLE else ''})")
    if not replaced and not missing:
        return None
    if not missing:
        return list_within(REPLACED_LABEL, replaced, SUMMARY_MAX)
    if not replaced:
        return list_within(MISSING_LABEL, missing, SUMMARY_MAX)
    # 둘 다 있으면: 고른 품목 몫은 절반까지 잡아 두고, 빠진 품목(주문되지 않는 것)을 먼저 채운 뒤 남는 자리를 고른 품목에 준다
    room = SUMMARY_MAX - text_length(SUMMARY_SEPARATOR)
    reserved = min(text_length(list_within(REPLACED_LABEL, replaced, room)), room // 2)
    missing_text = list_within(MISSING_LABEL, missing, room - reserved)
    replaced_text = list_within(REPLACED_LABEL, replaced, room - text_length(missing_text))
    return replaced_text + SUMMARY_SEPARATOR + missing_text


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


def build_payload(plan: PurchasePlan, validation: PurchaseValidation) -> PurchasePayload:
    """검증을 통과한 계획 + Spring 이 계산한 줄 금액 · 총액. Spring 계산이 계획 줄과 맞지 않으면 저장하지 않는다."""
    if validation.calculated is None:
        raise ValueError("검증을 통과했는데 Spring 계산 금액이 없습니다")
    amounts = {line.item_id: line.line_amount for line in validation.calculated.items}
    missing = [line.item_id for line in plan.items if line.item_id not in amounts]
    if missing:
        raise ValueError(f"Spring 계산 금액에 계획 품목이 빠졌습니다: {missing}")
    return PurchasePayload(
        supplier_id=plan.supplier_id,
        items=[line.model_dump() | {"line_amount": amounts[line.item_id]} for line in plan.items],
        total_amount=validation.calculated.total_amount,
    )


def build_purchase_graph(spring: SpringClient, picker: CandidatePicker, checkpointer=None):
    """그래프를 조립한다. spring · picker 를 밖에서 넣어 주므로 테스트에서 가짜로 바꿀 수 있다."""

    def item_of(state: PurchaseState, item_id: int) -> PurchaseContextItem:
        return next(item for item in PurchaseContext.model_validate(state["context"]).items if item.item_id == item_id)

    def stopped(result) -> dict:
        """로그인 필요 · 조회 오류: 품절이 아니다. 대안을 찾지 않고 작업을 멈춘다."""
        return {"outcome": PurchaseOutcome.LOOKUP_STOPPED.value, "stop_reason": result.error_code.value}

    def finish_alt(state: PurchaseState, alt: dict[str, Any]) -> dict:
        """지금 거래처에서 대안 찾기를 끝낸다.

        - 주 거래처: 쓸 수 있는 후보가 있으면 가장 싼 것을 계획에 넣는다 (주 거래처 우선). 없으면 지정 쇼핑몰을 찾기 시작한다
        - 지정 쇼핑몰: 그 쇼핑몰의 후보를 모아 두고 다음 쇼핑몰로. 다 찾았으면 모든 쇼핑몰 후보 중 가장 싼 것을 handoffs 에 남긴다
        - 어디에도 없으면 품목을 뺀다
        주 거래처에서 쓰지 않은 후보는 남겨 둔다 (검증에서 이 대안이 떨어지면 다시 조회하지 않고 다음 후보를 쓴다).
        """
        if alt.get("supplierId") is None:
            if alt["lines"]:
                best, *spare = by_total_cost(alt["lines"])
                return _end_alt(state, alt, planned=True) | {
                    "lines": [*state["lines"], best],
                    "spares": state["spares"] | {str(alt["itemId"]): spare},
                }
            malls = alternative_mall_ids(PurchaseContext.model_validate(state["context"]))
        else:
            found = [{"supplierId": alt["supplierId"], "line": line} for line in alt["lines"]]
            alt = alt | {"mallLines": [*alt.get("mallLines", []), *found]}
            malls = alt.get("malls", [])
        if malls:                               # 다음 지정 쇼핑몰에서 같은 단계(검색 → 고르기 → 조회)를 다시 한다
            return {"alt": _new_alt(alt["itemId"], CheckOutcome(alt["reason"]), alt["designatedRef"]) | {
                "supplierId": malls[0], "malls": malls[1:], "mallLines": alt.get("mallLines", []),
                "rejectedCode": alt.get("rejectedCode"),
            }}
        mall_lines = alt.get("mallLines", [])
        if not mall_lines:
            return _end_alt(state, alt, planned=False)
        best = min(mall_lines, key=lambda found: total_cost(found["line"]))     # 같으면 앞 쇼핑몰 · 선택기가 앞에 둔 것
        handoff = {
            "itemId": alt["itemId"], "supplierId": best["supplierId"],
            "reason": alt["reason"], "designatedRef": alt["designatedRef"], "line": best["line"],
        }
        return _end_alt(state, alt, planned=False, mall_id=best["supplierId"]) | {
            "handoffs": [*state.get("handoffs", []), handoff],
        }

    def _end_alt(state: PurchaseState, alt: dict[str, Any], planned: bool, mall_id: int | None = None) -> dict:
        """이 품목의 대안 찾기를 끝낸다: 확인 결과를 남기고, 검증에서 떨어져 기다리는 품목(queue)이 있으면 다음 대안 찾기를 시작한다."""
        check = _check(alt["itemId"], alt["designatedRef"], CheckOutcome(alt["reason"]), planned=planned)
        if mall_id is not None:
            check["alternativeSupplierId"] = mall_id
        elif alt.get("rejectedCode"):           # 주 거래처 대안이 검증에서 떨어지고 지정 쇼핑몰에도 없었다
            check["rejectedCode"] = alt["rejectedCode"]
        queue = state["queue"]
        return {"checks": _put_check(state["checks"], check), "alt": queue[0] if queue else None, "queue": queue[1:]}

    # ---------- 노드 ----------

    def load_context(state: PurchaseState) -> dict:
        context = spring.get_purchase_context(state["job_id"])
        return {
            "context": context.model_dump(mode="json"),
            "checks": [], "lines": [], "alt": None, "queue": [], "spares": {}, "handoffs": [], "validations": 0,
        }

    def check_item(state: PurchaseState) -> dict:
        """아직 확인하지 않은 다음 품목 하나의 지정 상품을 확인한다."""
        item = needed_items(PurchaseContext.model_validate(state["context"]))[len(state["checks"])]
        config = item.purchase_config
        ref = config.product_ref if config else None
        if ref is None:
            if config and config.product_url:
                check = _check(item.item_id, None, CheckOutcome.DESIGNATED_URL_ONLY, planned=False)
                return {"checks": [*state["checks"], check]}
            return {"alt": _new_alt(item.item_id, CheckOutcome.NO_DESIGNATED_PRODUCT, None)}
        result = spring.lookup_product(state["job_id"], ProductLookupRequest(payload=LookupProductPayload(product_id=ref)))
        outcome, line = _line_from_lookup(item, ref, result, wanted_option=config.option_id, alternative=None)
        if outcome is None:
            return stopped(result)
        if outcome in SEARCHABLE:
            return {"alt": _new_alt(item.item_id, outcome, ref)}
        lines = [*state["lines"], line.model_dump(mode="json")] if line else state["lines"]
        return {"checks": [*state["checks"], _check(item.item_id, ref, outcome, planned=line is not None)], "lines": lines}

    def search_alternative(state: PurchaseState) -> dict:
        """지금 거래처(주 거래처 또는 지정 쇼핑몰)에서 검색한다. 재고가 있고, 같은 주문에 이미 들어갈 상품이 아닌 것만 후보다."""
        alt = state["alt"]
        keyword = search_keyword(item_of(state, alt["itemId"]))
        if not keyword:                         # 검색어도 품목명도 비었다: 어느 거래처에서도 찾을 수 없다
            return _end_alt(state, alt, planned=False)
        mall_id = alt.get("supplierId")
        result = spring.search_products(
            state["job_id"], ProductSearchRequest(supplier_id=mall_id, payload=SearchProductsPayload(keyword=keyword))
        )
        if result.status != ResultStatus.SUCCEEDED:
            return stopped(result)
        # 한 주문에 같은 상품이 두 줄이면 실행기 CREATE_CHECKOUT 가 거절한다. 그 주문에 이미 들어갈 상품은 후보에서 뺀다
        #   주 거래처: 다른 품목의 지정 상품 · 이미 계획한 상품 / 지정 쇼핑몰: 그 쇼핑몰로 이미 넘긴 상품 (다른 주문이 된다)
        if mall_id is None:
            context = PurchaseContext.model_validate(state["context"])
            taken = {item.purchase_config.product_ref for item in context.items if item.purchase_config}
            taken |= {line["productRef"] for line in state["lines"]}
        else:
            taken = {h["line"]["productRef"] for h in state.get("handoffs", []) if h["supplierId"] == mall_id}
        found = [
            CandidateView(product_id=p.product_id, name=p.name)
            for p in result.data.products
            if p.in_stock and p.product_id not in taken and table_safe(p.product_id)
        ][:MAX_CANDIDATES_SHOWN]                # 보여 줄 수 있는 후보 중 앞에서 이만큼만 선택기에 보여 준다 (비용 한도)
        if not found:
            return finish_alt(state, alt)
        return {"alt": alt | {"stage": "PICK", "found": [p.model_dump(mode="json") for p in found]}}

    def pick_candidates(state: PurchaseState) -> dict:
        """선택기(LLM)에게 쓸 수 있는 상품을 고르게 한다. 답은 검색 결과에 있는 번호만, 한도까지만 받는다."""
        alt = state["alt"]
        item = item_of(state, alt["itemId"])
        found = [CandidateView.model_validate(p) for p in alt["found"]]
        try:
            picked = picker.pick(item.name, item.purchase_config.substitutes if item.purchase_config else None, found)
        except CandidatePickError as exc:
            # 이 품목만 대안 없이 넘어간다. 모델 설정 문제로 매번 실패해도 알 수 있게 오류 종류를 남긴다 (프롬프트 · 응답은 남기지 않는다)
            logger.warning(
                "발주 제안 작업 %s: 품목 %s 의 대안 후보 선택 실패 (%s)",
                state["job_id"], alt["itemId"], type(exc.__cause__ or exc).__name__,
            )
            return finish_alt(state, alt)
        allowed = {p.product_id for p in found}
        picked = [pid for pid in picked if isinstance(pid, str)] if isinstance(picked, list) else []
        candidates = list(dict.fromkeys(pid for pid in picked if pid in allowed))[:MAX_CANDIDATE_LOOKUPS]
        if not candidates:
            return finish_alt(state, alt)
        return {"alt": alt | {"stage": "LOOKUP", "candidates": candidates}}

    def lookup_candidate(state: PurchaseState) -> dict:
        """다음 후보 하나를 다시 조회한다 (검색 결과에는 포장 · 옵션 · 도착 예정일이 없다)."""
        alt = state["alt"]
        product_id, *rest = alt["candidates"]
        item = item_of(state, alt["itemId"])
        result = spring.lookup_product(
            state["job_id"],
            ProductLookupRequest(supplier_id=alt.get("supplierId"), payload=LookupProductPayload(product_id=product_id)),
        )
        alternative = Alternative(reason=alt["reason"], designated_product_ref=alt["designatedRef"])
        outcome, line = _line_from_lookup(item, product_id, result, wanted_option=None, alternative=alternative)
        if outcome is None:
            return stopped(result)
        # 쓸 수 없는 후보(그사이 품절 · 옵션 여럿 · 단위 모름 · 필요일보다 늦음 · 최대 가격 초과)는 건너뛴다
        usable = line is not None and fits_item(item, line)
        alt = alt | {"candidates": rest, "lines": [*alt["lines"], line.model_dump(mode="json")] if usable else alt["lines"]}
        return {"alt": alt} if rest else finish_alt(state, alt)

    def make_plan(state: PurchaseState) -> dict:
        if not state["lines"]:
            return {"outcome": PurchaseOutcome.NO_PLAN.value}
        # 줄 순서는 맥락의 품목 순서로 맞춘다 (대안으로 바꾼 줄이 뒤로 밀리지 않게)
        order = {item["itemId"]: index for index, item in enumerate(state["context"]["items"])}
        lines = sorted(state["lines"], key=lambda line: order[line["itemId"]])
        # 한 주문에 같은 상품 · 옵션은 한 줄만 (실행기 CREATE_CHECKOUT). 두 품목의 지정 상품이 같으면 앞 품목만 계획하고 뒤 품목은 뺀다.
        # Spring 검증도 둘째 줄을 DUPLICATE_PRODUCT 로 거절하는데, 그 코드는 고칠 수 없는 실패라 작업 전체가 끝나므로 검증 전에 뺀다
        kept, seen, checks = [], set(), state["checks"]
        for line in lines:
            key = (line["productRef"], line["optionId"])
            if key in seen:
                checks = _put_check(checks, _check(line["itemId"], line["productRef"], CheckOutcome.DUPLICATE_PRODUCT, planned=False))
                continue
            seen.add(key)
            kept.append(line)
        plan = PurchasePlan(supplier_id=state["context"]["supplier"]["supplierId"], items=kept)
        return {"plan": plan.model_dump(mode="json"), "lines": kept, "checks": checks}

    def validate(state: PurchaseState) -> dict:
        validation = spring.validate_purchase_plan(state["job_id"], PurchasePlan.model_validate(state["plan"]))
        return {"validation": validation.model_dump(mode="json"), "validations": state["validations"] + 1}

    def revise(state: PurchaseState) -> dict:
        """검증에서 떨어진 계획을 고친다. 고칠 수 없으면 작업을 실패로 끝낸다 (저장하지 않는다).

        - 지정 상품 줄이 가격 기준 초과 · 도착 늦음: 확인된 사유다. 그 품목의 대안을 찾는다 (queue → alt)
        - 대안 줄이 가격 기준 초과 · 도착 늦음 · 대체 조건 위반: 조회해 둔 다음 후보로 바꾼다. 없으면 품목을 뺀다
        - 그 밖의 코드 · 품목 번호 없는 문제 · 검증 횟수 한도: 실패. 대안으로 풀 수 있는 문제가 아니다
        """
        issues = state["validation"]["issues"]
        lines = {line["itemId"]: line for line in state["lines"]}
        fixable = bool(issues) and all(
            issue["itemId"] in lines
            and issue["code"] in (REVISABLE_ALTERNATIVE if lines[issue["itemId"]]["alternative"] else REVISABLE_DESIGNATED)
            for issue in issues
        )
        if not fixable or state["validations"] >= MAX_VALIDATIONS:
            logger.warning(
                "발주 제안 작업 %s: 검증 %s번째 실패로 끝냄 (%s)",
                state["job_id"], state["validations"], sorted({issue["code"] for issue in issues}),
            )
            return {"outcome": PurchaseOutcome.VALIDATION_FAILED.value}

        first_code: dict[int, str] = {}         # 품목마다 첫 문제의 코드 (문제 목록 순서)
        for issue in issues:
            first_code.setdefault(issue["itemId"], issue["code"])
        checks, spares, queue = state["checks"], dict(state["spares"]), []
        malls = alternative_mall_ids(PurchaseContext.model_validate(state["context"]))
        # 떨어진 줄을 먼저 모두 뺀다. 남은 줄(통과한 줄 + 아래에서 바꿔 넣은 줄)이 쓰는 상품만 "이미 쓰는 상품"이다
        rejected = {item_id: lines.pop(item_id) for item_id in first_code}
        for item_id, code in first_code.items():
            if rejected[item_id]["alternative"] is None:
                queue.append(_new_alt(item_id, CheckOutcome(code), rejected[item_id]["productRef"]))
                continue
            used = {line["productRef"] for line in lines.values()}     # 다른 품목이 쓰는 상품은 다음 후보로 쓰지 않는다
            rest = [spare for spare in spares.get(str(item_id), []) if spare["productRef"] not in used]
            spares[str(item_id)] = rest[1:]
            if rest:
                lines[item_id] = rest[0]
            elif malls:                         # 주 거래처에 쓸 대안이 더 없다: 지정 쇼핑몰에서 찾는다 (#422)
                alternative = rejected[item_id]["alternative"]
                queue.append(
                    _new_alt(item_id, CheckOutcome(alternative["reason"]), alternative["designatedProductRef"])
                    | {"supplierId": malls[0], "malls": malls[1:], "mallLines": [], "rejectedCode": code}
                )
            else:                               # 대안이 검증에서 떨어졌고 바꿀 후보도 없다: 품목을 빼고 그 코드를 남긴다
                checks = [
                    check | {"planned": False, "rejectedCode": code} if check["itemId"] == item_id else check
                    for check in checks
                ]
        return {
            "lines": list(lines.values()), "checks": checks, "spares": spares,
            "alt": queue[0] if queue else None, "queue": queue[1:],
        }

    def save(state: PurchaseState, config: RunnableConfig) -> dict:
        context = PurchaseContext.model_validate(state["context"])
        plan = PurchasePlan.model_validate(state["plan"])
        payload = build_payload(plan, PurchaseValidation.model_validate(state["validation"]))
        needs = [
            {key: item[key] for key in ("itemId", "estimatedQty", "incomingQty", "targetQty", "needQty", "reasons")}
            for item in state["context"]["items"]
        ]
        saved = spring.save_suggestion(
            state["job_id"],
            SuggestionSave(
                workflow_key=state["workflow_key"],
                suggestion_type="PURCHASE",
                title=build_title(context, plan),
                summary=build_summary(context, state["checks"]),
                payload=payload.model_dump(mode="json"),
                evidence={"needs": needs, "checks": state["checks"], "validation": state["validation"]},
                generation_context={
                    "jobId": state["job_id"],
                    "graphVersion": GRAPH_VERSION,
                    "validations": state["validations"],            # 검증을 부른 횟수 (1 = 한 번에 통과)
                    "generatedAt": datetime.now(UTC).isoformat(),   # 기준 시각 (offset 이 붙은 ISO 8601)
                },
                # 워커가 넣어 준 이번 실행의 LangSmith 루트 실행 ID (추적을 끄면 없음)
                langsmith_trace_id=config.get("configurable", {}).get(TRACE_ID_KEY),
                status="PENDING",
            ),
        )
        return {"suggestion_id": saved.suggestion_id, "outcome": PurchaseOutcome.SAVED.value}

    # ---------- 갈림길 (다음에 갈 노드 이름을 돌려준다) ----------

    def skip_if_done(state: PurchaseState) -> str:
        return END if state.get("outcome") else ENTRY_NODE

    def next_step(state: PurchaseState) -> str:
        """품목 확인 · 대안 찾기 · 계획 고치기 단계들이 함께 쓰는 갈림길."""
        if state.get("outcome"):                # 로그인 필요 · 조회 오류로 멈춤, 또는 고칠 수 없는 검증 실패
            return END
        if state.get("alt"):                    # 대안을 찾는 중인 품목이 있으면 그 단계로
            return ALT_STAGES[state["alt"]["stage"]]
        remaining = len(needed_items(PurchaseContext.model_validate(state["context"]))) - len(state["checks"])
        return "check_item" if remaining > 0 else "make_plan"

    def stop_or(next_node: str):
        """outcome 이 정해졌으면(멈춤 · 실패) 끝내고, 아니면 다음 노드로."""
        return lambda state: END if state.get("outcome") else next_node

    builder = StateGraph(PurchaseState)
    builder.add_node(ENTRY_NODE, load_context)
    builder.add_node("check_item", check_item)
    builder.add_node("search_alternative", search_alternative)
    builder.add_node("pick_candidates", pick_candidates)
    builder.add_node("lookup_candidate", lookup_candidate)
    builder.add_node("make_plan", make_plan)
    builder.add_node("validate", validate)
    builder.add_node("revise", revise)
    builder.add_node("save", save)

    item_steps = ["check_item", *ALT_STAGES.values(), "make_plan", END]
    builder.add_conditional_edges(START, skip_if_done, [ENTRY_NODE, END])
    for node in (ENTRY_NODE, "check_item", *ALT_STAGES.values(), "revise"):
        builder.add_conditional_edges(node, next_step, item_steps)
    builder.add_conditional_edges("make_plan", stop_or("validate"), ["validate", END])
    builder.add_conditional_edges("validate", lambda state: "save" if state["validation"]["valid"] else "revise", ["save", "revise"])
    builder.add_edge("save", END)

    return builder.compile(checkpointer=checkpointer)


def _check(item_id: int, ref: str | None, outcome: CheckOutcome, planned: bool) -> dict[str, Any]:
    return {"itemId": item_id, "productRef": ref, "outcome": outcome.value, "planned": planned}


def _put_check(checks: list[dict[str, Any]], check: dict[str, Any]) -> list[dict[str, Any]]:
    """그 품목의 확인 결과가 이미 있으면 바꾸고(검증 뒤 대안), 없으면 끝에 더한다."""
    if any(existing["itemId"] == check["itemId"] for existing in checks):
        return [check if existing["itemId"] == check["itemId"] else existing for existing in checks]
    return [*checks, check]


def _new_alt(item_id: int, reason: CheckOutcome, designated_ref: str | None) -> dict[str, Any]:
    return {"itemId": item_id, "reason": reason.value, "designatedRef": designated_ref, "stage": "SEARCH", "lines": []}


def _line_from_lookup(
    item: PurchaseContextItem,
    product_id: str,
    result: LookupProductResult,
    wanted_option: str | None,
    alternative: Alternative | None,
) -> tuple[CheckOutcome | None, PlanItem | None]:
    """상품 조회 결과 하나 → (확인 결과, 계획 줄). 멈춰야 하는 결과(로그인 필요 · 조회 오류)면 (None, None).

    지정 상품이면 alternative 가 None 이고 wanted_option 은 구매 설정의 옵션이다.
    대안 후보면 alternative 에 사유를 넣고, 옵션은 상품 옵션이 하나뿐일 때만 정한다 (구매 설정의 옵션은 지정 상품 것이다).
    """
    if result.status == ResultStatus.FAILED and result.error_code == ResultErrorCode.PRODUCT_NOT_FOUND:
        return CheckOutcome.PRODUCT_NOT_FOUND, None
    if result.status != ResultStatus.SUCCEEDED:
        return None, None
    product = result.data
    if product.product_id != product_id:        # 조회한 상품과 다른 상품이면 계획하지 않는다
        return CheckOutcome.PRODUCT_DATA_INVALID, None
    if not product.in_stock:
        return CheckOutcome.OUT_OF_STOCK, None
    per_order = units_per_order(product, item.unit)
    if per_order is None:
        return CheckOutcome.UNIT_UNKNOWN, None
    decided, option_id = pick_option(product, wanted_option)
    if not decided:
        return CheckOutcome.OPTION_UNKNOWN, None
    try:
        line = PlanItem(
            item_id=item.item_id,
            product_ref=product.product_id,
            product_name=product.name,
            option_id=option_id,
            seller_name=product.seller_name,
            qty=order_qty(item.need_qty, per_order),
            units_per_order=per_order,
            unit_price=product.price,
            shipping_fee=product.shipping_fee,
            expected_arrival=product.expected_delivery_date,
            checked_at=result.finished_at,
            alternative=alternative,
        )
    except ValidationError:                     # 빈 이름 · 빈 판매자: 이 상품만 빼고 계속한다
        return CheckOutcome.PRODUCT_DATA_INVALID, None
    return CheckOutcome.OK, line
