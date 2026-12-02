"""매출 AI 원인 분석 · 운영 제안 (#297, 작업 OPERATIONS_ANALYSIS · scope SALES). contracts/sales-analysis/README.md.

지금은 LLM 출력 검사만 있다 (그래프는 이 파일에 이어서 붙인다).

출력 검사 (draft_problems): Spring 에 저장하기 전에 본다. 문제 문장은 LLM 에 돌려줘 다시 쓰게 하는 데 쓴다.
- 문장 속 숫자는 맥락에 있는 값만 쓴다. 값으로 비교한다 (부호 · 쉼표 · 소수 표기 차이는 같은 숫자로 본다: -25.0 = 25%)
- 날짜는 맥락에 있는 날짜만 쓴다: "2026-11-02" · "11월 2일" (월 · 일을 짝으로 본다) · "11월" · "2일" · "2026년".
  날짜의 연 · 월 · 일은 날짜 단위가 붙었을 때만 통한다.
  한 달 치 맥락에는 1 ~ 30일이 다 있어서, 구분하지 않으면 지어낸 "15%" 가 15일 때문에 통과한다
- 반올림한 값("약 63%") · 단위를 바꾼 값("2만원" · "3천원" · "4배")은 맥락에 없는 숫자로 본다
- 검토 대기 제안의 제목 · 요약에 적힌 숫자 · 날짜는 적힌 그대로 인용할 수 있다 ("1만원 할인")
- 한계 (숫자가 맥락에 있는지만 본다. 뜻은 보지 않는다)
  - 맥락에 있는 숫자를 다른 항목에 붙인 문장 (매출 증감률을 이익 증감률로, 건수 3 을 "3%" 로)
  - 증감 방향을 반대로 쓴 문장 (-25.0 인데 "25% 늘었습니다")
  - 기간 밖 날짜: 자료 기준 시각 · 비용 미확인 달(1일) · 제안 기준일도 맥락의 날짜라 통과한다
  - "11/2" · "2026.11.02" 같은 날짜 표기는 맞는 날짜여도 없는 숫자로 본다 (프롬프트가 표기를 정한다)
"""

import re
from decimal import Decimal
from typing import Any

from app.models.sales_analysis import SalesAnalysisDraft

# 맥락의 날짜 · 시각 값 ("2026-11-02" · "2026-11-04T09:10:00+09:00")
DATE_VALUE = re.compile(r"(\d{4}-\d{2}-\d{2})(?:T.*)?")
# 글에 적힌 날짜 · 숫자 하나. 앞뒤에 숫자가 더 붙어 있으면 그 조각만 맞춰 보지 않는다 ("15,0000" 을 15,000 으로 읽지 않게)
TOKEN = re.compile(
    r"(?<!\d)(?:"
    r"(?P<iso>\d{4}-\d{2}-\d{2})"
    r"|(?P<month>\d{1,2})월\s*(?P<day>\d{1,2})일"
    r"|(?P<number>(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?)(?P<unit>[년월일만천억배])?"    # 쉼표는 천 단위 자리에만
    r")(?!\d)"
)


def _tokens(text: str):
    """글에 적힌 날짜 · 숫자를 (적힌 그대로, 비교할 키) 로 하나씩. 키가 같으면 같은 값이다."""
    for match in TOKEN.finditer(text):
        if match["iso"]:
            yield match[0], ("date", match["iso"])
        elif match["month"]:
            yield match[0], ("month-day", int(match["month"]), int(match["day"]))
        else:
            # 단위(년 · 월 · 일 · 만 · 천 · 억 · 배)가 붙은 숫자는 단위까지 같아야 같은 값이다
            yield match[0], ("number", Decimal(match["number"].replace(",", "")), match["unit"])


