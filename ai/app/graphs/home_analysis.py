"""홈 AI 운영 분석 (#298, 작업 OPERATIONS_ANALYSIS · scope HOME) 의 출력 검사. contracts/home-analysis/README.md.

지금은 LLM 출력 검사(draft_problems)만 있다. 그래프 · 프롬프트는 다음 단위에서 이 파일에 더한다.

출력 검사: Spring 에 저장하기 전에 본다. 문제 문장은 LLM 에 돌려줘 다시 쓰게 하는 데 쓴다.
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

from typing import Any

from app.graphs import sales_analysis
from app.graphs.sales_analysis import unknown_numbers
from app.models.home_analysis import HomeAnalysisDraft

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
