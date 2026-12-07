"""매출 AI 원인 분석 · 운영 제안 그래프 (#297, 작업 OPERATIONS_ANALYSIS · scope SALES). contracts/sales-analysis/README.md.

    START ─(이미 끝난 작업)──────────────────────────────→ END
      └→ load_context → generate ─(형식 오류)──────────────→ END  GENERATION_FAILED (저장 안 함)
                          ↑   └→ check ─(통과)────→ save → END  SAVED
                          └────────┤(문제 있음, 한도 남음: 문제를 알려 주고 다시)
                                   └(문제 있음, 한도 다 씀)──────→ END  VALIDATION_FAILED (저장 안 함)

- 숫자(매출 · 비용 · 증감률)는 Spring 이 계산해 맥락으로 준다. LLM 은 원인 설명(causes) · 운영 제안(actions) 글만 쓴다.
- 결과는 제안이 아니라 ai_job.result 에 저장한다 (analysis-result). 기준 시각 · 부족한 자료는 맥락 값, 기간은 작업 입력 값을 코드가 옮긴다.
- 분석은 새 제안을 만들지 않는다. 검토 대기 제안을 suggestionId 로 가리키기만 한다.
- 다시 쓰기 한도(MAX_REVISIONS)는 코드가 정한다. 한도를 다 써도 검사에 걸리면 아무것도 저장하지 않고 실패로 끝낸다
  (걸린 항목만 빼고 나머지를 저장하지 않는다).
- 글자 수 · 개수 한도를 넘거나 REVIEW 가 제안을 가리킨 출력은 형식 오류라 다시 쓰지 않고 GENERATION_FAILED 다 (다른 그래프와 같다).
- 맥락이 409 · 404 면 SpringRejected 가 그대로 올라가 작업 실행기가 SPRING_REJECTED 로 끝낸다 (LLM 을 부르지 않는다).
- 같은 jobId(thread)로 다시 실행해도, 이미 끝난 작업이면 아무것도 하지 않는다. 저장을 다시 보내도 Spring 이 처음 결과를 돌려준다.
- 부족한 자료(missing)가 있어도 LLM 을 부른다. 프롬프트가 그 사실을 밝히고 REVIEW 로 보완을 안내하게 한다.
- 체크포인트의 초안이 지금 모델로 읽히지 않으면(이전 버전이 저장한 초안. 예: #304 전이라 category 가 없음) 그 초안을 버리고 새로 쓴다.
  분류를 짐작해 채우지 않는다. 새로 쓰기는 다시 쓰기 횟수(revisions)에 넣지 않는다 (새 초안은 지금 모델로 읽히므로 한 번뿐이다).
- 맥락의 매출 · 비용 자료는 받은 그대로(JSON) 프롬프트에 넣는다. 원본 거래 · 개인정보는 Spring 이 맥락에 넣지 않는다.

출력 검사 (draft_problems): Spring 에 저장하기 전에 본다. 문제 문장은 LLM 에 돌려줘 다시 쓰게 하는 데 쓴다.
- 문장 속 숫자는 맥락에 있는 값만 쓴다. 값으로 비교한다 (부호 · 쉼표 · 소수 표기 차이는 같은 숫자로 본다: -25.0 = 25%)
- 날짜는 맥락에 있는 날짜만 쓴다: "2026-11-02" · "11월 2일" (월 · 일을 짝으로 본다) · "11월" · "2일" · "2026년".
  날짜의 연 · 월 · 일은 날짜 단위가 붙었을 때만 통한다. "N일" 은 날짜의 일이거나 일수 칸(days 등)의 값일 때만 통한다.
  한 달 치 맥락에는 1 ~ 30일이 다 있어서, 구분하지 않으면 지어낸 "15%" 가 15일 때문에 통과한다
- 반올림한 값("약 63%") · 단위를 바꾼 값("2만원" · "3천원" · "4배")은 맥락에 없는 숫자로 본다
- 검토 대기 제안의 제목 · 요약에 적힌 숫자 · 날짜는 적힌 그대로 인용할 수 있다 ("1만원 할인")
- 운영 제안의 분석 분류(category)는 type 에 맞아야 한다 (ACTION_CATEGORIES). REVIEW 와 원인 설명의 분류는 보지 않는다 (프롬프트 규칙)
- 증감 방향을 자료와 반대로 쓴 숫자를 잡는다 (#346: -25.0 인데 "25% 늘었습니다"). 확실할 때만 잡는다 (잘못 잡으면 분석 전체가 실패할 수 있다):
  증감 값(이름이 Change 로 끝나는 칸 아래의 amount · rate, 이름이 RatePoint 로 끝나는 칸) 중 부호가 하나로만 나오고 다른 칸 · 제안 글에는 없는 값
  바로 뒤에 반대쪽 낱말(늘었 · 증가했 · 올랐 / 줄었 · 감소했 · 떨어졌 …)이 붙었을 때. "5,000원(25.0%) 늘었습니다" 는 두 숫자 모두 본다
- 한계 (숫자가 맥락에 있는지와 위의 증감 방향만 본다. 그 밖의 뜻은 보지 않는다)
  - 맥락에 있는 숫자를 다른 항목에 붙인 문장 (매출 증감률을 이익 증감률로, 건수 3 을 "3%" 로)
  - 증감 방향 검사가 넘기는 문장: 같은 값이 다른 칸에도 있을 때, 낱말이 숫자에서 떨어져 있거나 앞에 있을 때("증가율 25%"),
    목록에 없는 낱말로 썼을 때("25% 많아요" · "25% 증가"), 숫자 앞에 뜻을 뒤집는 낱말이 있을 때("적자 폭이 …")
  - 기간 밖 날짜: 자료 기준 시각 · 비용 미확인 달(1일) · 제안 기준일도 맥락의 날짜라 통과한다
  - "11/2" · "2026.11.02" 같은 날짜 표기는 맞는 날짜여도 없는 숫자로 본다 (프롬프트가 표기를 정한다)
"""

