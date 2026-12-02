"""발주 제안 그래프 (#39). docs/rules/ai.md 발주 제안, contracts/purchase-suggest/README.md.

    START ─(이미 끝난 작업)──────────────────────────────────────────→ END
      └→ load_context → check_item ─(로그인 필요 · 조회 오류)───────────→ END  LOOKUP_STOPPED (저장 안 함)
                          ↺ (필요량이 있는 품목마다 한 번씩)
                          └→ make_plan ─(계획에 넣을 품목 없음)────────→ END  NO_PLAN (저장 안 함)
                                └→ validate ─(실패)──────────────────→ END  VALIDATION_FAILED (저장 안 함)
                                      └─(통과)→ save → END  SAVED (PENDING)

지금 버전은 지정 상품 흐름만 한다. 대안 탐색(품절 · 상품 없음 · 가격 기준 초과 · 도착 늦음)은 다음 단계다.
- LLM 을 부르지 않는다. 지정 상품은 고를 것이 없어서 코드 규칙으로 계획을 만든다.
- 수량 · 금액 · 가격 기준 · 도착일은 Spring 검증 API 가 다시 계산한다. Python 이 계산한 주문 수량도 Spring 이 대조한다.
- 로그인 필요 · 조회 오류는 품절이 아니다. 대안을 찾지 않고 작업을 멈춘다 (docs/rules/domain.md 발주 · 구매 3).
- 상품 조회는 품목마다 한 단계씩 한다. 조회 하나가 최대 1분까지 걸릴 수 있어, 단계마다 체크포인트 · 작업 기한 연장이 되게 한다
  (한 단계에 몰면 품목이 많을 때 작업 기한 5분을 넘겨 다른 워커가 같은 작업을 가져가고, 재시도 때 앞 품목을 다시 조회한다).
- 검증을 통과한 계획만 저장한다. 쿠폰과 달리 보류(NEEDS_FIX) 제안을 만들지 않는다 (승인할 수 없는 제안을 남기지 않는다).
- 같은 jobId(thread)로 다시 실행해도, 이미 끝난 작업이면 아무것도 하지 않는다 (중복 저장 방지).
"""

from datetime import UTC, datetime
from decimal import ROUND_CEILING, Decimal
from enum import StrEnum
from typing import Any, TypedDict

from langchain_core.runnables import RunnableConfig
from langgraph.graph import END, START, StateGraph
from pydantic import ValidationError

from app.clients.spring import SpringClient
from app.models.executor import LookupProductPayload, LookupProductResult, Product, ResultErrorCode, ResultStatus
from app.models.purchase import (
    PlanItem,
    ProductLookupRequest,
    PurchaseContext,
    PurchaseContextItem,
    PurchasePayload,
    PurchasePlan,
    PurchaseValidation,
)
from app.models.suggestion import SuggestionSave
from app.tracing import TRACE_ID_KEY

ENTRY_NODE = "load_context"                     # 처음 실행하는 노드 (작업 실행기가 첫 진행 보고에 쓴다)
GRAPH_VERSION = "purchase-suggest/1"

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
    """품목마다 지정 상품을 확인한 결과 (evidence.checks[].outcome, 계약 README 제안 저장)."""

    OK = "OK"
    OUT_OF_STOCK = "OUT_OF_STOCK"                   # 조회 성공 · 품절
    PRODUCT_NOT_FOUND = "PRODUCT_NOT_FOUND"         # 상품 없음 · 거래 중단
    NO_DESIGNATED_PRODUCT = "NO_DESIGNATED_PRODUCT"  # 지정 상품을 정하지 않음 (검색은 다음 단계)
    DESIGNATED_URL_ONLY = "DESIGNATED_URL_ONLY"     # 주소만 있음. 주소로 조회할 방법이 정해지기 전까지 검색으로 바꿔 사지 않는다
    UNIT_UNKNOWN = "UNIT_UNKNOWN"                   # 상품 포장 단위를 품목 관리 단위로 바꿀 수 없음
    OPTION_UNKNOWN = "OPTION_UNKNOWN"               # 살 옵션을 정할 수 없음 (설정한 옵션이 없고 상품 옵션이 여럿)
    PRODUCT_DATA_INVALID = "PRODUCT_DATA_INVALID"   # 조회 결과를 계획에 쓸 수 없음 (다른 상품 번호 · 빈 이름 · 빈 판매자)


