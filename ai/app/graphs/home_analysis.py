"""홈 AI 운영 분석 그래프 (#298, 작업 OPERATIONS_ANALYSIS · scope HOME). contracts/home-analysis/README.md.

    START ─(이미 끝난 작업)──────────────────────────────→ END
      └→ load_context → generate ─(형식 오류)──────────────→ END  GENERATION_FAILED (저장 안 함)
                          ↑   └→ check ─(통과)────→ save → END  SAVED
                          └────────┤(문제 있음, 한도 남음: 문제를 알려 주고 다시)
                                   └(문제 있음, 한도 다 씀)──────→ END  VALIDATION_FAILED (저장 안 함)

매출 분석 그래프(app/graphs/sales_analysis.py)와 단계 · 끝나는 곳이 같다. 결과 종류(AnalysisOutcome) · 형식 오류(AnalysisGenerationError)도 그쪽 것을 쓴다.
- 숫자(매출 · 재고 · 증감)는 Spring 이 계산해 맥락으로 준다. 쓰는 쪽(HomeAnalysisWriter)은 요약 · 처리할 일 · 제안 충돌 글만 쓴다.
  지금은 쓰는 쪽의 약속만 있다. 프롬프트 · 실제 LLM 작성기는 아직 없다.
- 결과는 제안이 아니라 ai_job.result 에 저장한다 (home-analysis-result). 기준 시각 · 부족한 자료는 맥락 값, 기준 날짜는 작업 입력 값을 코드가 옮긴다.
- 분석은 새 제안을 만들지 않는다. 결정 대기 제안을 suggestionId 로 가리키기만 한다. 충돌 표시는 승인을 막지 않는다.
- 부족한 자료(missing)가 있어도 쓰는 쪽을 부른다. 읽지 못한 묶음은 null 그대로 넘긴다 (0 으로 바꾸지 않는다).
- 다시 쓰기 한도(MAX_REVISIONS)를 다 써도 검사에 걸리면 아무것도 저장하지 않고 실패로 끝낸다 (걸린 항목만 빼고 저장하지 않는다).
- 맥락 · 저장이 400 · 404 · 409 면 SpringRejected 가 그대로 올라가 작업 실행기가 SPRING_REJECTED 로 끝낸다.
- 같은 jobId(thread)로 다시 실행해도, 이미 끝난 작업이면 아무것도 하지 않는다. 저장을 다시 보내도 Spring 이 처음 결과를 돌려준다.

출력 검사 (draft_problems): Spring 에 저장하기 전에 본다. 문제 문장은 쓰는 쪽에 돌려줘 다시 쓰게 하는 데 쓴다.
- 문장(summary · tasks 의 title · reason · conflicts 의 reason) 속 숫자 · 날짜는 맥락에 있는 값만 쓴다.
  규칙은 매출 분석과 같다 (app/graphs/sales_analysis.py: 값으로 비교, 반올림 · 단위를 바꾼 값은 없는 숫자)
  - 맥락 home 의 모든 값과 결정 대기 제안의 제목 · 요약 · 기준일을 본다
  - 번호 칸(itemId · purchaseOrderId 처럼 이름이 Id 로 끝나는 칸)과 suggestionId 는 숫자로 쓸 수 없다
- 처리할 일의 suggestionId: 결정 대기 제안 목록에 있고 유형이 같아야 한다. RECEIVING · INVENTORY · REVIEW 는 null
  (어기면 Spring 저장이 400 이라 먼저 잡는다)
- 제안 충돌의 suggestionId · relatedSuggestionId: 결정 대기 제안 목록에 있어야 한다 (어기면 Spring 400).
  DUPLICATE 는 겹치는 다른 제안 번호가 있어야 하고, STOCK_SHORTAGE 는 relatedSuggestionId 가 null 이다
  (이 둘은 Spring 이 보지 않는다. 화면이 뜻을 알 수 없는 충돌을 저장하지 않으려고 여기서 본다)
- 한계
  - 숫자가 맥락에 있는지만 본다. 다른 항목에 붙인 숫자 · 반대로 쓴 증감 방향은 통과한다 (매출 분석과 같다)
  - 충돌이 실제로 맞는지(그 제안이 부족한 재료를 쓰는지, 두 제안이 정말 겹치는지)는 보지 않는다
  - 맥락에 일수 칸이 없어 "7일 안" 같은 일수는 그 일(日)이 맥락 날짜에 있을 때만 통과한다
  - UTC 로 온 시각(sales.syncedUntil)은 적힌 날짜 그대로 본다 (한국 날짜와 하루 다를 수 있다)
"""