import json
import logging
import re
from decimal import Decimal
from enum import StrEnum
from typing import Any, Protocol, TypedDict

from langchain_core.exceptions import ModelRefusalError, OutputParserException
from langchain_core.language_models import BaseChatModel
from langgraph.graph import END, START, StateGraph
from pydantic import ValidationError

from app.clients.spring import SpringClient, SpringRejected
from app.models.sales_analysis import SalesAnalysisContext, SalesAnalysisDraft, SalesAnalysisResult, SalesAnalysisWorkflow
from app.prompts import render

logger = logging.getLogger(__name__)

ENTRY_NODE = "load_context"                     # 처음 실행하는 노드 (작업 실행기가 첫 진행 보고에 쓴다)
GRAPH_VERSION = "sales-analysis/5"              # 2: 증감 방향 검사 (#346) / 3: "금액(비율) 늘었습니다" 꼴도 검사 (#366) / 4: 단계별 진단 / 5: 분석 분류 category (#304)
MAX_REVISIONS = 2                               # 검사에 걸렸을 때 다시 쓰게 하는 횟수 (쿠폰 제안과 같다)
NONE = "(없음)"
DAY_COUNT_NAMES = frozenset({"days", "receivedDays", "compareDays"})    # 맥락에서 일수를 담은 칸
# 부족한 자료 코드의 뜻 (계약 README). 비교 기간 코드는 앞에 COMPARE_ 가 붙는다
MISSING_LABELS = {
    "SALES_NOT_RECEIVED": "판매 자료를 받지 못한 날이 있음",
    "MATERIAL_COST_UNCONFIRMED": "원가를 알 수 없는 판매가 있음 (재료 원가 · 원가율 · 예상 이익을 모름)",
    "EXPENSE_UNCONFIRMED": "비용 입력을 확인하지 않은 분류가 있음 (입력된 비용만 반영됨)",
}
# 운영 제안 type 마다 정해진 분석 분류 (#304, 계약 README 분석 분류). REVIEW 는 확인할 자료에 따라 LLM 이 고른다
ACTION_CATEGORIES = {"PURCHASE": "PURCHASE_INVENTORY", "COUPON": "PROMOTION", "MENU": "SALES_TREND"}
SET_MENU_PATTERN = re.compile(r"세트|셋트|콤보|\b(?:set|combo|bundle)\b", re.IGNORECASE)

