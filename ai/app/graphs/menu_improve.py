"""메뉴 개선 추천 그래프 (#137, 작업 MENU_IMPROVE_SUGGEST). docs/rules/ai.md 메뉴 개선 추천, contracts/menu-improve/README.md.

    START ─(이미 끝난 작업)─────────────────────────────────→ END
      └→ load_context → generate ─(형식 오류)─────────────────→ END  GENERATION_FAILED (저장 안 함)
                          ↑   └→ check_name ─(겹치지 않음)→ save → END  SAVED
                          └──────────┤(겹침, 처음: 겹친 이름을 알려 주고 다시)
                                     └(겹침, 다시 만든 뒤에도)───────────→ END  GENERATION_FAILED (저장 안 함)

- 맥락이 409(원가를 계산할 수 없게 됨)면 SpringRejected 가 그대로 올라가 작업 실행기가 SPRING_REJECTED 로 끝낸다.
- 이름을 다시 만들다 형식 오류가 나거나 다시 만든 이름도 겹치면 GENERATION_FAILED 다. 글은 겹친 이름을
  전제로 썼을 수 있어 이름만 지워 저장하면 글과 이름이 어긋난다. 정기 작업이 다음 날 다시 시도한다.
- evidence 는 맥락 값을 그대로 옮긴다. summary 는 후보 이유로 코드가 만든다 (LLM 이 쓰지 않은 사실만).
- 같은 jobId(thread)로 다시 실행해도, 이미 끝난 작업이면 아무것도 하지 않는다 (중복 저장 방지).
- 숫자는 Spring 이 계산한 값을 옮겨 적기만 한다. 단가 상승률 같은 새 숫자를 코드도 LLM 도 만들지 않는다.
- 판매가 칸은 LLM 에 보내지 않는다 (글에 판매가를 쓰지 않게. 화면이 참고 판매가를 따로 보여 준다).
  원가 + 이익으로 셈할 수는 있지만, 프롬프트가 새로 계산하지 말라고 막는다.
  지금 / 비교 시점 판매가가 다르면 "바뀜" 이라는 사실만 알린다.
- 판매량 · 매출은 맥락에 없고 보내지도 않는다 (판매 부진은 쿠폰 추천이 다룬다).
- 모르는 값은 0 이 아니라 "모름" · "비교 자료 없음" 으로 적는다 (LLM 이 짐작하지 않게).
"""

from datetime import UTC, datetime
from enum import StrEnum
from typing import Any, Protocol, TypedDict

from langchain_core.exceptions import ModelRefusalError, OutputParserException
from langchain_core.language_models import BaseChatModel
from langchain_core.runnables import RunnableConfig
from langgraph.graph import END, START, StateGraph

from app.clients.spring import SpringClient
from app.graphs.recipe import _plain
from app.models.menu_improve import (
    Amount,
    MenuImproveContext,
    MenuImproveDraft,
    MenuImproveLine,
    MenuImprovePayload,
)
from app.models.suggestion import SuggestionSave
from app.prompts import render
from app.tracing import TRACE_ID_KEY

ENTRY_NODE = "load_context"                     # 처음 실행하는 노드 (작업 실행기가 첫 진행 보고에 쓴다)
GRAPH_VERSION = "menu-improve/1"
TITLE_PREFIX = "메뉴 개선 추천: "
EVIDENCE_KEYS = ("baseDate", "comparedDate", "target", "lines")   # 맥락에서 근거로 그대로 옮기는 칸
NO_COMPARISON = "비교 자료 없음"
UNIT_LABELS = {"G": "g", "ML": "ml", "EA": "개"}
COST_GROUP_LABELS = {"DRINK": "음료 (우유 없음)", "MILK_DRINK": "우유 든 음료", "DESSERT": "디저트 · 푸드"}
# 10% = Spring MenuImproveTargetService.PROFIT_DROP_PERCENT. 그 값이 바뀌면 같이 고친다
REASON_LABELS = {
    "COST_RATE_OVER_TARGET": "지금 원가율이 목표 원가율보다 높음",
    "PROFIT_DROPPED": "1개당 이익이 비교 시점보다 10% 이상 줄어듦",
}