from typing import Any, Protocol, TypedDict

from langgraph.graph import END, START, StateGraph

from app.clients.spring import SpringClient
from app.graphs import sales_analysis
from app.graphs.sales_analysis import AnalysisGenerationError, AnalysisOutcome, unknown_numbers
from app.models.home_analysis import HomeAnalysisContext, HomeAnalysisDraft, HomeAnalysisResult

ENTRY_NODE = "load_context"                     # 처음 실행하는 노드 (작업 실행기가 첫 진행 보고에 쓴다)
GRAPH_VERSION = "home-analysis/1"
MAX_REVISIONS = 2                               # 검사에 걸렸을 때 다시 쓰게 하는 횟수 (매출 분석과 같다)

# ---------- 출력 검사 ----------

# 제안을 가리킬 수 있는 할 일 유형 (= 제안 유형). 나머지(RECEIVING · INVENTORY · REVIEW)는 가리킬 제안이 없다
LINKABLE_TASK_TYPES = frozenset({"PURCHASE", "COUPON", "MENU"})
ID_SUFFIXES = ("Id", "Ids")                     # 번호 칸 이름의 끝


def _without_ids(value: Any) -> Any:
    """dict · list 안쪽에서 번호 칸을 뺀 값 (번호가 금액 · 수량으로 통과하지 않게)."""
    if isinstance(value, dict):
        return {key: _without_ids(child) for key, child in value.items() if not key.endswith(ID_SUFFIXES)}
    if isinstance(value, list):
        return [_without_ids(child) for child in value]
    return value


def allowed_keys(context: dict[str, Any]) -> set[tuple]:
    """문장에 쓸 수 있는 숫자 · 날짜의 키. context 는 맥락 응답 JSON 모양이다 (model_dump(mode="json")).

    매출 분석의 allowed_keys 는 맥락의 sales 묶음 아래를 읽는다. 홈 묶음을 그 자리에 넣어 같은 규칙을 쓴다.
    """
    return sales_analysis.allowed_keys({
        "sales": _without_ids(context["home"]),
        "pendingSuggestions": context["pendingSuggestions"],
    })


def draft_problems(draft: HomeAnalysisDraft, context: dict[str, Any]) -> list[str]:
    """이 출력을 저장하면 안 되는 이유들. 빈 목록이면 통과."""
    allowed = allowed_keys(context)
    pending = {s["suggestionId"]: s["suggestionType"] for s in context["pendingSuggestions"]}
    problems: list[str] = []

    texts = [(f"요약 {i}", line) for i, line in enumerate(draft.summary, 1)]
    texts += [(f"처리할 일 {i}", f"{task.title} {task.reason}") for i, task in enumerate(draft.tasks, 1)]
    texts += [(f"제안 충돌 {i}", conflict.reason) for i, conflict in enumerate(draft.conflicts, 1)]
    for label, text in texts:
        unknown = unknown_numbers(text, allowed)
        if unknown:
            problems.append(f"{label}: 받은 자료에 없는 숫자 {', '.join(unknown)}")

    for i, task in enumerate(draft.tasks, 1):
        if task.suggestion_id is None:
            continue
        if task.type not in LINKABLE_TASK_TYPES:
            problems.append(f"처리할 일 {i}: type {task.type} 은 제안을 가리킬 수 없음 (suggestionId 는 null)")
        elif task.suggestion_id not in pending:
            problems.append(f"처리할 일 {i}: 결정 대기 제안 목록에 없는 suggestionId {task.suggestion_id}")
        elif pending[task.suggestion_id] != task.type:
            problems.append(
                f"처리할 일 {i}: suggestionId {task.suggestion_id} 는 {pending[task.suggestion_id]} 제안이라 "
                f"type {task.type} 과 맞지 않음"
            )

    for i, conflict in enumerate(draft.conflicts, 1):
        related = conflict.related_suggestion_id
        if conflict.suggestion_id not in pending:
            problems.append(f"제안 충돌 {i}: 결정 대기 제안 목록에 없는 suggestionId {conflict.suggestion_id}")
        if conflict.kind == "STOCK_SHORTAGE":
            if related is not None:
                problems.append(f"제안 충돌 {i}: STOCK_SHORTAGE 는 relatedSuggestionId 를 쓰지 않음 (null)")
        elif related is None:
            problems.append(f"제안 충돌 {i}: DUPLICATE 는 relatedSuggestionId 에 겹치는 다른 제안 번호가 필요함")
        elif related == conflict.suggestion_id:
            problems.append(f"제안 충돌 {i}: 제안 {related} 이 자기 자신과 겹칠 수 없음")
        elif related not in pending:
            problems.append(f"제안 충돌 {i}: 결정 대기 제안 목록에 없는 relatedSuggestionId {related}")
    return problems


