"""품목 단위 발주 제안 그래프 (#460). contracts/purchase-suggest/README.md.

    START ─(이미 끝난 작업)──────────────────────────────────────────→ END
      └→ load_context → check_designated ─(지정 상품 사용 가능)→ 후보 [지정 상품] ─────────────┐
                           │ (품절 · 상품 없음 · 지정 안 함 = 확인된 사유)                          │
                           └→ search_mall → pick_candidates → lookup_candidate ↺ (쇼핑몰마다)      │
                                 (주 거래처 → 제휴몰 순서로 모두 찾고, 총비용이 싼 2개가 후보) ─────┤
                                                                                                 └→ validate → revise ─(통과한 후보로)→ save → END SAVED
                                                                                                                 ├─(예비로 채움)→ validate
                                                                                                                 ├─(지정 상품이 가격 · 도착으로 떨어짐)→ 대안 찾기
                                                                                                                 └─(고칠 수 없음 · 검증 3번째)→ END VALIDATION_FAILED
    로그인 필요 · 조회 오류 → END LOOKUP_STOPPED / 주소만 · 단위 · 옵션 · 데이터 문제 · 쓸 수 있는 후보 없음 → END NO_PLAN

- 품목 하나 = 작업 하나 = 제안 하나. 제안은 그 품목의 후보 목록이다 (#452)
- 지정 상품을 쓸 수 있으면 후보는 그것 하나다. 확인된 사유가 있을 때만 대안을 찾는다 (로그인 필요 · 조회 오류는 사유가 아니다)
- 대안은 주 거래처와 제휴몰(맥락 partnerMalls, 앞에서부터 MAX_PARTNER_MALLS 곳까지)을 모두 찾아, 쓸 수 있는 것 중 총비용이
  싼 MAX_CANDIDATES 개를 후보로 둔다 (#457). 주 거래처에서 2개를 찾았어도 제휴몰까지 찾는다: 제휴몰이 더 싸면 그것이 추천이
  되어야 요약의 "배송비 포함 가장 쌈"이 맞다. 같으면 앞 쇼핑몰(주 거래처)이 앞이다. 남은 것은 예비(spares)로 둔다
- 쇼핑몰마다 검색 → 선택기(LLM) 1번 → 다시 조회 최대 MAX_CANDIDATE_LOOKUPS 번. 선택기 · 단위 · 옵션 · 후보 거르기는
  app/graphs/purchase.py 의 공통 함수를 쓴다
- 검증에서 떨어진 뒤 (계약 README): 지정 상품이 가격 기준 초과 · 도착 늦음이면 그것이 확인된 사유가 되어 대안을 찾는다.
  대안이 가격 · 도착 · 대체 조건으로 떨어지면 그 후보만 빼고(evidence.dropped) 예비로 채워 다시 검증한다. 채울 예비가 없으면
  통과한 후보만 저장한다. 그 밖의 코드 · 계획 전체의 문제는 고치지 않고 실패로 끝낸다. 검증은 MAX_VALIDATIONS 번까지만 부른다
- "대안 추천 받기" (작업 입력 { suggestionId, baseVersion } → state.alternatives_for): 지정 상품을 다시 조회하지 않는다.
  대안 사유 = OWNER_REQUESTED. 찾은 대안만 저장 요청에 담고, Spring 이 기준 버전의 주 거래처 줄과 합쳐 새 버전을 만든다.
  쓸 수 있는 후보가 없으면 NO_PLAN. 대안이 검증에서 떨어지면 다시 찾지 않고 예비로 채우거나 통과분만 저장한다
  · 단골 가게: 제휴몰에서만 찾는다. designated = MANUAL_SUPPLIER, designatedProductRef = None
  · 쇼핑몰 주 거래처(지정 상품 OK 추천): 주 거래처(지정 상품 제외) · 제휴몰에서 찾는다. designated = { 지정 상품, OK },
    designatedProductRef = 그 지정 상품. 지정 상품이 없는 품목이면 NO_PLAN
- 발주 제안 작업(PURCHASE_SUGGEST)은 이 그래프로 돈다 (app/jobs/handlers.py). Spring 이 품목 단위(#463)로 보내야 맞는다
"""

