"""쿠폰 제안 그래프 (#41 · #169). docs/rules/ai.md 쿠폰 제안, contracts/coupon-suggest/README.md.

    START ─(이미 끝난 작업)──────────────────────────────────────→ END
      └→ load_context ─(사전 점검 실패)─────────────────────→ save → END  NEEDS_FIX (PRECHECK)
              └→ generate_condition ─(형식 오류)────────────────────→ END  GENERATION_FAILED (저장 안 함)
                      └→ validate ─(통과)───────────────────→ save → END  PENDING
                          ↑   ├─(실패, 한도 남음)→ revise ┐
                          └───┼───────────────────────────┘ (revise 형식 오류면 직전 조건으로 save)
                              └─(실패, 한도 다 씀)──────────→ save → END  NEEDS_FIX (VALIDATION)

- 숫자(적용 가격 · 할인 부담 · 예산 · 마진)는 Spring 검증 API 가 계산한다. LLM 은 조건 후보와 근거 글만 만든다.
- 사전 점검에 걸리면 LLM 을 부르지 않는다 (비용). 보류 사유는 Spring 이 준 issues 를 그대로 저장한다.
- 수정 한도 = min(설정 readjustLimit, MAX_REVISIONS). 반복은 코드가 정한다 (LLM 이 정하지 않는다).
- 보류(NEEDS_FIX)도 제안으로 저장한다. 화면이 사유 · 보완 항목을 제안 상세로 보여 준다 (#145).
- 기준 날짜는 LLM 을 부를 때마다 오늘(한국)이다. Spring 의 PAST_PERIOD 도 검증 시점의 오늘을 본다.
- LLM 에는 메뉴별 할인 상한(Spring 계산) · 판매 집계만 보낸다. 원가 원본은 보내지 않는다.
- 같은 jobId(thread)로 다시 실행해도, 이미 끝난 작업이면 아무것도 하지 않는다 (중복 저장 방지).
- 재생성(#195): 작업 입력의 request(사장님 요청)와 맥락의 baseSuggestion(기준 제안)을 프롬프트에 넣는다.
  사전 점검 · 검증 · 수정 한도 · 보류 저장은 처음 추천과 같다. 부모 · REGENERATE_REQUESTED 는 Spring 이 작업 행으로 채운다.
"""

import json
from datetime import UTC, date, datetime, timedelta, timezone
from enum import StrEnum
from typing import Any, Protocol, TypedDict

from langchain_core.exceptions import ModelRefusalError, OutputParserException
from langchain_core.language_models import BaseChatModel
from langchain_core.runnables import RunnableConfig
from langgraph.graph import END, START, StateGraph

from app.clients.spring import SpringClient
from app.models.coupon import CouponCondition, CouponContext, CouponValidation, TimeRange
from app.models.suggestion import SuggestionSave
from app.prompts import render
from app.tracing import TRACE_ID_KEY

ENTRY_NODE = "load_context"                     # 처음 실행하는 노드 (작업 실행기가 첫 진행 보고에 쓴다)
GRAPH_VERSION = "coupon-suggest/2"              # 2: 재생성 요청 · 기준 제안을 프롬프트에 넣음 (#195)
MAX_REVISIONS = 2                               # 수정 한도의 코드 최대값 (#145 "#41 과 맞춘 내용" 2)
HELD_TITLE = "쿠폰 제안 보류"                    # 사전 점검에서 막혀 쿠폰 이름이 없을 때의 제목
KST = timezone(timedelta(hours=9))              # 기준 날짜용. 한국은 서머타임이 없어 고정 +9 로 충분하다
GOAL_LABELS = {"SLOW_HOURS": "한가한 시간대 매출", "SLOW_DAYS": "한가한 요일 매출", "SLOW_MENUS": "덜 팔리는 메뉴 판매"}   # #258
NO_DATA = "(자료 없음)"
# 조건을 바꿔도 풀리지 않는 검증 실패 (#187 리뷰). BUDGET_UNKNOWN 은 시작 달을 옮기면 풀릴 수 있어 넣지 않는다
UNFIXABLE_CODES = frozenset({"NO_COUPON_SETTINGS"})


class CouponOutcome(StrEnum):
    SAVED = "SAVED"                             # 검증 통과 → PENDING 제안 저장 (승인할 수 있다)
    HELD = "HELD"                               # 사전 점검 · 검증 실패 → NEEDS_FIX 제안 저장 (승인할 수 없다)
    GENERATION_FAILED = "GENERATION_FAILED"     # 첫 조건부터 LLM 이 형식에 맞지 않게 줌 → 보여 줄 조건이 없어 저장 안 함