class ImproveGenerationError(Exception):
    """LLM 이 형식에 맞는 추천을 돌려주지 않았다 (모델 검사 실패 · 응답 없음 · 거절)."""


class ImproveWriter(Protocol):
    """개선 추천을 쓰는 쪽. 실제로는 LLM, 테스트에서는 정해진 추천을 돌려주는 가짜.

    rejected_name: 앞에서 제안했다가 기존 이름과 겹친 새 이름. 있으면 다른 이름으로 다시 쓰게 한다.
    """

    def write(self, context: MenuImproveContext, rejected_name: str | None = None) -> MenuImproveDraft: ...


def _num(value: Amount) -> str:
    """받은 숫자를 읽기 좋게 적는다 (계산하지 않는다). 1370.0 → 1,370 · 2.5 → 2.5"""
    if isinstance(value, float) and value.is_integer():
        value = int(value)
    if isinstance(value, int):
        return f"{value:,}"
    return f"{value:,.4f}".rstrip("0").rstrip(".")


def _won(amount: Amount | None, missing: str = NO_COMPARISON) -> str:
    return missing if amount is None else f"{_num(amount)}원"


def _rate(rate: Amount) -> str:
    return f"{_num(rate)}%"


def _unit_cost(cost: Amount | None, unit: str) -> str:
    return "모름" if cost is None else f"1{UNIT_LABELS[unit]}당 {_num(cost)}원"


def _line(line: MenuImproveLine) -> str:
    change = ""
    if line.unit_cost is not None and line.previous_unit_cost is not None:
        if line.unit_cost > line.previous_unit_cost:
            change = " (오름)"
        elif line.unit_cost < line.previous_unit_cost:
            change = " (내림)"
        else:
            change = " (같음)"
    return (
        f"{line.item_name} | {_num(line.quantity)}{UNIT_LABELS[line.unit]} | "
        f"{_unit_cost(line.previous_unit_cost, line.unit)} → {_unit_cost(line.unit_cost, line.unit)}{change}"
    )


def _profit_change(context: MenuImproveContext) -> str:
    target = context.target
    if target.profit_change_rate is not None:
        return _rate(target.profit_change_rate)
    if target.previous_gross_profit is None:
        return NO_COMPARISON
    return "계산할 수 없음 (비교 시점 이익이 0원 이하)"


def build_prompt(context: MenuImproveContext, rejected_name: str | None = None) -> str:
    """LLM 에 보낼 글. 판매가 칸은 넣지 않는다."""
    target = context.target
    price_changed = target.previous_price is not None and target.previous_price != target.price
    target_rate = _rate(target.target_cost_rate)
    if target.target_cost_rate_default:
        target_rate += " (매장이 정하지 않아 기본값)"
    reasons = "\n".join(f"- {REASON_LABELS[code]}" for code in target.reasons if code in REASON_LABELS) or "(없음)"
    menu_names = ", ".join(dict.fromkeys(context.menu_names)) or "(없음)"     # 같은 이름은 한 번만
    feedback = render("menu-improve-rename", rejected_name=rejected_name) if rejected_name else ""
    return render(
        "menu-improve",
        feedback=feedback,
        base_date=context.base_date.isoformat(),
        compared_date=context.compared_date.isoformat(),
        menu_name=target.name,
        category=target.category or "분류 없음",
        cost_group=COST_GROUP_LABELS.get(target.cost_group, "그룹 없음 (매장 기본 목표 원가율)"),
        price_note="- 판매가: 비교 시점 뒤에 바뀜\n" if price_changed else "",
        cost=_won(target.cost),
        cost_rate=_rate(target.cost_rate),
        target_cost_rate=target_rate,
        gross_profit=_won(target.gross_profit),
        previous_cost=_won(target.previous_cost),
        previous_gross_profit=_won(target.previous_gross_profit),
        profit_change_rate=_profit_change(context),
        reasons=reasons,
        lines="\n".join(_line(line) for line in context.lines) or "(없음)",
        menu_names=menu_names,
    )