def _date_parts(key: tuple) -> set[tuple]:
    """날짜 키를 따로 적었을 때의 키들. 2026-11-02 → 11월 2일 · 2026년 · 11월 · 2일"""
    if key[0] == "date":
        year, month, day = (int(part) for part in key[1].split("-"))
        return {("month-day", month, day), ("number", year, "년"), ("number", month, "월"), ("number", day, "일")}
    if key[0] == "month-day":
        return {("number", key[1], "월"), ("number", key[2], "일")}
    return set()


def _leaves(value: Any):
    """dict · list 안쪽의 값들 (키는 보지 않는다)."""
    if isinstance(value, dict):
        for child in value.values():
            yield from _leaves(child)
    elif isinstance(value, list):
        for child in value:
            yield from _leaves(child)
    else:
        yield value


def allowed_keys(context: dict[str, Any]) -> set[tuple]:
    """문장에 쓸 수 있는 숫자 · 날짜의 키. context 는 맥락 응답 JSON 모양이다 (model_dump(mode="json")).

    sales 의 모든 값과 검토 대기 제안의 제목 · 요약 · 기준일을 본다.
    suggestionId 는 넣지 않는다 (번호가 금액 · 비율로 통과하지 않게).
    """
    allowed: set[tuple] = set()
    quoted = [s.get(key) for s in context["pendingSuggestions"] for key in ("title", "summary", "businessDate")]
    for leaf in [*_leaves(context["sales"]), *quoted]:
        if leaf is None or isinstance(leaf, bool):
            continue
        if isinstance(leaf, int | float):
            allowed.add(("number", abs(Decimal(str(leaf))), None))
            continue
        # 날짜 · 시각 값은 날짜 부분만 본다 (시각의 시 · 분이 숫자로 통하지 않게). 그 밖의 글은 적힌 그대로
        date_value = DATE_VALUE.fullmatch(leaf)
        for _, key in _tokens(date_value[1] if date_value else leaf):
            allowed.add(key)
            allowed |= _date_parts(key)
    return allowed


def unknown_numbers(text: str, allowed: set[tuple]) -> list[str]:
    """글에 적힌 숫자 · 날짜 중 쓸 수 없는 것 (적힌 그대로, 적힌 순서). 빈 목록이면 통과."""
    unknown: list[str] = []
    for written, key in _tokens(text):
        if key in allowed:
            continue
        if key[0] == "number" and key[2] == "일" and ("number", key[1], None) in allowed:
            continue                            # 날짜가 아니라 일수 ("2일 동안")
        unknown.append(written)
    return unknown


def draft_problems(draft: SalesAnalysisDraft, context: dict[str, Any]) -> list[str]:
    """이 출력을 저장하면 안 되는 이유들. 빈 목록이면 통과.

    suggestionId 가 목록에 없거나 유형이 다르면 Spring 이 400 으로 거절해 작업이 실패하므로 여기서 먼저 잡는다.
    """
    allowed = allowed_keys(context)
    pending = {s["suggestionId"]: s["suggestionType"] for s in context["pendingSuggestions"]}
    problems: list[str] = []

    texts = [(f"원인 {i}", f"{cause.observed} {cause.basis}") for i, cause in enumerate(draft.causes, 1)]
    texts += [(f"운영 제안 {i}", f"{action.title} {action.reason}") for i, action in enumerate(draft.actions, 1)]
    for label, text in texts:
        unknown = unknown_numbers(text, allowed)
        if unknown:
            problems.append(f"{label}: 받은 자료에 없는 숫자 {', '.join(unknown)}")

    for i, action in enumerate(draft.actions, 1):
        if action.suggestion_id is None:
            continue
        if action.suggestion_id not in pending:
            problems.append(f"운영 제안 {i}: 검토 대기 제안 목록에 없는 suggestionId {action.suggestion_id}")
        elif pending[action.suggestion_id] != action.type:
            problems.append(
                f"운영 제안 {i}: suggestionId {action.suggestion_id} 는 {pending[action.suggestion_id]} 제안이라 "
                f"type {action.type} 과 맞지 않음"
            )
    return problems