class CouponState(TypedDict, total=False):
    """그래프가 단계마다 주고받는 값. 체크포인트(DB)에 저장되므로 Pydantic 객체 대신 JSON 으로 바꾼 dict 를 담는다."""

    # 시작할 때 넣는 값
    job_id: int
    workflow_key: str
    regenerate_request: str                     # 재생성 작업이면 사장님 요청 문구 (#195). 처음 추천이면 없다
    # 단계를 지나며 채워지는 값
    context: dict[str, Any]
    condition: dict[str, Any]
    validation: dict[str, Any]
    revisions: int
    revise_failed: bool                         # 수정 중 형식 오류 → 직전 조건 · 검증 결과로 보류 저장
    outcome: str
    suggestion_id: int


class ConditionGenerationError(Exception):
    """LLM 이 형식에 맞는 조건을 돌려주지 않았다 (모델 검사 실패 · 응답 없음 · 거절)."""


class ConditionWriter(Protocol):
    """쿠폰 조건 후보를 쓰는 쪽. 실제로는 LLM, 테스트에서는 정해진 조건을 돌려주는 가짜."""

    def write(
        self,
        context: CouponContext,
        previous: CouponCondition | None = None,
        validation: CouponValidation | None = None,
        today: date | None = None,
        request: str | None = None,
    ) -> CouponCondition: ...


def _won(amount) -> str:
    return "모름" if amount is None else f"{amount:,.0f}원"


def _hours(ranges: list[TimeRange]) -> str:
    return ", ".join(f"{r.start}~{r.end}" for r in ranges) or "종일"


def _cap(amount) -> str:
    """메뉴 1개 할인 상한. 0원은 마진이 없어 할인할 수 없는 메뉴다."""
    return "0원 (할인 불가)" if amount == 0 else _won(amount)


def _coupon_menus(menu_ids: list[int] | None, names: dict[int, str]) -> str:
    if menu_ids is None:                        # 예전 쿠폰이 글로만 적어 대상을 모름. Spring 도 충돌 판단에서 뺀다 (계약)
        return "대상 불명"
    # 빈 목록 = 매장 전체 메뉴. 목록에 없는 번호를 그대로 적으면 고를 수 있는 menuId 로 오해한다
    return ", ".join(names.get(i, f"메뉴 {i}(목록에 없음)") for i in menu_ids) or "전체 메뉴"


def _budget_text(monthly_budget, remaining) -> str:
    """이번 달 남은 예산. 월 예산은 있는데 남은 금액이 없으면, 이번 달 쿠폰의 부담을 몰라 서버가 계산하지 못한 것이다."""
    if remaining is None and monthly_budget is not None:
        return "계산 불가 (이번 달에 시작하는 쿠폰은 서버가 BUDGET_UNKNOWN 으로 받지 않으니 다음 달 시작을 고려합니다)"
    return _won(remaining)


def _period_text(period) -> str:
    if period is None:
        return "기간 모름"
    days = (period.to - period.from_).days + 1
    partial = "" if period.received_days >= days else f", {days}일 중 {period.received_days}일만 받은 일부 자료"
    return f"{period.from_} ~ {period.to}{partial}"


def _issue_lines(issues: list[dict[str, Any]], names: dict[int, str]) -> str:
    lines = []
    for issue in issues:
        menu_id = issue.get("menuId")
        menu = f" ({names.get(menu_id, menu_id)})" if menu_id is not None else ""
        lines.append(f"- {issue.get('code', '?')}{menu}: {issue.get('message') or ''}")
    return "\n".join(lines) or "- (없음)"


def _regenerate_text(context: CouponContext, request: str | None, names: dict[int, str]) -> str:
    """재생성(#195): 기준 제안 · 사장님 요청. 처음 추천이면 빈 글."""
    if request is None:
        return ""
    base = context.base_suggestion
    if base is None:                            # Spring 이 기준 제안을 주지 못함 → 요청만으로 만든다 (지어내지 않게 알린다)
        label, condition, issues = "읽지 못함", "(이전 추천안을 읽지 못했습니다. 요청과 위 자료로 새로 만듭니다)", "- (모름)"
    else:
        label = f"{base.version}번째 버전, {base.status}"
        payload = base.payload or {}
        condition = json.dumps(payload, ensure_ascii=False) if payload else "(조건 없음: 조건을 만들기 전에 사전 점검에서 보류됨)"
        evidence = base.evidence or {}
        issues = _issue_lines(evidence.get("issues") or (evidence.get("validation") or {}).get("issues") or [], names)
    # 요청에 """ 가 있으면 따옴표 칸이 그 자리에서 닫힌다 → 큰따옴표 하나로 바꿔 요청을 데이터 칸 안에 가둔다 (#290 리뷰)
    quoted = request.replace('"""', '"')
    return render("coupon-regenerate", base_label=label, base_condition=condition, base_issues=issues, request=quoted)