class LlmImproveWriter:
    """LLM 구조화 출력으로 MenuImproveDraft 를 받는다. 테스트에서는 쓰지 않는다 (실제 모델 = 과금).

    쿠폰 LlmConditionWriter 와 같은 방식: 형식 오류 · 모델 거절만 ImproveGenerationError 로 바꾸고,
    네트워크 · API 오류는 그대로 올려서 작업 실행기가 재시도한다. format_errors 는 회사 SDK 별 형식 실패 오류다.
    """

    def __init__(self, chat_model: BaseChatModel, format_errors: tuple[type[Exception], ...] = ()):
        self._structured = chat_model.with_structured_output(MenuImproveDraft, method="json_schema")
        # ValueError: 구조화 출력 파서가 결과를 못 찾을 때 (ValidationError · OutputParserException 도 ValueError 다)
        self._format_errors = (ValueError, OutputParserException, ModelRefusalError, *format_errors)

    def write(self, context: MenuImproveContext, rejected_name: str | None = None) -> MenuImproveDraft:
        prompt = build_prompt(context, rejected_name)     # 프롬프트 파일 오류가 형식 오류로 숨지 않게 try 밖에서 만든다
        try:
            draft = self._structured.invoke(prompt)
        except self._format_errors as exc:
            raise ImproveGenerationError("모델 출력이 개선 추천 형식에 맞지 않습니다") from exc
        if draft is None:
            raise ImproveGenerationError("모델이 개선 추천을 돌려주지 않았습니다")
        return draft


# ---------- 그래프 ----------


class ImproveOutcome(StrEnum):
    SAVED = "SAVED"                             # 제안 저장
    GENERATION_FAILED = "GENERATION_FAILED"     # LLM 이 형식에 맞는 추천을 주지 못함 · 다시 만든 이름도 겹침 → 저장 안 함


class ImproveState(TypedDict, total=False):
    """그래프가 단계마다 주고받는 값. 체크포인트(DB)에 저장되므로 Pydantic 객체 대신 JSON 으로 바꾼 dict 를 담는다."""

    # 시작할 때 넣는 값
    job_id: int
    workflow_key: str
    menu_id: int                                # 작업 입력의 menuId (payload 에 그대로)
    # 단계를 지나며 채워지는 값
    context: dict[str, Any]
    draft: dict[str, Any]
    rejected_name: str                          # 처음 만든 새 이름이 겹쳤을 때 그 이름 (다시 만들 때 알려 준다)
    outcome: str
    suggestion_id: int


def taken_name(name: str | None, context: dict[str, Any]) -> bool:
    """새 이름이 지금 이름이나 기존 메뉴 이름과 같은지 (띄어쓰기 · 영문 대소문자 무시, Spring 과 거의 같은 기준).

    전각 공백 같은 특수 공백 · 일부 외국어 대소문자(ß 등)는 Spring(RecipeDraftService.sameNameKey)과 다르게 볼 수 있다.
    """
    if name is None:
        return False
    key = _plain(name)
    return any(_plain(existing) == key for existing in [context["target"]["name"], *context["menuNames"]])


def improve_evidence(context: dict[str, Any]) -> dict[str, Any]:
    """근거 = 맥락 값 그대로 (Spring 자동 생성이 evidence.target 으로 "같은 상황이면 다시 만들지 않음"을 판단한다)."""
    return {key: context[key] for key in EVIDENCE_KEYS}


def improve_summary(reasons: list[str]) -> str | None:
    """후보 이유로 만든 한 줄 요약. LLM 이 쓰지 않은 사실만 적는다. 이유가 없으면 None."""
    cost_over, profit_dropped = "COST_RATE_OVER_TARGET" in reasons, "PROFIT_DROPPED" in reasons
    if cost_over and profit_dropped:
        return "원가율이 목표를 넘고 1개당 이익이 줄었어요"
    if cost_over:
        return "원가율이 목표를 넘었어요"
    if profit_dropped:
        # 28일 = Spring MenuImproveTargetService.COMPARE_DAYS. 그 값이 바뀌면 같이 고친다
        return "1개당 이익이 28일 전보다 줄었어요"
    return None