# ---------- 출력 검사 ----------

# 맥락의 날짜 · 시각 값 ("2026-11-02" · "2026-11-04T09:10:00+09:00")
DATE_VALUE = re.compile(r"(\d{4}-\d{2}-\d{2})(?:T.*)?")
# 글에 적힌 날짜 · 숫자 하나. 앞뒤에 숫자가 더 붙어 있으면 그 조각만 맞춰 보지 않는다 ("15,0000" 을 15,000 으로 읽지 않게)
TOKEN = re.compile(
    r"(?<!\d)(?:"
    r"(?P<iso>\d{4}-\d{2}-\d{2})"
    r"|(?P<month>\d{1,2})월[ \t]*(?P<day>\d{1,2})일"                      # 줄바꿈은 건너뛰지 않는다 (칸을 줄바꿈으로 잇는다)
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


def _leaves(value: Any, name: str | None = None):
    """dict · list 안쪽의 값들을 (그 값이 들어 있던 칸 이름, 값) 으로."""
    if isinstance(value, dict):
        for key, child in value.items():
            yield from _leaves(child, key)
    elif isinstance(value, list):
        for child in value:
            yield from _leaves(child, name)
    else:
        yield name, value


def allowed_keys(context: dict[str, Any]) -> set[tuple]:
    """문장에 쓸 수 있는 숫자 · 날짜의 키. context 는 맥락 응답 JSON 모양이다 (model_dump(mode="json")).

    sales 의 모든 값과 검토 대기 제안의 제목 · 요약 · 기준일을 본다.
    suggestionId 는 넣지 않는다 (번호가 금액 · 비율로 통과하지 않게).
    """
    allowed: set[tuple] = set()
    quoted = [(None, s.get(key)) for s in context["pendingSuggestions"] for key in ("title", "summary", "businessDate")]
    for name, leaf in [*_leaves(context["sales"]), *quoted]:
        if leaf is None or isinstance(leaf, bool):
            continue
        if isinstance(leaf, int | float):
            allowed.add(("number", abs(Decimal(str(leaf))), None))
            if name in DAY_COUNT_NAMES:         # 일수는 "2일" 로도 쓸 수 있다. 다른 숫자(주문 15건)는 "15일" 로 못 쓴다
                allowed.add(("number", leaf, "일"))
            continue
        # 날짜 · 시각 값은 날짜 부분만 본다 (시각의 시 · 분이 숫자로 통하지 않게). 그 밖의 글은 적힌 그대로
        date_value = DATE_VALUE.fullmatch(leaf)
        for _, key in _tokens(date_value[1] if date_value else leaf):
            allowed.add(key)
            allowed |= _date_parts(key)
    return allowed


def unknown_numbers(text: str, allowed: set[tuple]) -> list[str]:
    """글에 적힌 숫자 · 날짜 중 쓸 수 없는 것 (적힌 그대로, 적힌 순서). 빈 목록이면 통과."""
    return [written for written, key in _tokens(text) if key not in allowed]


# 숫자 바로 뒤에 붙은 "일어났다" 고 말하는 낱말만 그 숫자의 방향으로 본다: "25% 줄었습니다" · "5,000원이나 늘었고"
# - 사이에는 단위와 정도 표현만 둔다. 조사 · 쉼표 · 줄바꿈이 끼면 다른 항목 이야기일 수 있다 ("25%는 주문이 늘었는데도 …")
# - 금액과 비율을 괄호로 함께 쓴 꼴은 두 숫자 모두 본다: "5,000원(25.0%) 줄었습니다" (#366: 실제 모델이 증감을 거의 이 꼴로 쓴다).
#   괄호 안은 숫자 하나와 단위뿐이어야 한다 ("(주문 25건) 늘었습니다" 는 보지 않는다). 빈칸 · 탭은 되고 줄바꿈은 안 된다.
#   어느 한쪽에 부호(-)를 붙여 쓰면 두 숫자 모두 보지 않는다 ("-5,000원(25.0%)" · "5,000원(-25.0%)": 부호 표기 문제다).
#   "+" 는 부호 없는 숫자처럼 본다 ("+25% 늘었습니다" 는 부호와 낱말이 같은 방향이라 자료와 다르면 틀린 문장이다)
# - 과거형이 문장을 맺거나 잇는 꼴만 본다 (…습니다 · …어요 · …고 · …지만 · …다). 가정 · 조건 · 물음은 보지 않는다
#   ("늘었다면" · "올랐어야" · "늘었는지" · "늘었다고 보기 어렵습니다"), 꾸미는 꼴도 보지 않는다 ("증가한다면" · "증가한 것은 아닙니다")
# - 넣지 않는 낱말: "많다 · 적다" (어느 기간 기준인지에 따라 뒤집힌다: "지난주가 458,000원 많았어요"),
#   명사 · 목표 꼴 ("25% 증가가 필요합니다" · "12,500원 올라야")
_NUMBER = r"(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?"
_UNIT = r"(?:%p|%|원|건|개)?"
DIRECTION_AFTER = re.compile(
    # 괄호: 이 숫자 뒤에 "(숫자 단위)" 가 붙었거나, 이 숫자가 그 괄호 안의 숫자라 ")" 로 닫힌다 (close)
    _UNIT + r"(?:[ \t]*\([ \t]*" + _NUMBER + _UNIT + r"[ \t]*\)|(?P<close>[ \t]*\)))?"
    r"(?:이나|나|가량|정도|씩)?[ \t]*(?:"
    r"(?P<up>늘었|늘어났|증가했|증가하였|올랐|상승했)"
    r"|(?P<down>줄었|줄어들었|감소했|감소하였|떨어졌|내렸|하락했)"
    r")(?:습니다|어요|고|지만|으며|으나|는데|다(?=[\s.,!]|$))"
)
# 괄호 안 숫자의 앞쪽: "5,000원(" 처럼 부호 없는 숫자 바로 뒤에서 열린 괄호여야 한다.
# \Z: "$" 는 끝 줄바꿈 앞에서도 맞아 "5,000원(\n25.0%)" 처럼 칸을 넘어 짝지을 수 있다
PAIRED_BEFORE = re.compile(r"(?<![-−\d,.])" + _NUMBER + _UNIT + r"[ \t]*\([ \t]*\Z")
# 같은 문장의 숫자 앞에 이 낱말이 있으면 뜻이 뒤집힐 수 있어 보지 않는다: "적자가 비교 기간보다 29,050원 늘었습니다" · "감소 폭이 25% 늘었습니다"
REVERSING_BEFORE = re.compile(r"손실|적자|마이너스|감소|하락|증가|상승|폭")
SENTENCE_START = re.compile(r"[.!?]\s|\n")           # "25.0" 의 소수점은 문장 끝이 아니다


CHANGE_VALUE_NAMES = frozenset({"amount", "rate"})      # 증감 칸 안에서 증감 값을 담는 칸 (Spring SalesSummaryResponse.Change)


def _numbers(value: Any, name: str | None = None, in_change: bool = False):
    """dict · list 안쪽의 숫자를 (증감 값인지, 값) 으로. 글에 적힌 숫자도 센다 (증감 값이 아니다).

    증감 값은 둘뿐이다: 이름이 Change 로 끝나는 칸 아래의 amount · rate, 이름이 RatePoint 로 끝나는 칸 (reorderPoint 는 아니다).
    Change 아래에 다른 숫자(일수 등)가 생겨도 증감으로 보지 않는다. 계약 예시의 증감 칸 목록은 테스트가 지킨다.
    """
    if isinstance(value, dict):
        for key, child in value.items():
            yield from _numbers(child, key, in_change or key.endswith("Change"))
    elif isinstance(value, list):
        for child in value:
            yield from _numbers(child, name, in_change)
    elif isinstance(value, str):
        if not DATE_VALUE.fullmatch(value):         # 날짜의 연 · 월 · 일은 단위 없이 쓸 수 없는 숫자라 세지 않는다
            yield from ((False, key[1]) for _, key in _tokens(value) if key[0] == "number" and key[2] is None)
    elif isinstance(value, int | float) and not isinstance(value, bool):
        is_change = (in_change and name in CHANGE_VALUE_NAMES) or (name or "").endswith("RatePoint")
        yield is_change, Decimal(str(value))


def change_signs(context: dict[str, Any]) -> dict[Decimal, int]:
    """방향을 알 수 있는 증감 값(부호를 뗀 값) → 1 늘어남 · -1 줄어듦. context 는 allowed_keys 와 같은 모양이다.

    증감 칸에서 부호가 하나로만 나오고, 다른 칸 · 검토 대기 제안 글에는 없는 값만 넣는다.
    같은 숫자가 다른 뜻으로도 있으면 문장의 숫자가 어느 쪽인지 알 수 없다 (증감 -5000 과 취소 금액 5000).
    """
    seen: dict[Decimal, set[int]] = {}
    quoted = [s.get(key) for s in context["pendingSuggestions"] for key in ("title", "summary")]
    for is_change, number in _numbers([context["sales"], quoted]):
        sign = (number > 0) - (number < 0) if is_change else 0     # 0: 증감이 아닌 곳에 있는 값 · 증감 0
        seen.setdefault(abs(number), set()).add(sign)
    return {number: next(iter(signs)) for number, signs in seen.items() if signs in ({1}, {-1})}


def wrong_directions(text: str, signs: dict[Decimal, int]) -> list[str]:
    """증감 방향을 자료와 반대로 쓴 숫자 (적힌 그대로 + 자료의 방향, 적힌 순서). 빈 목록이면 통과.

    방향을 알 수 있는 값(signs) 바로 뒤에 반대쪽 낱말이 붙었을 때만 잡는다. 애매하면 넘긴다 (DIRECTION_AFTER · REVERSING_BEFORE).
    """
    wrong = []
    for match in TOKEN.finditer(text):
        if not match["number"] or match["unit"]:    # 날짜 · 단위(일 · 만 · 배 …)가 붙은 숫자는 증감 값이 아니다
            continue
        sign = signs.get(Decimal(match["number"].replace(",", "")))
        said = DIRECTION_AFTER.match(text, match.end())
        if sign is None or said is None or (said["up"] is not None) == (sign > 0):
            continue
        before = text[:match.start()]
        if said["close"] and not PAIRED_BEFORE.search(before):      # 괄호 안 숫자는 "5,000원(25.0%)" 꼴일 때만 본다
            continue
        sentence = before[max((end.end() for end in SENTENCE_START.finditer(before)), default=0):]
        if before.endswith(("-", "−")) or REVERSING_BEFORE.search(sentence):    # "-25% 증가했습니다" 는 부호 표기 문제다
            continue
        wrong.append(f"{match[0]}(자료에서는 {'늘어난' if sign > 0 else '줄어든'} 값)")
    return wrong


def draft_problems(draft: SalesAnalysisDraft, context: dict[str, Any]) -> list[str]:
    """이 출력을 저장하면 안 되는 이유들. 빈 목록이면 통과.

    suggestionId 가 목록에 없거나 유형이 다르면 Spring 이 400 으로 거절해 작업이 실패하므로 여기서 먼저 잡는다.
    """
    allowed = allowed_keys(context)
    signs = change_signs(context)
    pending = {s["suggestionId"]: s["suggestionType"] for s in context["pendingSuggestions"]}
    problems: list[str] = []
    workflow = context.get("workflow") or {}
    if context["sales"]["period"].get("receivedDays") == 0:
        if draft.causes:
            problems.append("판매 자료가 없으면 원인 설명을 비웁니다")
        if any(action.type != "REVIEW" for action in draft.actions):
            problems.append("판매 자료가 없으면 REVIEW 보완 안내만 작성합니다")
    if workflow.get("stage") == "DIAGNOSIS" and (len(draft.causes) > 3 or draft.actions):
        problems.append("원인 진단은 원인 세 개 이하와 빈 actions 만 작성합니다")
    if workflow.get("stage") == "ACTIONS":
        if draft.causes:
            problems.append("운영 제안 단계에는 causes 를 비웁니다")
        allowed_types = set(workflow.get("actionTypes", [])) | {"REVIEW"}
        if any(action.type not in allowed_types for action in draft.actions):
            problems.append("선택한 주제의 운영 제안만 작성합니다")

    # 칸은 줄바꿈으로 잇는다 (앞 칸 끝의 숫자에 뒤 칸 첫 낱말이 붙어 증감 방향으로 읽히지 않게)
    texts = [(f"원인 {i}", f"{cause.observed}\n{cause.basis}") for i, cause in enumerate(draft.causes, 1)]
    texts += [(f"운영 제안 {i}", f"{action.title}\n{action.reason}") for i, action in enumerate(draft.actions, 1)]
    for label, text in texts:
        unknown = unknown_numbers(text, allowed)
        if unknown:
            problems.append(f"{label}: 받은 자료에 없는 숫자 {', '.join(unknown)}")
        wrong = wrong_directions(text, signs)
        if wrong:
            problems.append(f"{label}: 증감 방향이 자료와 반대인 숫자 {', '.join(wrong)}")

    for i, action in enumerate(draft.actions, 1):
        referenced = next((item for item in context["pendingSuggestions"] if item["suggestionId"] == action.suggestion_id), {})
        if action.type in {"MENU", "COUPON"} and SET_MENU_PATTERN.search("\n".join(
            str(value or "") for value in (action.title, action.reason, referenced.get("title"), referenced.get("summary"))
        )):
            problems.append(f"운영 제안 {i}: 세트·콤보 메뉴는 제외하고 기존 개별 메뉴의 쿠폰만 검토합니다")
        expected = ACTION_CATEGORIES.get(action.type)
        if expected and action.category != expected:
            problems.append(f"운영 제안 {i}: type {action.type} 의 category 는 {expected} 여야 함 (지금 {action.category})")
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


# ---------- 프롬프트 · LLM ----------


class AnalysisGenerationError(Exception):
    """LLM 이 형식에 맞는 결과를 돌려주지 않았다 (모델 검사 실패 · 응답 없음 · 거절)."""


class AnalysisWriter(Protocol):
    """원인 설명 · 운영 제안을 쓰는 쪽. 실제로는 LLM, 테스트에서는 정해진 결과를 돌려주는 가짜.

    previous · problems: 앞에서 쓴 결과와 검사에서 나온 문제. 있으면 그 문제를 고쳐 다시 쓰게 한다.
    """

    def write(
        self,
        context: SalesAnalysisContext,
        previous: SalesAnalysisDraft | None = None,
        problems: list[str] | None = None,
    ) -> SalesAnalysisDraft: ...


def _missing_line(code: str) -> str:
    compare = code.startswith("COMPARE_")
    label = MISSING_LABELS.get(code.removeprefix("COMPARE_"))
    if label is None:                           # 모르는 코드는 뜻을 짐작하지 않고 코드만 보여 준다
        return f"- {code}"
    return f"- {code}: {'비교' if compare else '분석'} 기간에 {label}"


def build_prompt(
    context: SalesAnalysisContext,
    previous: SalesAnalysisDraft | None = None,
    problems: list[str] | None = None,
) -> str:
    """LLM 에 보낼 글. 매출 · 비용 자료는 받은 숫자 그대로 묶음마다 한 줄씩 넣는다 (null 은 모르는 값)."""
    # 기준 시각은 넣지 않는다 (글에 쓸 일이 없고, 시 · 분을 쓰면 검사에 걸린다). 부족한 자료는 뜻을 붙여 따로 넣는다
    figures = context.sales.model_dump(mode="json", exclude={"data_as_of", "missing"})
    # 제목 · 요약의 줄바꿈은 빈칸으로 바꾼다 (제안 하나가 여러 줄로 보이지 않게)
    suggestions = "\n".join(
        f"{s.suggestion_id} | {s.suggestion_type} | {' '.join(s.title.split())} | "
        f"{' '.join((s.summary or '').split())} | {s.business_date or ''}"
        for s in context.pending_suggestions
    )
    feedback = ""
    if previous is not None and problems:
        feedback = render(
            "sales-analysis-feedback",
            previous=previous.model_dump_json(),
            problems="\n".join(f"- {problem}" for problem in problems),
        )
    workflow = context.workflow
    if workflow and workflow.stage == "DIAGNOSIS":
        task_rules = render("sales-diagnosis")
    elif workflow and workflow.stage == "ACTIONS":
        task_rules = render("sales-actions", action_types=", ".join(workflow.action_types),
                            diagnosis="\n".join(f"- {cause.get('observed', '')} ({cause.get('basis', '')})"
                                                 for cause in workflow.diagnosis_causes) or NONE)
    else:
        task_rules = render("sales-analysis-task")
    return render(
        "sales-analysis",
        task_rules=task_rules,
        feedback=feedback,
        figures="\n".join(f"{key}: {json.dumps(value, ensure_ascii=False)}" for key, value in figures.items()),
        missing="\n".join(_missing_line(code) for code in context.sales.missing) or NONE,
        suggestions=suggestions or NONE,
    )


class LlmAnalysisWriter:
    """LLM 구조화 출력으로 SalesAnalysisDraft 를 받는다. 테스트에서는 쓰지 않는다 (실제 모델 = 과금).

    메뉴 개선 LlmImproveWriter 와 같은 방식: 형식 오류 · 모델 거절만 AnalysisGenerationError 로 바꾸고,
    네트워크 · API 오류는 그대로 올려서 작업 실행기가 재시도한다. format_errors 는 회사 SDK 별 형식 실패 오류다.
    """

    def __init__(self, chat_model: BaseChatModel, format_errors: tuple[type[Exception], ...] = ()):
        self._structured = chat_model.with_structured_output(SalesAnalysisDraft, method="json_schema")
        # ValueError: 구조화 출력 파서가 결과를 못 찾을 때 (ValidationError · OutputParserException 도 ValueError 다)
        self._format_errors = (ValueError, OutputParserException, ModelRefusalError, *format_errors)

    def write(self, context, previous=None, problems=None) -> SalesAnalysisDraft:
        prompt = build_prompt(context, previous, problems)    # 프롬프트 파일 오류가 형식 오류로 숨지 않게 try 밖에서 만든다
        try:
            draft = self._structured.invoke(prompt)
        except self._format_errors as exc:
            raise AnalysisGenerationError("모델 출력이 매출 분석 형식에 맞지 않습니다") from exc
        if draft is None:
            raise AnalysisGenerationError("모델이 매출 분석 결과를 돌려주지 않았습니다")
        return draft


# ---------- 그래프 ----------


class AnalysisOutcome(StrEnum):
    SAVED = "SAVED"                             # 결과를 ai_job.result 에 저장
    GENERATION_FAILED = "GENERATION_FAILED"     # LLM 이 형식에 맞는 결과를 주지 못함 → 저장 안 함
    VALIDATION_FAILED = "VALIDATION_FAILED"     # 한도까지 다시 써도 맥락에 없는 숫자 · 제안 번호가 남음 → 저장 안 함


class AnalysisState(TypedDict, total=False):
    """그래프가 단계마다 주고받는 값. 체크포인트(DB)에 저장되므로 Pydantic 객체 대신 JSON 으로 바꾼 dict 를 담는다."""

    # 시작할 때 넣는 값 (기간은 작업 입력 그대로: Spring 이 결과의 기간과 대조한다)
    job_id: int
    period: dict[str, str]                      # { "from", "to" }
    compare_period: dict[str, str] | None       # 비교 기간이 없으면 None
    workflow_request: dict[str, Any]            # 접수한 단계·주제·진단 (구버전 Spring 응답으로 통합 생성하지 않음)
    # 단계를 지나며 채워지는 값
    context: dict[str, Any]
    draft: dict[str, Any] | None                # None: 이전 버전 초안을 버림 → 새로 쓴다
    problems: list[str]                         # 마지막 검사에서 나온 문제. 빈 목록이면 통과
    revisions: int
    outcome: str


def build_sales_analysis_graph(spring: SpringClient, writer: AnalysisWriter, checkpointer=None):
    """그래프를 조립한다. spring · writer 를 밖에서 넣어 주므로 테스트에서 가짜로 바꿀 수 있다."""

    def load_context(state: AnalysisState) -> dict:
        context = spring.get_sales_analysis_context(state["job_id"])
        expected = state.get("workflow_request")
        workflow = context.workflow or SalesAnalysisWorkflow()
        if expected and (workflow.stage != expected["stage"]
                         or sorted(workflow.action_types) != sorted(expected["actionTypes"])
                         or workflow.diagnosis_job_id != expected["diagnosisJobId"]):
            # 롤백된 Spring이 workflow를 생략해도 COMBINED로 유료 생성하지 않는다.
            raise SpringRejected("매출 분석 맥락의 단계 계약이 접수한 작업과 다릅니다")
        return {"context": context.model_dump(mode="json"), "revisions": 0}

    def stored_draft(state: AnalysisState) -> SalesAnalysisDraft | None:
        """체크포인트의 초안. 지금 모델로 읽히지 않으면 None (배포 전 버전이 저장한 초안을 재개한 경우)."""
        if state.get("draft") is None:
            return None
        try:
            return SalesAnalysisDraft.model_validate(state["draft"])
        except ValidationError:
            logger.warning("작업 %s: 이전 버전 초안이라 새로 씁니다", state["job_id"])
            return None

    def generate(state: AnalysisState) -> dict:
        problems = state.get("problems")        # 있으면 다시 쓰는 차례다
        previous = stored_draft(state) if problems else None
        if previous is None:                    # 처음 쓰거나, 고칠 초안이 이전 버전이라 새로 쓴다
            problems = None
        try:
            draft = writer.write(SalesAnalysisContext.model_validate(state["context"]), previous, problems or None)
        except AnalysisGenerationError:
            return {"outcome": AnalysisOutcome.GENERATION_FAILED.value}
        return {"draft": draft.model_dump(mode="json"), "revisions": state["revisions"] + (1 if problems else 0)}

    def check(state: AnalysisState) -> dict:
        draft = stored_draft(state)
        if draft is None:
            return {"draft": None, "problems": []}
        problems = draft_problems(draft, state["context"])
        if problems and state["revisions"] >= MAX_REVISIONS:
            return {"problems": problems, "outcome": AnalysisOutcome.VALIDATION_FAILED.value}
        return {"problems": problems}

    def save(state: AnalysisState) -> dict:
        draft = stored_draft(state)
        if draft is None:                       # 검사를 마친 초안이 이전 버전이면 저장하지 않고 새로 쓴다
            return {"draft": None, "problems": []}
        sales = state["context"]["sales"]
        result = SalesAnalysisResult.model_validate({
            **draft.model_dump(mode="json"),
            "dataAsOf": sales["dataAsOf"],
            "period": state["period"],
            "comparePeriod": state.get("compare_period"),
            "missing": sales["missing"],
        })
        spring.save_analysis_result(state["job_id"], result)
        return {"outcome": AnalysisOutcome.SAVED.value}

    # ---------- 갈림길 (다음에 갈 노드 이름을 돌려준다) ----------

    def skip_if_done(state: AnalysisState) -> str:
        return END if state.get("outcome") else ENTRY_NODE

    def after_generate(state: AnalysisState) -> str:
        return END if state.get("outcome") else "check"

    def after_check(state: AnalysisState) -> str:
        if state.get("outcome"):                # 한도를 다 쓰고도 문제가 남음
            return END
        if state.get("draft") is None:          # 이전 버전 초안을 버림
            return "generate"
        return "generate" if state["problems"] else "save"

    def after_save(state: AnalysisState) -> str:
        return END if state.get("outcome") else "generate"

    builder = StateGraph(AnalysisState)
    builder.add_node(ENTRY_NODE, load_context)
    builder.add_node("generate", generate)
    builder.add_node("check", check)
    builder.add_node("save", save)

    builder.add_conditional_edges(START, skip_if_done, [ENTRY_NODE, END])
    builder.add_edge(ENTRY_NODE, "generate")
    builder.add_conditional_edges("generate", after_generate, ["check", END])
    builder.add_conditional_edges("check", after_check, ["generate", "save", END])
    builder.add_conditional_edges("save", after_save, ["generate", END])

    return builder.compile(checkpointer=checkpointer)