import logging
from datetime import UTC, datetime
from typing import Any, TypedDict

from langchain_core.runnables import RunnableConfig
from langgraph.graph import END, START, StateGraph
from pydantic import ValidationError

from app.clients.spring import SpringClient
from app.item_lookups import ItemLookups
from app.graphs.purchase import (
    MAX_CANDIDATE_LOOKUPS,
    MAX_CANDIDATES_SHOWN,
    MAX_VALIDATIONS,
    REVISABLE_ALTERNATIVE,
    REVISABLE_DESIGNATED,
    SUMMARY_MAX,
    TITLE_MAX,
    TITLE_NAME_MAX,
    CandidatePickError,
    CandidatePicker,
    PurchaseOutcome,
    fits_item,
    order_qty,
    pick_option,
    search_keyword,
    shorten,
    table_safe,
    units_per_order,
)
from app.models.executor import LookupProductPayload, LookupProductResult, ResultErrorCode, ResultStatus, SearchProductsPayload
from app.models.purchase import CandidateView, PurchaseContextItem
from app.models.purchase_item import (
    MAX_CANDIDATES,
    CandidateLine,
    ItemAlternative,
    ItemLookupRequest,
    ItemPlan,
    ItemPurchaseContext,
    ItemPurchasePayload,
    ItemSearchRequest,
    ItemValidation,
)
from app.models.suggestion import SuggestionSave
from app.tracing import TRACE_ID_KEY

logger = logging.getLogger(__name__)

ENTRY_NODE = "load_context"
GRAPH_VERSION = "purchase-suggest/3"            # 3: 품목 단위 제안 (#460)
MAX_PARTNER_MALLS = 3                           # 대안을 찾는 제휴몰 수 한도 (쇼핑몰마다 검색 · 선택기 1번 · 조회 최대 3번)
# 대안을 찾아도 되는 지정 상품 확인 결과 (상품 조회에서 아는 것. 가격 · 도착은 Spring 검증에서 안다)
SEARCHABLE = frozenset({"OUT_OF_STOCK", "PRODUCT_NOT_FOUND", "NO_DESIGNATED_PRODUCT"})
SEARCH_STAGES = {"SEARCH": "search_mall", "PICK": "pick_candidates", "LOOKUP": "lookup_candidate"}
REASON_TEXT = {
    "OUT_OF_STOCK": "지정 상품이 품절",
    "PRODUCT_NOT_FOUND": "지정 상품이 없어짐",
    "NO_DESIGNATED_PRODUCT": "지정 상품을 정하지 않음",
    "PRICE_LIMIT_EXCEEDED": "지정 상품이 가격 기준을 넘음",
    "ARRIVAL_TOO_LATE": "지정 상품이 필요일까지 오지 않음",
}


class ItemPurchaseState(TypedDict, total=False):
    """그래프가 단계마다 주고받는 값. 체크포인트(DB)에 저장되므로 JSON 으로 바꾼 dict 를 담는다."""

    job_id: int
    workflow_key: str
    alternatives_for: dict[str, Any] | None     # "대안 추천 받기"면 작업 입력 { suggestionId, baseVersion }, 아니면 None
    context: dict[str, Any]
    designated: dict[str, Any]                  # { supplierId, productRef, outcome }
    # 대안을 찾는 중이면: { stage: SEARCH · PICK · LOOKUP, target: 지금 쇼핑몰, malls: 아직 안 찾은 쇼핑몰,
    #                     found: [CandidateView], picks: [productId], lines: [CandidateLine] (모든 쇼핑몰에서 모은 줄) }
    search: dict[str, Any] | None
    candidates: list[dict[str, Any]]            # 검증에 보낼 후보 (CandidateLine JSON, 총비용 순)
    spares: list[dict[str, Any]]                # 쓸 수 있지만 후보에 넣지 않은 줄 (총비용 순)
    dropped: list[dict[str, Any]]               # 검증에서 떨어져 뺀 후보 (evidence.dropped)
    validation: dict[str, Any]
    validations: int
    ready: bool                                 # revise 가 지금 검증 결과로 저장해도 된다고 정함 (통과한 후보만 저장)
    stop_reason: str
    outcome: str
    suggestion_id: int


