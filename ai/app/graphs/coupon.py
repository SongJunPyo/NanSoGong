"""쿠폰 제안 그래프 (#41 · #169). docs/rules/ai.md 쿠폰 제안, contracts/coupon-suggest/README.md.

    START ─(이미 끝난 작업)────────────────────────────────→ END
      └→ load_context ─(사전 점검 실패)──────────────→ save → END  NEEDS_FIX (PRECHECK)
              └→ generate_condition → validate ──────→ save → END  PENDING · NEEDS_FIX (VALIDATION)

- 숫자(적용 가격 · 할인 부담 · 예산 · 마진)는 Spring 검증 API 가 계산한다. LLM 은 조건 후보와 근거 글만 만든다.
- 사전 점검에 걸리면 LLM 을 부르지 않는다 (비용). 보류 사유는 Spring 이 준 issues 를 그대로 저장한다.
- 보류(NEEDS_FIX)도 제안으로 저장한다. 화면이 사유 · 보완 항목을 제안 상세로 보여 준다 (#145).
- 같은 jobId(thread)로 다시 실행해도, 이미 끝난 작업이면 아무것도 하지 않는다 (중복 저장 방지).
"""

from datetime import UTC, datetime
from enum import StrEnum
from typing import Any, Protocol, TypedDict

from langchain_core.runnables import RunnableConfig
from langgraph.graph import END, START, StateGraph

from app.clients.spring import SpringClient
from app.models.coupon import CouponCondition, CouponContext, CouponValidation
from app.models.recipe import RecipeGenerationContext
from app.models.suggestion import SuggestionSave
from app.tracing import TRACE_ID_KEY

ENTRY_NODE = "load_context"                     # 처음 실행하는 노드 (작업 실행기가 첫 진행 보고에 쓴다)
GRAPH_VERSION = "coupon-suggest/1"
HELD_TITLE = "쿠폰 제안 보류"                    # 사전 점검에서 막혀 쿠폰 이름이 없을 때의 제목


class CouponOutcome(StrEnum):
    SAVED = "SAVED"                             # 검증 통과 → PENDING 제안 저장 (승인할 수 있다)
    HELD = "HELD"                               # 사전 점검 · 검증 실패 → NEEDS_FIX 제안 저장 (승인할 수 없다)


class CouponState(TypedDict, total=False):
    """그래프가 단계마다 주고받는 값. 체크포인트(DB)에 저장되므로 Pydantic 객체 대신 JSON 으로 바꾼 dict 를 담는다."""

    # 시작할 때 넣는 값
    job_id: int
    workflow_key: str
    # 단계를 지나며 채워지는 값
    context: dict[str, Any]
    condition: dict[str, Any]
    validation: dict[str, Any]
    revisions: int
    outcome: str
    suggestion_id: int


class ConditionWriter(Protocol):
    """쿠폰 조건 후보를 쓰는 쪽. 실제로는 LLM, 테스트에서는 정해진 조건을 돌려주는 가짜."""

    def write(
        self,
        context: CouponContext,
        previous: CouponCondition | None = None,
        validation: CouponValidation | None = None,
    ) -> CouponCondition: ...


def build_coupon_graph(spring: SpringClient, writer: ConditionWriter, checkpointer=None):
    """그래프를 조립한다. spring · writer 를 밖에서 넣어 주므로 테스트에서 가짜로 바꿀 수 있다."""

    def load_context(state: CouponState) -> dict:
        return {"context": spring.get_coupon_context(state["job_id"]).model_dump(mode="json"), "revisions": 0}

    def generate_condition(state: CouponState) -> dict:
        condition = writer.write(CouponContext.model_validate(state["context"]))
        return {"condition": condition.model_dump(mode="json")}

    def validate(state: CouponState) -> dict:
        validation = spring.validate_coupon(state["job_id"], CouponCondition.model_validate(state["condition"]))
        return {"validation": validation.model_dump(mode="json")}

    def save(state: CouponState, config: RunnableConfig) -> dict:
        precheck = state["context"]["precheck"]
        validation = state.get("validation")
        if not precheck["ok"]:
            stage, issues, title, summary = "PRECHECK", precheck["issues"], HELD_TITLE, None
        else:
            # 검증에 실패한 조건도 이름 · 근거는 그대로 보여 준다 (무엇이 왜 보류됐는지 알 수 있게)
            stage, issues = (None, []) if validation["valid"] else ("VALIDATION", validation["issues"])
            title, summary = state["condition"]["name"], state["condition"]["reason"]
        held = stage is not None
        generation_context = RecipeGenerationContext(   # 칸(jobId · graphVersion · revisions · generatedAt)이 같아 레시피 것을 그대로 쓴다
            job_id=state["job_id"],
            graph_version=GRAPH_VERSION,
            revisions=state["revisions"],
            generated_at=datetime.now(UTC),
        )
        saved = spring.save_suggestion(
            state["job_id"],
            SuggestionSave(
                workflow_key=state["workflow_key"],
                suggestion_type="COUPON",
                title=title,
                summary=summary,
                payload=state.get("condition", {}),
                evidence={"stage": stage, "issues": issues, "validation": validation, "revisions": state["revisions"]},
                generation_context=generation_context.model_dump(mode="json"),
                # 워커가 넣어 준 이번 실행의 LangSmith 루트 실행 ID (추적을 끄면 없음)
                langsmith_trace_id=config.get("configurable", {}).get(TRACE_ID_KEY),
                status="NEEDS_FIX" if held else "PENDING",
            ),
        )
        outcome = CouponOutcome.HELD if held else CouponOutcome.SAVED
        return {"suggestion_id": saved.suggestion_id, "outcome": outcome.value}

    # ---------- 갈림길 (다음에 갈 노드 이름을 돌려준다) ----------

    def skip_if_done(state: CouponState) -> str:
        return END if state.get("outcome") else ENTRY_NODE

    def after_context(state: CouponState) -> str:
        return "generate_condition" if state["context"]["precheck"]["ok"] else "save"

    builder = StateGraph(CouponState)
    builder.add_node(ENTRY_NODE, load_context)
    builder.add_node("generate_condition", generate_condition)
    builder.add_node("validate", validate)
    builder.add_node("save", save)

    builder.add_conditional_edges(START, skip_if_done, [ENTRY_NODE, END])
    builder.add_conditional_edges(ENTRY_NODE, after_context, ["generate_condition", "save"])
    builder.add_edge("generate_condition", "validate")
    builder.add_edge("validate", "save")
    builder.add_edge("save", END)

    return builder.compile(checkpointer=checkpointer)