def build_prompt(
    context: CouponContext,
    previous: CouponCondition | None = None,
    validation: CouponValidation | None = None,
    today: date | None = None,
    request: str | None = None,
) -> str:
    """LLM 에 보낼 글. 모르는 값은 0 이 아니라 "모름" · "자료 없음"으로 적는다 (LLM 이 짐작하지 않게)."""
    settings = context.coupon_settings
    names = {m.menu_id: m.name for m in context.menus}
    menus = "\n".join(
        f"{m.menu_id} | {m.name} | {m.category or '분류 없음'} | {_won(m.price)} | {_cap(m.max_unit_discount)} | "
        f"{'모름' if m.recent_sales_qty is None else f'{m.recent_sales_qty}개'}"
        f" | {'제외' if m.menu_id in settings.excluded_menu_ids else ''}"
        for m in context.menus
    ) or "(없음)"
    by_hour = "\n".join(f"{r.hour}시 | {r.orders} | {_won(r.sales_amount)}" for r in context.sales_by_hour or []) or NO_DATA
    by_weekday = "\n".join(
        f"{r.day_of_week} | {r.orders} | {_won(r.sales_amount)} | "
        f"{r.days if r.days is not None else '모름'} | "
        f"{format(r.average_orders, '.2f') if r.average_orders is not None else '모름'}"
        for r in context.sales_by_weekday or []
    ) or NO_DATA
    coupons = "\n".join(
        f"{c.name} | {c.valid_from} ~ {c.valid_to} | "
        f"{_coupon_menus(c.menu_ids, names)} | "
        f"{', '.join(c.days_of_week) or '매일'} | {_hours(c.time_ranges)}"
        for c in context.active_coupons
    ) or "(없음)"
    feedback = ""
    if previous is not None and validation is not None:   # 고치는 단계: 재생성 부분 뒤에 둬서 '검증 문제를 고친다'가 마지막 지시가 되게 한다
        problems = "\n".join(
            f"- {i.code}{f' ({names.get(i.menu_id, i.menu_id)})' if i.menu_id is not None else ''}: {i.message}"
            for i in validation.issues
        ) or "- (구체적인 사유 없음)"
        calc = validation.calculated
        calculated = "(계산 결과 없음)" if calc is None else "\n".join(
            [f"- {names.get(m.menu_id, m.menu_id)}: 1개 할인액 {_won(m.discount_amount)}" for m in calc.menus]
            + [f"- 최대 할인 부담: {_won(calc.max_discount_amount)}",
               f"- 예산에서 최대 할인 부담을 뺀 금액: {_won(calc.budget_remaining_after)}"]
        )
        feedback = render(
            "coupon-feedback",
            previous_condition=previous.model_dump_json(exclude_none=True),
            problems=problems,
            calculated=calculated,
        )
    today = today or datetime.now(KST).date()
    return render(
        "coupon-suggest",
        feedback=feedback,
        regenerate=_regenerate_text(context, request, names),
        today=today.isoformat(),
        goal_code=settings.goal or "",
        goal=GOAL_LABELS.get(settings.goal, "모름"),
        monthly_budget=_won(settings.monthly_budget),
        budget_month=context.budget.month,
        budget=_budget_text(settings.monthly_budget, context.budget.remaining_amount),
        excluded_hours=_hours(settings.excluded_hours) if settings.excluded_hours else "없음",
        menus=menus,
        sales_period=_period_text(context.sales_period),
        sales_by_hour=by_hour,
        sales_by_weekday=by_weekday,
        active_coupons=coupons,
    )