# ---------- 그래프 ----------


class HomeAnalysisWriter(Protocol):
    """요약 · 처리할 일 · 제안 충돌을 쓰는 쪽. 실제로는 LLM, 테스트에서는 정해진 결과를 돌려주는 가짜.

    previous · problems: 앞에서 쓴 결과와 검사에서 나온 문제. 있으면 그 문제를 고쳐 다시 쓰게 한다.
    형식에 맞는 결과를 내지 못하면 AnalysisGenerationError 를 던진다.
    """

    def write(
        self,
        context: HomeAnalysisContext,
        previous: HomeAnalysisDraft | None = None,
        problems: list[str] | None = None,
    ) -> HomeAnalysisDraft: ...


class HomeAnalysisState(TypedDict, total=False):
    """그래프가 단계마다 주고받는 값. 체크포인트(DB)에 저장되므로 Pydantic 객체 대신 JSON 으로 바꾼 dict 를 담는다."""

    # 시작할 때 넣는 값
    job_id: int
    business_date: str                          # 작업 입력의 기준 날짜 (yyyy-MM-dd). Spring 이 결과의 날짜와 대조한다
    # 단계를 지나며 채워지는 값
    context: dict[str, Any]
    draft: dict[str, Any]
    problems: list[str]                         # 마지막 검사에서 나온 문제. 빈 목록이면 통과
    revisions: int
    outcome: str


def build_home_analysis_graph(spring: SpringClient, writer: HomeAnalysisWriter, checkpointer=None):
    """그래프를 조립한다. spring · writer 를 밖에서 넣어 주므로 테스트에서 가짜로 바꿀 수 있다."""

    def load_context(state: HomeAnalysisState) -> dict:
        context = spring.get_home_analysis_context(state["job_id"])
        return {"context": context.model_dump(mode="json"), "revisions": 0}

    def generate(state: HomeAnalysisState) -> dict:
        problems = state.get("problems")        # 있으면 다시 쓰는 차례다
        previous = HomeAnalysisDraft.model_validate(state["draft"]) if problems else None
        try:
            draft = writer.write(HomeAnalysisContext.model_validate(state["context"]), previous, problems or None)
        except AnalysisGenerationError:
            return {"outcome": AnalysisOutcome.GENERATION_FAILED.value}
        return {"draft": draft.model_dump(mode="json"), "revisions": state["revisions"] + (1 if problems else 0)}

    def check(state: HomeAnalysisState) -> dict:
        problems = draft_problems(HomeAnalysisDraft.model_validate(state["draft"]), state["context"])
        if problems and state["revisions"] >= MAX_REVISIONS:
            return {"problems": problems, "outcome": AnalysisOutcome.VALIDATION_FAILED.value}
        return {"problems": problems}

    def save(state: HomeAnalysisState) -> dict:
        home = state["context"]["home"]
        result = HomeAnalysisResult.model_validate({
            **state["draft"],
            "dataAsOf": home["dataAsOf"],
            "businessDate": state["business_date"],     # 맥락이 아니라 작업 입력의 날짜 (다르면 Spring 400)
            "missing": home["missing"],
        })
        spring.save_home_analysis_result(state["job_id"], result)
        return {"outcome": AnalysisOutcome.SAVED.value}

    # ---------- 갈림길 (다음에 갈 노드 이름을 돌려준다) ----------

    def skip_if_done(state: HomeAnalysisState) -> str:
        return END if state.get("outcome") else ENTRY_NODE

    def after_generate(state: HomeAnalysisState) -> str:
        return END if state.get("outcome") else "check"

    def after_check(state: HomeAnalysisState) -> str:
        if state.get("outcome"):                # 한도를 다 쓰고도 문제가 남음
            return END
        return "generate" if state["problems"] else "save"

    builder = StateGraph(HomeAnalysisState)
    builder.add_node(ENTRY_NODE, load_context)
    builder.add_node("generate", generate)
    builder.add_node("check", check)
    builder.add_node("save", save)

    builder.add_conditional_edges(START, skip_if_done, [ENTRY_NODE, END])
    builder.add_edge(ENTRY_NODE, "generate")
    builder.add_conditional_edges("generate", after_generate, ["check", END])
    builder.add_conditional_edges("check", after_check, ["generate", "save", END])
    builder.add_edge("save", END)

    return builder.compile(checkpointer=checkpointer)