class PurchaseState(TypedDict, total=False):
    """그래프가 단계마다 주고받는 값. 체크포인트(DB)에 저장되므로 Pydantic 객체 대신 JSON 으로 바꾼 dict 를 담는다."""

    # 시작할 때 넣는 값
    job_id: int
    workflow_key: str
    # 단계를 지나며 채워지는 값
    context: dict[str, Any]
    checks: list[dict[str, Any]]                # 필요량이 있는 품목마다 { itemId, productRef, outcome, planned }. 확인한 순서
    lines: list[dict[str, Any]]                 # 계획에 넣을 줄 (PlanItem JSON)
    plan: dict[str, Any]                        # 검증에 보낼 계획 (계획에 넣을 줄이 있을 때만)
    validation: dict[str, Any]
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


def pick_option(product: Product, wanted: str | None) -> str | None:
    """설정한 옵션이 상품에 있으면 그것, 설정이 없고 상품 옵션이 하나뿐이면 그것. 정할 수 없으면 None."""
    option_ids = [option.option_id for option in product.options]
    if wanted is not None:
        return wanted if wanted in option_ids else None
    return option_ids[0] if len(option_ids) == 1 else None


def needed_items(context: PurchaseContext) -> list[PurchaseContextItem]:
    """필요량이 0 보다 큰 품목 (맥락 순서). 필요량이 None(모름)이거나 0 이면 계획에 넣지 않는다."""
    return [item for item in context.items if item.need_qty is not None and item.need_qty > 0]


def build_title(context: PurchaseContext, plan: PurchasePlan) -> str:
    """예) 쿠팡 발주 (원두 외 1개)"""
    names = {item.item_id: item.name for item in context.items}
    first = names[plan.items[0].item_id]
    rest = len(plan.items) - 1
    return f"{context.supplier.name} 발주 ({first} 외 {rest}개)" if rest else f"{context.supplier.name} 발주 ({first})"


OUTCOME_TEXT = {
    CheckOutcome.OUT_OF_STOCK: "지정 상품 품절",
    CheckOutcome.PRODUCT_NOT_FOUND: "지정 상품 없음",
    CheckOutcome.NO_DESIGNATED_PRODUCT: "지정 상품 없음 (구매 설정 필요)",
    CheckOutcome.DESIGNATED_URL_ONLY: "지정 상품 주소만 있음",
    CheckOutcome.UNIT_UNKNOWN: "상품 포장 단위 확인 필요",
    CheckOutcome.OPTION_UNKNOWN: "상품 옵션 확인 필요",
    CheckOutcome.PRODUCT_DATA_INVALID: "상품 정보 확인 필요",
}


def build_summary(context: PurchaseContext, checks: list[dict[str, Any]]) -> str | None:
    """계획에서 빠진 품목과 이유. 빠진 품목이 없으면 None. 예) 이번 발주에서 빠진 품목: 바닐라 시럽 (지정 상품 품절)"""
    names = {item.item_id: item.name for item in context.items}
    missing = [f"{names[c['itemId']]} ({OUTCOME_TEXT[CheckOutcome(c['outcome'])]})" for c in checks if not c["planned"]]
    return f"이번 발주에서 빠진 품목: {', '.join(missing)}" if missing else None