def build_menu_improve_graph(spring: SpringClient, writer: ImproveWriter, checkpointer=None):
    """그래프를 조립한다. spring · writer 를 밖에서 넣어 주므로 테스트에서 가짜로 바꿀 수 있다."""

    def load_context(state: ImproveState) -> dict:
        return {"context": spring.get_menu_improve_context(state["job_id"]).model_dump(mode="json")}

    def generate(state: ImproveState) -> dict:
        try:
            draft = writer.write(
                MenuImproveContext.model_validate(state["context"]), rejected_name=state.get("rejected_name")
            )
        except ImproveGenerationError:
            return {"outcome": ImproveOutcome.GENERATION_FAILED.value}
        return {"draft": draft.model_dump(mode="json")}

    def check_name(state: ImproveState) -> dict:
        name = state["draft"]["suggestedName"]
        if not taken_name(name, state["context"]):
            return {}
        if state.get("rejected_name") is None:
            return {"rejected_name": name}      # 한 번 다시 만든다
        return {"outcome": ImproveOutcome.GENERATION_FAILED.value}

    def save(state: ImproveState, config: RunnableConfig) -> dict:
        context = state["context"]
        draft = MenuImproveDraft.model_validate(state["draft"])
        payload = MenuImprovePayload(
            menu_id=state["menu_id"], direction=draft.direction, suggested_name=draft.suggested_name
        )
        generation_context = {
            "jobId": state["job_id"],
            "graphVersion": GRAPH_VERSION,
            "renamed": state.get("rejected_name") is not None,     # 이름이 겹쳐 한 번 다시 만들었는지
            "generatedAt": datetime.now(UTC).isoformat(),          # 기준 시각 (offset 이 붙은 ISO 8601)
        }
        saved = spring.save_suggestion(
            state["job_id"],
            SuggestionSave(
                workflow_key=state["workflow_key"],
                suggestion_type="MENU",
                title=TITLE_PREFIX + context["target"]["name"],
                summary=improve_summary(context["target"]["reasons"]),
                payload=payload.model_dump(mode="json"),
                evidence=improve_evidence(context),
                generation_context=generation_context,
                # 워커가 넣어 준 이번 실행의 LangSmith 루트 실행 ID (추적을 끄면 없음)
                langsmith_trace_id=config.get("configurable", {}).get(TRACE_ID_KEY),
            ),
        )
        return {"suggestion_id": saved.suggestion_id, "outcome": ImproveOutcome.SAVED.value}

    # ---------- 갈림길 (다음에 갈 노드 이름을 돌려준다) ----------

    def skip_if_done(state: ImproveState) -> str:
        return END if state.get("outcome") else ENTRY_NODE

    def after_generate(state: ImproveState) -> str:
        return END if state.get("outcome") else "check_name"

    def after_check(state: ImproveState) -> str:
        if state.get("outcome"):                # 다시 만든 뒤에도 겹침
            return END
        # 겹친 이름이 그대로면 아직 다시 만들지 않은 것이다
        return "generate" if taken_name(state["draft"]["suggestedName"], state["context"]) else "save"

    builder = StateGraph(ImproveState)
    builder.add_node(ENTRY_NODE, load_context)
    builder.add_node("generate", generate)
    builder.add_node("check_name", check_name)
    builder.add_node("save", save)

    builder.add_conditional_edges(START, skip_if_done, [ENTRY_NODE, END])
    builder.add_edge(ENTRY_NODE, "generate")
    builder.add_conditional_edges("generate", after_generate, ["check_name", END])
    builder.add_conditional_edges("check_name", after_check, ["generate", "save", END])
    builder.add_edge("save", END)

    return builder.compile(checkpointer=checkpointer)