def mall_targets(context: ItemPurchaseContext, include_main: bool = True) -> list[dict[str, Any]]:
    """대안을 찾을 쇼핑몰 차례: 주 거래처 → 제휴몰 (MAX_PARTNER_MALLS 곳까지). 단골 가게 "대안 탐색"은 제휴몰만.

    요청에서 주 거래처는 supplierId · mallKey 둘 다 None 이다. 등록한 제휴몰은 supplierId, 등록 안 한 제휴몰은 mallKey 로 가리킨다.
    """
    targets = [{"main": True, "supplierId": None, "mallKey": None, "name": context.supplier.name}] if include_main else []
    for mall in context.partner_malls[:MAX_PARTNER_MALLS]:
        registered = mall.supplier_id is not None
        targets.append({
            "main": False,
            "supplierId": mall.supplier_id if registered else None,
            "mallKey": None if registered else mall.mall_key,
            "name": mall.name,
        })
    return targets


def total_cost(line: dict[str, Any]) -> int:
    return line["qty"] * line["unitPrice"] + line["shippingFee"]


def candidate_from_lookup(
    item: PurchaseContextItem,
    product_id: str,
    result: LookupProductResult,
    wanted_option: str | None,
    alternative: ItemAlternative | None,
    supplier_id: int | None,
    mall_key: str | None,
) -> tuple[str | None, CandidateLine | None]:
    """상품 조회 결과 하나 → (확인 결과, 후보 줄). 멈춰야 하는 결과(로그인 필요 · 조회 오류)면 (None, None).

    여기서는 품절 · 단위 · 옵션 · 빈 이름 · 빈 판매자를 본다. 도착일 · 최대 가격은 대안이면 fits_item 이 따로 본다
    (계약 README 대안 후보를 고르는 방법 4).
    """
    if result.status == ResultStatus.FAILED and result.error_code == ResultErrorCode.PRODUCT_NOT_FOUND:
        return "PRODUCT_NOT_FOUND", None
    if result.status != ResultStatus.SUCCEEDED:
        return None, None
    product = result.data
    if product.product_id != product_id:        # 조회한 상품과 다른 상품이면 계획하지 않는다
        return "PRODUCT_DATA_INVALID", None
    if not product.in_stock:
        return "OUT_OF_STOCK", None
    per_order = units_per_order(product, item.unit)
    if per_order is None:
        return "UNIT_UNKNOWN", None
    decided, option_id = pick_option(product, wanted_option)
    if not decided:
        return "OPTION_UNKNOWN", None
    try:
        line = CandidateLine(
            supplier_id=supplier_id,
            mall_key=mall_key,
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
        return "PRODUCT_DATA_INVALID", None
    return "OK", line


def build_title(context: ItemPurchaseContext) -> str:
    """예) 원두 발주. 긴 품목명은 줄인다."""
    return shorten(f"{shorten(context.item.name, TITLE_NAME_MAX)} 발주", TITLE_MAX)


def build_summary(context: ItemPurchaseContext, designated: dict[str, Any], payload: ItemPurchasePayload,
                  alternatives: bool = False) -> str | None:
    """대안이면: 왜 대안을 찾았는지 · 후보 수 · 가장 싼 쇼핑몰. 지정 상품이면 None.

    예) 지정 상품이 품절이라 대안 2개를 찾았어요. 추천: ○○컬리 (배송비 포함 가장 쌈)
    "대안 추천 받기"(단골 가게 · alternatives)면: 요청하신 대로 대신 살 다른 상품 2개를 찾았어요. 대안 중 가장 싼 곳: ○○컬리 (배송비 포함)
    (주 거래처 쇼핑몰의 다른 상품도 후보라 "다른 쇼핑몰"이라고 쓰지 않는다.
     Spring 이 기준의 주 거래처 줄을 C1 으로 붙이고 화면은 C1 에 "추천"을 붙이므로, 대안 첫 줄을 "추천"이라 하지 않는다)
    쇼핑몰 상품명 · 판매자는 넣지 않는다 (판매자는 개인 실명일 수 있다).
    """
    count = len(payload.candidates)
    owner_requested = designated["outcome"] == "MANUAL_SUPPLIER" or alternatives
    if designated["outcome"] == "MANUAL_SUPPLIER":
        reason_part = f"요청하신 대로 제휴몰에서 대안 {count}개를 찾았어요"
    elif alternatives:
        reason_part = f"요청하신 대로 대신 살 다른 상품 {count}개를 찾았어요"
    elif designated["outcome"] == "OK":
        return None
    else:
        reason_part = f"{REASON_TEXT.get(designated['outcome'], '지정 상품을 쓸 수 없음')}이라 대안 {count}개를 찾았어요"
    names = {("supplier", context.supplier.supplier_id): context.supplier.name}
    for mall in context.partner_malls:
        names[("mall", mall.mall_key)] = mall.name
        if mall.supplier_id is not None:
            names[("supplier", mall.supplier_id)] = mall.name
    mall = shorten(names.get(payload.candidates[0].mall(), ""), TITLE_NAME_MAX)
    if owner_requested:
        return shorten(f"{reason_part}. 대안 중 가장 싼 곳: {mall} (배송비 포함)", SUMMARY_MAX)
    return shorten(f"{reason_part}. 추천: {mall} (배송비 포함 가장 쌈)", SUMMARY_MAX)


def build_payload(plan: ItemPlan, validation: ItemValidation) -> ItemPurchasePayload:
    """통과한 후보 + Spring 이 계산한 금액, Spring 총액 순 (같으면 원래 순서). 계산이 빠졌으면 저장하지 않는다."""
    rows = []
    for line, result in zip(plan.candidates, validation.candidates, strict=True):
        if not result.valid:
            continue
        if result.calculated is None:
            raise ValueError("검증을 통과한 후보에 Spring 계산 금액이 없습니다")
        rows.append(line.model_dump() | {
            "line_amount": result.calculated.line_amount, "total_amount": result.calculated.total_amount,
        })
    rows.sort(key=lambda row: row["total_amount"])
    return ItemPurchasePayload(item_id=plan.item_id, designated=plan.designated, candidates=rows)


def build_item_purchase_graph(spring: SpringClient, picker: CandidatePicker, checkpointer=None,
                              lookups: ItemLookups | None = None):
    """그래프를 조립한다. spring · picker 를 밖에서 넣어 주므로 테스트에서 가짜로 바꿀 수 있다.

    상품 조회 · 검색은 lookups 를 거친다 (#580): Spring 이 바로 답하면 그 결과, BROWSER 쇼핑몰은 실행기에서 열기 → 끝내기
    뒤 결과를 묻는다 (app/item_lookups.py). 없으면 실행기 주소 없이 만든다 (BROWSER 202 는 LOOKUP_ERROR → 작업 멈춤).
    """
    lookups = lookups or ItemLookups(spring, executor_url="")

    def context_of(state: ItemPurchaseState) -> ItemPurchaseContext:
        return ItemPurchaseContext.model_validate(state["context"])

    def stopped(result) -> dict:
        """로그인 필요 · 조회 오류: 품절이 아니다. 대안을 찾지 않고 작업을 멈춘다."""
        return {"outcome": PurchaseOutcome.LOOKUP_STOPPED.value, "stop_reason": result.error_code.value}

    def no_plan(state: ItemPurchaseState, designated: dict[str, Any]) -> dict:
        return {"designated": designated, "outcome": PurchaseOutcome.NO_PLAN.value}

    def start_search(state: ItemPurchaseState, designated: dict[str, Any]) -> dict:
        malls = mall_targets(context_of(state), include_main=designated["outcome"] != "MANUAL_SUPPLIER")
        if not malls:                           # 단골 가게 "대안 탐색"인데 찾을 제휴몰이 없다
            return {"designated": designated, "outcome": PurchaseOutcome.NO_PLAN.value}
        return {"designated": designated, "search": {"stage": "SEARCH", "target": malls[0], "malls": malls[1:], "lines": []}}

    def next_mall(state: ItemPurchaseState, search: dict[str, Any]) -> dict:
        """다음 쇼핑몰로. 다 찾았으면 모은 줄 중 총비용이 싼 것을 후보로 둔다 (같으면 먼저 찾은 쇼핑몰이 앞)."""
        if search["malls"]:
            target, *rest = search["malls"]
            return {"search": {"stage": "SEARCH", "target": target, "malls": rest, "lines": search["lines"]}}
        lines = sorted(search["lines"], key=total_cost)
        if not lines:
            return {"search": None, "outcome": PurchaseOutcome.NO_PLAN.value}
        return {"search": None, "candidates": lines[:MAX_CANDIDATES], "spares": lines[MAX_CANDIDATES:]}

    def line_owner(state: ItemPurchaseState, target: dict[str, Any]) -> tuple[int | None, str | None]:
        """후보 줄의 쇼핑몰: 주 거래처는 그 거래처 번호, 제휴몰은 요청과 같은 값."""
        if target["main"]:
            return context_of(state).supplier.supplier_id, None
        return target["supplierId"], target["mallKey"]

    # ---------- 노드 ----------

    def load_context(state: ItemPurchaseState) -> dict:
        context = spring.get_item_purchase_context(state["job_id"])
        return {
            "context": context.model_dump(mode="json"),
            "search": None, "candidates": [], "spares": [], "dropped": [], "validations": 0,
        }

    def check_designated(state: ItemPurchaseState) -> dict:
        """지정 상품을 확인한다. 쓸 수 있으면 후보는 그것 하나, 확인된 사유가 있으면 대안을 찾는다."""
        context = context_of(state)
        item = context.item
        supplier_id = context.supplier.supplier_id
        if item.need_qty is None or item.need_qty <= 0:        # Spring 이 이런 품목으로 작업을 만들지 않는다 (지키기만)
            return no_plan(state, {"supplierId": supplier_id, "productRef": None, "outcome": "NO_DESIGNATED_PRODUCT"})
        is_manual = context.supplier.order_channel == "MANUAL"
        alternatives = bool(state.get("alternatives_for"))
        if is_manual and not alternatives:
            # 단골 가게 품목은 "대안 추천 받기" 작업으로만 온다 (Spring 이 지킨다. 어긋나면 만들지 않는다)
            logger.warning("발주 제안 작업 %s: 단골 가게 품목인데 대안 탐색 입력이 없음", state["job_id"])
            return no_plan(state, {"supplierId": supplier_id, "productRef": None, "outcome": "NO_DESIGNATED_PRODUCT"})
        if is_manual:                           # 지정 상품 조회 없이 제휴몰에서만 찾는다 (단골 가게 줄은 Spring 이 붙인다)
            return start_search(state, {"supplierId": supplier_id, "productRef": None, "outcome": "MANUAL_SUPPLIER"})
        config = item.purchase_config
        ref = config.product_ref if config else None
        if alternatives:
            # 쇼핑몰 주 거래처 "대안 추천 받기": 기준 추천의 지정 상품은 다시 조회하지 않는다 (Spring 이 기준 줄을 붙인다).
            # 주 거래처(지정 상품 제외) · 제휴몰에서 찾는다
            if ref is None:                     # Spring 은 지정 상품 OK 추천에서만 이 작업을 만든다 (어긋나면 만들지 않는다)
                logger.warning("발주 제안 작업 %s: 대안 탐색인데 지정 상품이 없음", state["job_id"])
                return no_plan(state, {"supplierId": supplier_id, "productRef": None, "outcome": "NO_DESIGNATED_PRODUCT"})
            return start_search(state, {"supplierId": supplier_id, "productRef": ref, "outcome": "OK"})
        if ref is None:
            if config and config.product_url:   # 주소로 조회할 방법이 정해지기 전까지 검색으로 바꿔 사지 않는다
                return no_plan(state, {"supplierId": supplier_id, "productRef": None, "outcome": "DESIGNATED_URL_ONLY"})
            return start_search(state, {"supplierId": supplier_id, "productRef": None, "outcome": "NO_DESIGNATED_PRODUCT"})
        result = lookups.lookup(state["job_id"], ItemLookupRequest(payload=LookupProductPayload(product_id=ref)))
        outcome, line = candidate_from_lookup(item, ref, result, config.option_id, None, supplier_id, None)
        if outcome is None:
            return stopped(result)
        designated = {"supplierId": supplier_id, "productRef": ref, "outcome": outcome}
        if outcome in SEARCHABLE:
            return start_search(state, designated)
        if line is None:                        # 단위 · 옵션 · 데이터 문제: 대안 사유가 아니다
            return no_plan(state, designated)
        return {"designated": designated, "candidates": [line.model_dump(mode="json")]}

    def search_mall(state: ItemPurchaseState) -> dict:
        """지금 쇼핑몰에서 검색한다. 재고가 있고, 주 거래처의 지정 상품이 아닌 것만 후보다."""
        search = state["search"]
        target = search["target"]
        keyword = search_keyword(context_of(state).item)
        if not keyword:                         # 검색어도 품목명도 비었다: 어느 쇼핑몰에서도 찾을 수 없다
            return next_mall(state, search | {"malls": []})
        result = lookups.search(
            state["job_id"],
            ItemSearchRequest(supplier_id=target["supplierId"], mall_key=target["mallKey"],
                              payload=SearchProductsPayload(keyword=keyword)),
        )
        if result.status != ResultStatus.SUCCEEDED:
            return stopped(result)
        taken = {state["designated"]["productRef"]} if target["main"] else set()   # 상품 코드는 쇼핑몰마다 다르다
        found = [
            CandidateView(product_id=p.product_id, name=p.name)
            for p in result.data.products
            if p.in_stock and p.product_id not in taken and table_safe(p.product_id)
        ][:MAX_CANDIDATES_SHOWN]
        if not found:
            return next_mall(state, search)
        return {"search": search | {"stage": "PICK", "found": [p.model_dump(mode="json") for p in found]}}

    def pick_candidates(state: ItemPurchaseState) -> dict:
        """선택기(LLM)에게 쓸 수 있는 상품을 고르게 한다. 답은 검색 결과에 있는 번호만, 한도까지만 받는다."""
        search = state["search"]
        item = context_of(state).item
        found = [CandidateView.model_validate(p) for p in search["found"]]
        try:
            picked = picker.pick(item.name, item.purchase_config.substitutes if item.purchase_config else None, found)
        except CandidatePickError as exc:
            # 이 쇼핑몰만 넘어간다. 모델 설정 문제로 매번 실패해도 알 수 있게 오류 종류를 남긴다 (프롬프트 · 응답은 남기지 않는다)
            logger.warning("발주 제안 작업 %s: 대안 후보 선택 실패 (%s)", state["job_id"], type(exc.__cause__ or exc).__name__)
            return next_mall(state, search)
        allowed = {p.product_id for p in found}
        picked = [pid for pid in picked if isinstance(pid, str)] if isinstance(picked, list) else []
        picks = list(dict.fromkeys(pid for pid in picked if pid in allowed))[:MAX_CANDIDATE_LOOKUPS]
        if not picks:
            return next_mall(state, search)
        return {"search": search | {"stage": "LOOKUP", "picks": picks}}

    def lookup_candidate(state: ItemPurchaseState) -> dict:
        """다음 후보 하나를 다시 조회한다 (검색 결과에는 포장 · 옵션 · 도착 예정일이 없다)."""
        search = state["search"]
        target = search["target"]
        product_id, *rest = search["picks"]
        item = context_of(state).item
        result = lookups.lookup(
            state["job_id"],
            ItemLookupRequest(supplier_id=target["supplierId"], mall_key=target["mallKey"],
                              payload=LookupProductPayload(product_id=product_id)),
        )
        designated = state["designated"]
        reason = "OWNER_REQUESTED" if state.get("alternatives_for") else designated["outcome"]
        alternative = ItemAlternative(reason=reason, designated_product_ref=designated["productRef"])
        supplier_id, mall_key = line_owner(state, target)
        outcome, line = candidate_from_lookup(item, product_id, result, None, alternative, supplier_id, mall_key)
        if outcome is None:
            return stopped(result)
        # 쓸 수 없는 후보(그사이 품절 · 옵션 여럿 · 단위 모름 · 필요일보다 늦음 · 최대 가격 초과)는 건너뛴다
        usable = line is not None and fits_item(item, line)
        lines = [*search["lines"], line.model_dump(mode="json")] if usable else search["lines"]
        search = search | {"picks": rest, "lines": lines}
        return {"search": search} if rest else next_mall(state, search)

    def validate(state: ItemPurchaseState) -> dict:
        plan = ItemPlan(item_id=context_of(state).item.item_id, designated=state["designated"], candidates=state["candidates"])
        validation = spring.validate_item_plan(state["job_id"], plan)
        return {"validation": validation.model_dump(mode="json"), "validations": state["validations"] + 1}

    def revise(state: ItemPurchaseState) -> dict:
        """검증 결과를 보고 저장 · 예비로 채워 다시 검증 · 대안 찾기 · 실패 중 하나로 보낸다 (계약 README 검증 응답)."""
        validation = ItemValidation.model_validate(state["validation"])
        candidates = state["candidates"]
        failed = [(line, r.issues[0].code) for line, r in zip(candidates, validation.candidates, strict=True) if not r.valid]
        if not validation.issues and not failed:
            return {"ready": True}
        codes = sorted({i.code for i in validation.issues} | {code for _, code in failed})
        fixable = not validation.issues and all(
            code in (REVISABLE_ALTERNATIVE if line["alternative"] else REVISABLE_DESIGNATED) for line, code in failed
        )
        designated = state["designated"]
        # 지정 상품 하나만 검증했다 (대안 탐색은 designated OK 여도 후보가 모두 대안이다)
        designated_only = designated["outcome"] == "OK" and not state.get("alternatives_for")
        if fixable and designated_only and state["validations"] < MAX_VALIDATIONS:
            # 지정 상품이 가격 기준 초과 · 도착 늦음: 확인된 사유다. 그 상품을 빼고 대안을 찾는다
            [(_, code)] = failed
            return start_search(state, designated | {"outcome": code}) | {"candidates": []}
        if not fixable or designated_only:
            logger.warning("발주 제안 작업 %s: 검증 %s번째 실패로 끝냄 (%s)", state["job_id"], state["validations"], codes)
            return {"outcome": PurchaseOutcome.VALIDATION_FAILED.value}

        # 대안이 떨어졌다: 그 후보만 빼고 근거에 남긴다
        passed = [line for line, r in zip(candidates, validation.candidates, strict=True) if r.valid]
        dropped = [*state["dropped"], *(
            {"supplierId": line["supplierId"], "mallKey": line["mallKey"], "productRef": line["productRef"], "code": code}
            for line, code in failed
        )]
        spares = list(state["spares"])
        if spares and state["validations"] < MAX_VALIDATIONS:
            # 예비로 채워 다시 검증한다 (다시 검색 · 조회하지 않는다)
            room = MAX_CANDIDATES - len(passed)
            refilled = sorted([*passed, *spares[:room]], key=total_cost)
            return {"candidates": refilled, "spares": spares[room:], "dropped": dropped}
        if passed:                              # 채울 예비가 없거나 검증 한도: 통과한 후보만 저장한다
            return {"dropped": dropped, "ready": True}
        if spares:                              # 검증 한도에 걸려 예비를 검증할 수 없다
            logger.warning("발주 제안 작업 %s: 검증 %s번째 실패로 끝냄 (%s)", state["job_id"], state["validations"], codes)
            return {"dropped": dropped, "outcome": PurchaseOutcome.VALIDATION_FAILED.value}
        return {"dropped": dropped, "outcome": PurchaseOutcome.NO_PLAN.value}    # 통과한 후보도 예비도 없다

    def save(state: ItemPurchaseState, config: RunnableConfig) -> dict:
        context = context_of(state)
        plan = ItemPlan(item_id=context.item.item_id, designated=state["designated"], candidates=state["candidates"])
        payload = build_payload(plan, ItemValidation.model_validate(state["validation"]))
        item = state["context"]["item"]
        need = {key: item[key] for key in ("itemId", "estimatedQty", "incomingQty", "targetQty", "needQty", "reasons")}
        saved = spring.save_suggestion(
            state["job_id"],
            SuggestionSave(
                workflow_key=state["workflow_key"],
                suggestion_type="PURCHASE",
                title=build_title(context),
                summary=build_summary(context, state["designated"], payload, bool(state.get("alternatives_for"))),
                payload=payload.model_dump(mode="json"),
                evidence={"need": need, "dropped": state["dropped"], "validation": state["validation"]},
                generation_context={
                    "jobId": state["job_id"],
                    "graphVersion": GRAPH_VERSION,
                    "validations": state["validations"],            # 검증을 부른 횟수 (1 = 한 번에 통과)
                    "generatedAt": datetime.now(UTC).isoformat(),
                },
                langsmith_trace_id=config.get("configurable", {}).get(TRACE_ID_KEY),
                status="PENDING",
            ),
        )
        return {"suggestion_id": saved.suggestion_id, "outcome": PurchaseOutcome.SAVED.value}

    # ---------- 갈림길 ----------

    def skip_if_done(state: ItemPurchaseState) -> str:
        return END if state.get("outcome") else ENTRY_NODE

    def next_step(state: ItemPurchaseState) -> str:
        if state.get("outcome"):                # 로그인 필요 · 조회 오류로 멈춤, 넣을 후보 없음, 고칠 수 없는 검증 실패
            return END
        if state.get("search"):
            return SEARCH_STAGES[state["search"]["stage"]]
        if state.get("ready"):
            return "save"
        return "validate"

    builder = StateGraph(ItemPurchaseState)
    builder.add_node(ENTRY_NODE, load_context)
    builder.add_node("check_designated", check_designated)
    builder.add_node("search_mall", search_mall)
    builder.add_node("pick_candidates", pick_candidates)
    builder.add_node("lookup_candidate", lookup_candidate)
    builder.add_node("validate", validate)
    builder.add_node("revise", revise)
    builder.add_node("save", save)

    steps = [*SEARCH_STAGES.values(), "validate", "save", END]
    builder.add_conditional_edges(START, skip_if_done, [ENTRY_NODE, END])
    builder.add_edge(ENTRY_NODE, "check_designated")
    for node in ("check_designated", *SEARCH_STAGES.values(), "revise"):
        builder.add_conditional_edges(node, next_step, steps)
    builder.add_edge("validate", "revise")
    builder.add_edge("save", END)

    return builder.compile(checkpointer=checkpointer)