def build_purchase_graph(spring: SpringClient, checkpointer=None):
    """그래프를 조립한다. spring 을 밖에서 넣어 주므로 테스트에서 가짜로 바꿀 수 있다."""

    def load_context(state: PurchaseState) -> dict:
        return {"context": spring.get_purchase_context(state["job_id"]).model_dump(mode="json"), "checks": [], "lines": []}

    def check_item(state: PurchaseState) -> dict:
        """아직 확인하지 않은 다음 품목 하나의 지정 상품을 확인한다."""
        item = needed_items(PurchaseContext.model_validate(state["context"]))[len(state["checks"])]
        config = item.purchase_config
        ref = config.product_ref if config else None
        if ref is None:
            outcome = CheckOutcome.DESIGNATED_URL_ONLY if config and config.product_url else CheckOutcome.NO_DESIGNATED_PRODUCT
            return {"checks": [*state["checks"], _check(item, None, outcome, planned=False)]}
        result = spring.lookup_product(state["job_id"], ProductLookupRequest(payload=LookupProductPayload(product_id=ref)))
        outcome, line = _check_one(item, ref, result)
        if outcome is None:                     # 로그인 필요 · 조회 오류: 품절이 아니다. 대안을 찾지 않고 멈춘다
            return {"outcome": PurchaseOutcome.LOOKUP_STOPPED.value, "stop_reason": result.error_code.value}
        lines = [*state["lines"], line.model_dump(mode="json")] if line else state["lines"]
        return {"checks": [*state["checks"], _check(item, ref, outcome, planned=line is not None)], "lines": lines}

    def make_plan(state: PurchaseState) -> dict:
        if not state["lines"]:
            return {"outcome": PurchaseOutcome.NO_PLAN.value}
        plan = PurchasePlan(supplier_id=state["context"]["supplier"]["supplierId"], items=state["lines"])
        return {"plan": plan.model_dump(mode="json")}

    def validate(state: PurchaseState) -> dict:
        validation = spring.validate_purchase_plan(state["job_id"], PurchasePlan.model_validate(state["plan"]))
        result: dict[str, Any] = {"validation": validation.model_dump(mode="json")}
        if not validation.valid:
            result["outcome"] = PurchaseOutcome.VALIDATION_FAILED.value
        return result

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

    def next_item_or_plan(state: PurchaseState) -> str:
        if state.get("outcome"):                # 로그인 필요 · 조회 오류로 멈춤
            return END
        remaining = len(needed_items(PurchaseContext.model_validate(state["context"]))) - len(state["checks"])
        return "check_item" if remaining > 0 else "make_plan"

    def stop_or(next_node: str):
        """outcome 이 정해졌으면(멈춤 · 실패) 끝내고, 아니면 다음 노드로."""
        return lambda state: END if state.get("outcome") else next_node

    builder = StateGraph(PurchaseState)
    builder.add_node(ENTRY_NODE, load_context)
    builder.add_node("check_item", check_item)
    builder.add_node("make_plan", make_plan)
    builder.add_node("validate", validate)
    builder.add_node("save", save)

    builder.add_conditional_edges(START, skip_if_done, [ENTRY_NODE, END])
    builder.add_conditional_edges(ENTRY_NODE, next_item_or_plan, ["check_item", "make_plan", END])
    builder.add_conditional_edges("check_item", next_item_or_plan, ["check_item", "make_plan", END])
    builder.add_conditional_edges("make_plan", stop_or("validate"), ["validate", END])
    builder.add_conditional_edges("validate", stop_or("save"), ["save", END])
    builder.add_edge("save", END)

    return builder.compile(checkpointer=checkpointer)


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


def _check(item: PurchaseContextItem, ref: str | None, outcome: CheckOutcome, planned: bool) -> dict[str, Any]:
    return {"itemId": item.item_id, "productRef": ref, "outcome": outcome.value, "planned": planned}


def _check_one(
    item: PurchaseContextItem, ref: str, result: LookupProductResult
) -> tuple[CheckOutcome | None, PlanItem | None]:
    """지정 상품 조회 결과 하나 → (확인 결과, 계획 줄). 멈춰야 하는 결과(로그인 필요 · 조회 오류)면 (None, None)."""
    if result.status == ResultStatus.FAILED and result.error_code == ResultErrorCode.PRODUCT_NOT_FOUND:
        return CheckOutcome.PRODUCT_NOT_FOUND, None
    if result.status != ResultStatus.SUCCEEDED:
        return None, None
    product = result.data
    if product.product_id != ref:               # 조회한 상품과 다른 상품이면 지정 상품으로 계획하지 않는다
        return CheckOutcome.PRODUCT_DATA_INVALID, None
    if not product.in_stock:
        return CheckOutcome.OUT_OF_STOCK, None
    per_order = units_per_order(product, item.unit)
    if per_order is None:
        return CheckOutcome.UNIT_UNKNOWN, None
    option_id = pick_option(product, item.purchase_config.option_id)
    if option_id is None:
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
            alternative=None,
        )
    except ValidationError:                     # 빈 이름 · 빈 판매자: 이 품목만 빼고 나머지는 계속한다
        return CheckOutcome.PRODUCT_DATA_INVALID, None
    return CheckOutcome.OK, line