class LlmConditionWriter:
    """LLM 구조화 출력으로 CouponCondition 을 받는다. 테스트에서는 쓰지 않는다 (실제 모델 = 과금).

    레시피 LlmDraftWriter 와 같은 방식: 형식 오류 · 모델 거절만 ConditionGenerationError 로 바꾸고,
    네트워크 · API 오류는 그대로 올려서 작업 실행기가 재시도한다. format_errors 는 회사 SDK 별 형식 실패 오류다.
    """

    def __init__(self, chat_model: BaseChatModel, format_errors: tuple[type[Exception], ...] = ()):
        self._structured = chat_model.with_structured_output(CouponCondition, method="json_schema")
        # ValueError: 구조화 출력 파서가 결과를 못 찾을 때 (ValidationError · OutputParserException 도 ValueError 다)
        self._format_errors = (ValueError, OutputParserException, ModelRefusalError, *format_errors)

    def write(self, context, previous=None, validation=None, today=None, request=None) -> CouponCondition:
        prompt = build_prompt(context, previous, validation, today, request)   # 프롬프트 파일 오류가 형식 오류로 숨지 않게 try 밖에서 만든다
        try:
            condition = self._structured.invoke(prompt)
        except self._format_errors as exc:
            raise ConditionGenerationError("모델 출력이 쿠폰 조건 형식에 맞지 않습니다") from exc
        if condition is None:
            raise ConditionGenerationError("모델이 쿠폰 조건을 돌려주지 않았습니다")
        return condition


def build_coupon_graph(spring: SpringClient, writer: ConditionWriter, checkpointer=None):
    """그래프를 조립한다. spring · writer 를 밖에서 넣어 주므로 테스트에서 가짜로 바꿀 수 있다."""

    def load_context(state: CouponState) -> dict:
        return {
            "context": spring.get_coupon_context(state["job_id"]).model_dump(mode="json"),
            "revisions": 0,
        }

    def generate_condition(state: CouponState) -> dict:
        try:
            condition = writer.write(CouponContext.model_validate(state["context"]), request=state.get("regenerate_request"))
        except ConditionGenerationError:
            return {"outcome": CouponOutcome.GENERATION_FAILED.value}
        return {"condition": condition.model_dump(mode="json")}

    def revise(state: CouponState) -> dict:
        try:
            condition = writer.write(
                CouponContext.model_validate(state["context"]),
                previous=CouponCondition.model_validate(state["condition"]),
                validation=CouponValidation.model_validate(state["validation"]),
                request=state.get("regenerate_request"),   # 고칠 때도 사장님 요청을 잊지 않게
            )
        except ConditionGenerationError:
            return {"revise_failed": True}
        return {"condition": condition.model_dump(mode="json"), "revisions": state["revisions"] + 1}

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
        generation_context = {
            "jobId": state["job_id"],
            "graphVersion": GRAPH_VERSION,
            "revisions": state["revisions"],
            "generatedAt": datetime.now(UTC).isoformat(),   # 기준 시각 (offset 이 붙은 ISO 8601)
        }
        saved = spring.save_suggestion(
            state["job_id"],
            SuggestionSave(
                workflow_key=state["workflow_key"],
                suggestion_type="COUPON",
                title=title,
                summary=summary,
                payload=state.get("condition", {}),
                evidence={"stage": stage, "issues": issues, "validation": validation, "revisions": state["revisions"]},
                generation_context=generation_context,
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

    def after_generate(state: CouponState) -> str:
        return END if state.get("outcome") else "validate"

    def after_validate(state: CouponState) -> str:
        if state["validation"]["valid"]:
            return "save"
        codes = {issue["code"] for issue in state["validation"]["issues"]}
        if codes and codes <= UNFIXABLE_CODES:
            return "save"                       # 조건을 바꿔도 풀리지 않는 실패만 남았다 → LLM 을 더 부르지 않고 보류
        limit = min(state["context"]["couponSettings"]["readjustLimit"], MAX_REVISIONS)
        return "save" if state["revisions"] >= limit else "revise"

    def after_revise(state: CouponState) -> str:
        return "save" if state.get("revise_failed") else "validate"

    builder = StateGraph(CouponState)
    builder.add_node(ENTRY_NODE, load_context)
    builder.add_node("generate_condition", generate_condition)
    builder.add_node("validate", validate)
    builder.add_node("revise", revise)
    builder.add_node("save", save)

    builder.add_conditional_edges(START, skip_if_done, [ENTRY_NODE, END])
    builder.add_conditional_edges(ENTRY_NODE, after_context, ["generate_condition", "save"])
    builder.add_conditional_edges("generate_condition", after_generate, ["validate", END])
    builder.add_conditional_edges("validate", after_validate, ["save", "revise"])
    builder.add_conditional_edges("revise", after_revise, ["validate", "save"])
    builder.add_edge("save", END)

    return builder.compile(checkpointer=checkpointer)
