"""레시피 초안 그래프 (#36) + 신메뉴 추천 모드 (#42) + 옵션 메뉴 모드 (#220). docs/rules/ai.md 메뉴 · 레시피.

    START ─(이미 끝난 작업)─────────────────────────────────────────────→ END
      └→ load_context ─(신메뉴)→ pick_keywords ─(매장 품목 부족)─────────→ END  INSUFFICIENT_DATA
           │                          │ ─(고른 재료가 사용 중 품목에 없음)───→ END  SELECTED_ITEM_UNAVAILABLE
           │                          │ ─(사장님 조건이 카페 메뉴와 관계없음)→ END  FOCUS_OFF_TOPIC
           │                          │ ─(사장님 조건이 있는데 모델이 판단 거절)→ END  FOCUS_OFF_TOPIC
           │                          │ ─(사장님 조건의 재료를 알 수 없음)───→ END  FOCUS_UNKNOWN_ITEM
           │                          │ ─(사장님 조건이 있는데 판단 형식 오류)→ END  GENERATION_FAILED
           │                          └→ fetch_trends ┐
           └→ generate_draft ←────────────────────────┘
                   │ ─(옵션: 맥락에 기본 메뉴 없음)─────────────────────→ END  BASE_MENU_NOT_FOUND
                   │ ─(신메뉴: 사장님 조건이 있는데 모델이 첫 초안 거절)→ END  FOCUS_OFF_TOPIC
                   │ ─(신메뉴: 고른 재료로 한 메뉴를 만들 수 없다고 답함)→ END  SELECTED_ITEMS_MISMATCH
                   │ ─(초안 형식 오류)─────────────────────────────────→ END  GENERATION_FAILED
                   └→ validate ─(통과)───────────────────→ save → END  SAVED
                                 ↑   ├─(실패, 수정 2회 미만)→ revise ┐
                                 └───┼───────────────────────────────┘ (revise 도 형식 오류면 END)
                                     └─(실패, 수정 2회 다 씀)→ give_up → END  VALIDATION_FAILED

- 숫자(단위 환산 · 원가)는 Spring 검증 API 가 계산한다. LLM 은 재료와 사용량 초안만 만든다.
- 수정 반복 한도는 코드(MAX_REVISIONS)가 정한다. LLM 이 반복을 정하지 않는다.
- 검증을 통과한 초안만 제안으로 저장한다.
- 같은 jobId(thread)로 다시 실행해도, 이미 끝난 작업이면 아무것도 하지 않는다 (중복 저장 방지).
- 신메뉴 모드 = 시작 값에 menu_name 이 없을 때. LLM 이 메뉴 이름까지 정하고, 수정 때 이름을 바꿀 수 있다
  (기존 메뉴와 이름이 겹치면 바꿔야 하므로). Spring 검증 뒤 이름 중복 · 새 재료 개수 · 매장 재료 사용을 Python 이 더 본다.
  계절 판단 기준 날짜는 load_context 에서 한 번 정해 수정 단계도 같은 날짜를 쓴다.
  신메뉴는 추천 전에 LLM 이 검색어를 고르고(pick_keywords) 코드가 정리한 뒤 트렌드를 조회한다 (#182).
  검색어를 고를 때 LLM 이 사장님 조건도 판단한다. 쓸 수 없는 조건이면 메뉴를 만들지 않고 끝낸다 (focus_outcome).
  검색어 형식 오류 · 트렌드 호출 실패면 검색어 · 트렌드 없이 추천을 계속한다 (사장님 조건이 있는데 판단이 형식 오류면 끝낸다). 두 단계는 체크포인트에 남아 재시도 때 다시 부르지 않는다.
  초안 · 수정 프롬프트에 트렌드 표를 넣는다. 트렌드 자료가 없는데 추천 이유에 트렌드를 쓰면 수정을 요청한다 (TREND_WITHOUT_DATA).
  신메뉴 후보는 분류 · 추천 이유까지 낸다 (NewMenuDraft). 분류는 코드가 정리하고, 검증에는 레시피 초안 칸(이름 · 재료 · 설명)만 보낸다.
  근거의 숫자(판매 분석 · 트렌드 · 검증 결과)는 Spring 이 준 값을 그대로 옮긴다. LLM 이 만들지 않는다.
- 옵션 모드 = 시작 값에 base_menu_name 이 있을 때 (옵션 메뉴의 레시피 초안). 초안은 기본 레시피 대비 증감량이다 (OptionDraft,
  음수 허용 · 0 금지). 맥락의 기본 메뉴 레시피를 보고 만들고, Spring 검증 뒤 빼는 줄이 기본 레시피 품목인지 Python 이 더 본다.
"""

import logging
from dataclasses import dataclass
from datetime import UTC, date, datetime, timedelta, timezone
from decimal import Decimal
from enum import StrEnum
from typing import Any, Protocol, TypedDict

from langchain_core.exceptions import ModelRefusalError
from langchain_core.language_models import BaseChatModel
from langchain_core.runnables import RunnableConfig
from langgraph.graph import END, START, StateGraph

from app.clients.spring import SpringClient
from app.models.new_menu import (
    FocusCheck,
    MenuSuggestContext,
    NewMenuDraft,
    SalesSummary,
    SuggestItem,
    SuggestMenu,
    TrendKeywords,
)
from app.models.recipe import (
    BaseMenu,
    OptionDraft,
    RecipeContext,
    RecipeDraft,
    RecipeGenerationContext,
    RecipeReason,
    RecipeValidation,
)
from app.models.suggestion import SuggestionSave
from app.prompts import render
from app.structured_output import StructuredOutput
from app.tracing import TRACE_ID_KEY

logger = logging.getLogger(__name__)

MAX_REVISIONS = 2
MIN_ITEMS = 3                                   # 신메뉴: 매장 품목이 이보다 적으면 추천하지 않고 품목 등록을 안내한다
MAX_NEW_ITEMS = 2                               # 신메뉴: 매장에 없는 새 재료는 2개까지 (UF-16 기존 재료 우선)
MAX_KEYWORDS = 5                                # 신메뉴: 트렌드 검색어는 5개까지 (Spring trends API 가 6개 이상 · 중복을 400 으로 거절)
KEYWORD_MAX_LENGTH = 20                         # 신메뉴: 검색어 하나의 길이. API 제한(100자)보다 짧게 둔다 (긴 검색어는 데이터가 비기 쉽다, #180)
PHONE_DIGITS = 7                                # 신메뉴: 숫자가 이만큼 든 검색어는 전화번호 같은 개인정보로 보고 네이버로 보내지 않는다
REASON_MAX_LENGTH = 500                         # 신메뉴: 추천 이유가 이보다 길면 자른다 (길다고 작업을 실패시키지 않는다)
KST = timezone(timedelta(hours=9))              # 신메뉴 기준 날짜용. 한국은 서머타임이 없어 고정 +9 로 충분하다
ENTRY_NODE = "load_context"                     # 처음 실행하는 노드 (작업 실행기가 첫 진행 보고에 쓴다)
GRAPH_VERSION = "recipe-draft/21"             # 2: 초안 사용량 칸 qty → quantity (#35 계약) / 3: jobId 숫자 (Spring ai_job_id) / 4: 신메뉴 모드 / 5: 매장 재료 필수 · 기준 날짜 고정 / 6: 신메뉴 전용 맥락 / 7: 신메뉴 분류 · 추천 이유 · 검색어, 판매 분석 프롬프트 / 8: 신메뉴 트렌드 조회 · 근거 칸 (기준 날짜 · focus 는 근거로 이동) / 9: 신메뉴 검색어 · 트렌드를 추천 전에 조회 (#182) / 10: 옵션 메뉴 모드 (#220) / 11: 신메뉴 재고 근거 (#365) / 12: 신메뉴 사장님 조건 판단 / 13: 신메뉴 방향 · 메뉴 종류 · 고른 재료 · 키워드 (#481, 흐름 · 근거 · 프롬프트 · 검사) / 14: 사장님 조건 거부 강화 (지시 바꾸기 · 섞인 요청 거부, 판단 형식 오류면 끝냄) / 15: 신메뉴 계절은 우선하지 않고 함께 고려 / 16: 조건 판단 거절은 FOCUS_OFF_TOPIC, 조건 판단 문구 범위 조정 / 17: 신메뉴 프롬프트 사장님 요청 중심 재구성 (방향별 규칙 · 조건 글 감싸기 · 초안 거절) / 18: 검색어 선정에 고른 키워드 전달 (비슷한 범위 · 한 자리 비우기) / 19: 추천 이유에 추천 과정을 쓰지 않음, 고른 키워드와 같은 계열 검색어 (실제 Claude 확인 반영) / 20: 알 수 없는 단어는 사장님 조건에 적힌 것만 센다 / 21: 고른 재료로 한 메뉴를 만들 수 없으면 억지 조합 대신 끝냄


class RecipeOutcome(StrEnum):
    SAVED = "SAVED"                             # 검증 통과 → 제안 저장
    VALIDATION_FAILED = "VALIDATION_FAILED"     # 수정 한도까지 고쳐도 검증 실패 → 저장 안 함
    GENERATION_FAILED = "GENERATION_FAILED"     # LLM 이 형식에 맞는 초안을 주지 못함 → 저장 안 함
    INSUFFICIENT_DATA = "INSUFFICIENT_DATA"     # 신메뉴: 매장 품목이 MIN_ITEMS 보다 적음 → LLM 을 부르지 않고 저장 안 함
    FOCUS_OFF_TOPIC = "FOCUS_OFF_TOPIC"         # 신메뉴: 사장님 조건이 카페 메뉴와 관계없음 → 초안을 만들지 않고 저장 안 함
    FOCUS_UNKNOWN_ITEM = "FOCUS_UNKNOWN_ITEM"   # 신메뉴: 사장님 조건의 핵심 재료를 알 수 없음 → 초안을 만들지 않고 저장 안 함
    # 신메뉴: 고른 재료가 맥락(사용 중 품목)에 없음 (시작 뒤 사용 중지 등) → LLM 을 부르지 않고 저장 안 함.
    # 그대로 만들면 Spring 저장 전 확인이 고른 재료 미사용으로 거절한다 (PR #484 리뷰)
    SELECTED_ITEM_UNAVAILABLE = "SELECTED_ITEM_UNAVAILABLE"
    # 신메뉴: 고른 재료를 모두 넣고 메뉴 종류에 맞는 실제 메뉴를 만들 수 없다고 모델이 답함 (예: 음료에 식빵) → 저장 안 함
    SELECTED_ITEMS_MISMATCH = "SELECTED_ITEMS_MISMATCH"
    BASE_MENU_NOT_FOUND = "BASE_MENU_NOT_FOUND" # 옵션: 맥락에 기본 메뉴가 없음 → LLM 을 부르지 않고 저장 안 함


class RecipeState(TypedDict, total=False):
    """그래프가 단계마다 주고받는 값.

    체크포인트(DB)에 그대로 저장되므로 Pydantic 객체 대신 JSON 으로 바꾼 dict 를 담는다.
    노드 안에서 Model.model_validate(dict) 로 다시 객체로 만든다.
    """

    # 시작할 때 넣는 값
    job_id: int
    workflow_key: str
    menu_name: str                              # 없으면 신메뉴 추천 모드
    focus: str                                  # 신메뉴: 사장님이 적은 하고 싶은 말 (없어도 된다)
    # 신메뉴: 화면에서 고른 조건 (#481). 모두 없으면(None) 이전 방식이다. 이전 체크포인트에는 칸이 없다
    direction: str | None                       # STOCK(남은 재료 먼저 쓰기) · TREND(요즘 뜨는 메뉴)
    menu_group: str | None                      # DRINK · FOOD
    item_ids: list[int] | None                  # STOCK 에서 고른 재료 번호 (Spring 이 시작할 때 확인했다)
    keyword: str | None                         # TREND 에서 고른 트렌드 키워드
    base_menu_name: str | None                  # 있으면 옵션 메뉴 모드 (옵션이 붙는 기본 메뉴 이름)
    # 단계를 지나며 채워지는 값
    context: dict[str, Any]
    base_date: str                              # 신메뉴: 계절 판단 기준 날짜 (한국, ISO). 작업 시작 때 한 번 정한다
    draft: dict[str, Any]
    validation: dict[str, Any]
    keywords: list[str]                         # 신메뉴: 트렌드를 조회한 검색어. 조회하지 않았거나 호출이 실패했으면 빈 목록
    trends: dict[str, Any] | None               # 신메뉴: 트렌드 응답 그대로. 조회하지 않았거나 못 받았으면 None
    revisions: int
    outcome: str
    suggestion_id: int


class DraftGenerationError(Exception):
    """LLM 이 형식에 맞는 초안을 돌려주지 않았다 (수량 0, 재료 없음, 응답 없음 등)."""


class ModelRefusedError(DraftGenerationError):
    """LLM 이 답을 거절했다. 같은 글로 다시 해도 같으므로 신메뉴는 사장님 조건이 있으면 조건을 고치게 안내한다 (FOCUS_OFF_TOPIC)."""


class DraftWriter(Protocol):
    """초안을 쓰는 쪽. 실제로는 Claude, 테스트에서는 정해진 초안을 돌려주는 가짜.

    menu_name 이 None 이면 신메뉴를 추천한다 (이름도 LLM 이 정한다).
    이때 context 는 MenuSuggestContext 로 받고, NewMenuDraft(분류 · 추천 이유 포함)를 돌려줘야 한다.
    pick_keywords 는 신메뉴 추천 전에 트렌드 검색어를 고르고 사장님 조건을 판단한다. 형식 오류면 DraftGenerationError.
    option 이 True 면 옵션 메뉴의 증감량 초안(OptionDraft)을 돌려줘야 한다. 이때 context.base_menu 가 있다.
    """

    def pick_keywords(
        self, context: MenuSuggestContext, focus: str | None, today: date, menu_group: str | None = None,
        keyword: str | None = None,
    ) -> TrendKeywords: ...

    def write(
        self,
        menu_name: str | None,
        context: RecipeContext,
        previous: RecipeDraft | None = None,
        validation: RecipeValidation | None = None,
        focus: str | None = None,
        today: date | None = None,
        trends: dict[str, Any] | None = None,
        option: bool = False,
        choice: "NewMenuChoice | None" = None,
    ) -> RecipeDraft: ...


# 신메뉴 모드에서 Python 이 붙이는 초안 전체 문제 코드 (Spring 코드가 아니다)
MENU_NAME_TAKEN = "MENU_NAME_TAKEN"
TOO_MANY_NEW_ITEMS = "TOO_MANY_NEW_ITEMS"
NO_STORE_ITEM = "NO_STORE_ITEM"
TREND_WITHOUT_DATA = "TREND_WITHOUT_DATA"
SELECTED_ITEM_UNUSED = "SELECTED_ITEM_UNUSED"   # 사장님이 고른 재료를 레시피에 넣지 않음 (#481)
MENU_GROUP_MISMATCH = "MENU_GROUP_MISMATCH"     # 고른 메뉴 종류와 다른 종류의 분류를 고름 (#481)
# 옵션 모드에서 Python 이 붙이는 줄 문제 코드: 빼는 줄(음수)이 기본 레시피에 없는 품목
NOT_IN_BASE_RECIPE = "NOT_IN_BASE_RECIPE"
# 옵션 모드에서 기본 메뉴 문장 대신 쓰는 문장.
# INVALID_QTY 는 "0" 이라는 뜻이다 (음수는 된다). 기본 메뉴 문장("0 보다 큰 값")을 쓰면 빼는 줄을 더하는 줄로 바꿀 수 있다.
# ITEM_NOT_FOUND: 빼는 줄은 itemId 를 비워도 새 재료가 되지 않고 다시 ITEM_NOT_FOUND 다 (계약). 기본 메뉴 문장("itemId 를 비우세요")을 따르면 같은 실패가 반복된다
OPTION_REASON_MESSAGES: dict[str, str] = {
    RecipeReason.INVALID_QTY: "증감량이 0 입니다. 더하는 양은 양수, 빼는 양은 음수로, 소수 셋째 자리까지 적어도 0 이 아닌 값으로 적으세요",
    RecipeReason.ITEM_NOT_FOUND: (
        "itemId 가 매장 품목 목록에 없습니다. 빼는 줄은 기본 레시피 표의 itemId 를, 더하는 줄은 매장 품목 목록의 itemId 를 쓰세요. "
        "itemId 를 비우는 것은 목록에 없는 새 재료를 더하는 줄뿐입니다"
    ),
}
APPLIES_TO_TEXT = {"ALL": "모든 주문", "DINE_IN": "매장 식사만", "TAKEOUT_DELIVERY": "포장 · 배달만"}
TREND_WORDS = ("검색", "트렌드")                 # 트렌드 자료가 없는데 추천 이유에 이 말이 있으면 고치게 한다 ("관심"은 트렌드와 상관없이도 쓰여 뺀다, #180)


# Spring 검증 코드 → LLM 이 무엇을 고칠지 알 수 있는 문장. NEW_ITEM 은 ok 줄에만 와서 여기에 없다
REASON_MESSAGES: dict[str, str] = {
    RecipeReason.ITEM_NOT_FOUND: "itemId 가 매장 품목 목록에 없습니다. 목록의 itemId 를 쓰거나, 목록에 없는 재료면 itemId 를 비우세요",
    RecipeReason.ITEM_INACTIVE: "사용 중지된 품목입니다. 매장 품목 목록에 있는 품목을 쓰세요",
    RecipeReason.ITEM_AMBIGUOUS: "같은 이름의 품목이 여러 개입니다. 매장 품목 목록에서 itemId 를 골라 적으세요",
    RecipeReason.DUPLICATE_ITEM: "같은 품목이 앞줄에 이미 있습니다. 한 줄로 합치세요",
    RecipeReason.UNKNOWN_UNIT: "알 수 없는 단위입니다. G · ML · EA 중 하나로 적으세요",
    RecipeReason.UNIT_MISMATCH: "단위가 품목 관리 단위와 다릅니다. 품목의 단위로 바꿔 적으세요",
    RecipeReason.INVALID_QTY: "사용량이 0 이하입니다. 소수 셋째 자리까지 적어도 0 보다 큰 값으로 적으세요",
    RecipeReason.OVER_DEDUCTED: "기본 레시피에 있는 양보다 많이 뺐습니다. 기본 레시피의 사용량 안에서 빼세요",
    NOT_IN_BASE_RECIPE: "기본 레시피의 '모든 주문' 줄에 없는 재료는 뺄 수 없습니다. 빼는 줄(음수)에는 그 재료만 쓰세요",
    MENU_NAME_TAKEN: "이미 있는 메뉴와 이름이 같습니다. 다른 이름의 새 메뉴를 추천하세요",
    TOO_MANY_NEW_ITEMS: f"매장에 없는 새 재료가 너무 많습니다. 새 재료는 {MAX_NEW_ITEMS}개까지만 쓰고 나머지는 매장 품목으로 바꾸거나 빼세요",
    NO_STORE_ITEM: "매장 품목을 하나도 쓰지 않았습니다. 매장 품목 목록의 재료를 하나 이상 쓰세요",
    TREND_WITHOUT_DATA: "검색 트렌드 자료가 없습니다. 추천 이유(reason)에 검색 · 트렌드를 쓰지 말고 주어진 자료만 근거로 쓰세요",
    SELECTED_ITEM_UNUSED: "사장님이 고른 재료를 레시피에 모두 넣지 않았습니다. '꼭 쓸 재료' 의 재료를 itemId 그대로 모두 넣으세요",
    MENU_GROUP_MISMATCH: "사장님이 고른 메뉴 종류와 다른 메뉴입니다. '메뉴 종류' 에 맞는 메뉴를 추천하고 category 도 그 종류의 분류로 적으세요",
}
GROUP_TEXT = {"DRINK": "음료", "FOOD": "푸드"}


@dataclass(frozen=True)
class NewMenuChoice:
    """신메뉴: 화면에서 고른 조건 중 초안 · 검사에 쓰는 것 (#481). 이전 방식(방향 없음)이면 비어 있다."""

    menu_group: str | None = None               # DRINK · FOOD
    item_ids: tuple[int, ...] = ()              # 남은 재료 방향에서 고른 재료
    # 요즘 뜨는 메뉴에서 고른 키워드. 트렌드 조회 결과와 상관없이 초안 프롬프트에 넣는다 (트렌드가 없어도 방향을 알게, PR #484 리뷰)
    keyword: str | None = None
    direction: str | None = None                # STOCK · TREND. 그 방향의 규칙만 프롬프트에 넣는다


def choice_of(state: "RecipeState") -> NewMenuChoice:
    return NewMenuChoice(
        state.get("menu_group"), tuple(state.get("item_ids") or ()), state.get("keyword") or None, state.get("direction")
    )


# 추천 방향 → (프롬프트에 적는 이름, 방향별 규칙 프롬프트). 방향이 없으면(이전 방식) "정하지 않음"
DIRECTION_PROMPTS = {"STOCK": ("재료 활용", "new-menu-stock"), "TREND": ("트렌드", "new-menu-trend")}
NO_DIRECTION_PROMPT = ("정하지 않음", "new-menu-free")


def owner_text(text: str | None) -> str:
    """프롬프트에 넣는 사장님이 적은 글 (사장님 조건 · 고른 키워드).

    줄바꿈 · 연속 공백을 한 칸으로 합치고 < > 를 지워, 가짜 프롬프트 단락이나 </사장님_조건> 같은 닫는 표시를 만들지 못하게 한다.
    """
    return " ".join((text or "").replace("<", " ").replace(">", " ").split()) or "(없음)"


def menu_group_text(choice: NewMenuChoice | None, context: MenuSuggestContext) -> str:
    """신메뉴 프롬프트의 메뉴 종류 칸. 그 종류의 매장 분류를 함께 적는다 (category 를 고르게)."""
    if choice is None or choice.menu_group not in GROUP_TEXT:
        return "(정하지 않음)"
    names = [c.name for c in context.categories if c.group == choice.menu_group]
    return f"{GROUP_TEXT[choice.menu_group]} (이 종류의 매장 분류: {', '.join(names) or '없음'})"


def selected_items_text(choice: NewMenuChoice | None, context: RecipeContext) -> str:
    """신메뉴 프롬프트의 꼭 쓸 재료 칸. 맥락에 없는 번호(시작 뒤 사용 중지 등)는 적지 않는다."""
    by_id = {i.item_id: i for i in context.items}
    rows = [f"{i} | {by_id[i].name} | {by_id[i].unit}" for i in (choice.item_ids if choice else ()) if i in by_id]
    return "\n".join(rows) or "(없음)"


def choice_problems(category: str | None, validation: RecipeValidation, context: MenuSuggestContext, choice: NewMenuChoice) -> list[str]:
    """화면에서 고른 조건을 어긴 문제 코드 (#481).

    고른 재료: 검증 결과의 품목 번호로 본다 (이름만 적어도 Spring 이 찾아 준다). 맥락에 없는 번호는 프롬프트에 없으니 요구하지 않는다
    (그런 번호가 있으면 pick_keywords 가 SELECTED_ITEM_UNAVAILABLE 로 먼저 끝낸다. 이전 체크포인트에서 이어 올 때를 위한 방어).
    메뉴 종류: 정리한 분류가 다른 종류의 매장 분류일 때만이다 (분류가 없거나 모르면 판단하지 않는다).
    """
    problems = []
    known = {i.item_id for i in context.items}
    used = {check.item_id for check in validation.lines if check.item_id is not None}
    if any(i in known and i not in used for i in choice.item_ids):
        problems.append(SELECTED_ITEM_UNUSED)
    groups = {_plain(c.name): c.group for c in context.categories}
    if choice.menu_group and category and groups.get(_plain(category), choice.menu_group) != choice.menu_group:
        problems.append(MENU_GROUP_MISMATCH)
    return problems


def _plain(name: str) -> str:
    """이름 비교용: 띄어쓰기 · 영문 대소문자만 다른 이름("딸기 라떼" · "딸기라떼")을 같은 이름으로 본다."""
    return "".join(name.split()).casefold()


def new_menu_problems(draft: RecipeDraft, validation: RecipeValidation, context: RecipeContext) -> list[str]:
    """신메뉴 초안에서 Spring 검증이 보지 않는 문제 코드를 찾는다 (이름 중복 · 새 재료 개수 · 매장 재료 사용)."""
    problems = []
    if _plain(draft.menu_name) in {_plain(m.name) for m in context.menus}:
        problems.append(MENU_NAME_TAKEN)
    if sum(check.reason == RecipeReason.NEW_ITEM for check in validation.lines) > MAX_NEW_ITEMS:
        problems.append(TOO_MANY_NEW_ITEMS)
    # 모든 줄이 새 재료면 매장 재료를 하나도 안 쓴 후보 (#132). 매장 품목 줄이 단위 등으로 실패한 경우는 그 줄의 사유로 고치게 한다
    if all(check.reason == RecipeReason.NEW_ITEM for check in validation.lines):
        problems.append(NO_STORE_ITEM)
    return problems


def mark_option_lines(draft: OptionDraft, validation: RecipeValidation, base_menu: BaseMenu) -> RecipeValidation:
    """옵션 초안: Spring 이 통과시킨 빼는 줄(음수)이 기본 레시피의 모든 주문(ALL) 줄 품목이 아니면 NOT_IN_BASE_RECIPE 실패로 바꾼다.

    AI 옵션 줄은 모든 주문에 적용되므로, 포장 · 배달만 쓰는 컵 같은 주문 유형 전용 줄은 뺄 수 없다.
    품목은 검증 결과의 itemId 로 본다 (이름만 적은 재료도 Spring 이 매장 품목으로 찾아 준다).
    검증 결과는 초안과 같은 순서 · 같은 개수로 온다 (#35 계약). 개수가 다를 때:
    이미 실패한 결과(예: 줄 없이 초안 전체 사유만)는 어차피 수정으로 가므로 그대로 둔다 (빼는 줄은 다음 검증에서 본다).
    통과한 결과는 빼는 줄을 확인할 수 없어 저장하지 않고 오류로 멈춘다.
    """
    if not validation.valid and len(validation.lines) != len(draft.lines):
        return validation
    base_ids = {line.item_id for line in base_menu.recipe if line.applies_to == "ALL"}
    lines = [
        check.model_copy(update={"ok": False, "reason": NOT_IN_BASE_RECIPE})
        if line.quantity < 0 and check.ok and check.item_id not in base_ids
        else check
        for line, check in zip(draft.lines, validation.lines, strict=True)
    ]
    if lines == validation.lines:
        return validation
    return validation.model_copy(update={"valid": False, "lines": lines})


def base_recipe_text(base_menu: BaseMenu) -> str:
    """옵션 프롬프트의 기본 레시피 표. 사용량은 Spring 이 준 값 그대로 (끝자리 0 은 지운다)."""
    return "\n".join(
        f"{line.item_id} | {line.item_name} | {line.quantity.normalize():f} {line.unit} | "
        + APPLIES_TO_TEXT.get(line.applies_to, line.applies_to)
        for line in base_menu.recipe
    ) or "(기본 레시피 없음)"


def usable_trends(trends: dict[str, Any] | None) -> list[dict[str, Any]]:
    """LLM 에 보여 줄 트렌드 결과. "트렌드 자료 없음"이면 빈 목록 (#180).

    없음(조회 안 함 · 호출 실패) · available=false · 목업(mock=true, 어떤 검색어든 첫 주만 100) · 모든 검색어 자료 없음.
    """
    if not trends or not trends.get("available") or trends.get("mock"):
        return []
    results = trends.get("results") or []
    return results if any(r.get("data") for r in results) else []


def trends_text(trends: dict[str, Any] | None) -> str:
    """신메뉴 프롬프트의 검색 트렌드 표. 값은 Spring 응답 그대로. 검색이 적은 주는 응답에서 빠지므로 있는 주만 날짜와 함께 적는다."""
    results = usable_trends(trends)
    if not results:
        return "(트렌드 자료 없음)"
    head = (
        f"기간: {trends.get('startDate')} ~ {trends.get('endDate')}, 주별 상대 검색 관심도 0~100 "
        "(검색 횟수가 아니다. 이 표의 검색어끼리만 비교한다)"
    )
    rows = [
        f"- {r['keyword']} | {len(r.get('data') or [])}주 | "
        + (", ".join(f"{d['period']} {d['ratio']}" for d in r.get("data") or []) or "자료 없음")
        for r in results
    ]
    return "\n".join([head, *rows])


def _json_number(value: Any) -> int | float | None:
    """맥락의 숫자를 근거에 JSON 숫자로 적는다. 값은 바꾸지 않는다 (4800.0 → 4800, 1200.5 → 1200.5).

    상태에는 Decimal 칸이 문자열("4800")로 들어 있어서 그대로 옮기면 문자열로 저장된다.
    """
    if value is None:
        return None
    number = Decimal(str(value))
    return int(number) if number == number.to_integral_value() else float(number)


def stock_evidence(items: list[dict[str, Any]], used_item_ids: list[int]) -> list[dict[str, Any]] | None:
    """재고 근거 (#365): 레시피에 쓴 매장 품목의 추천 당시 재고. 맥락 값 그대로다 (모르면 null, 음수도 그대로).

    Spring 응답 · 화면은 아직 이 칸을 읽지 않는다. 보여 줄 때의 규칙은 계약 README 에 있다 (LLM 입력의 stock_text 와 같다).
    보여 줄 근거가 없으면 None 이다 (빈 목록은 돌려주지 않는다):
    - 재고를 아는 품목이 맥락에 하나도 없을 때 (dataGaps 의 STOCK_NOT_PROVIDED 와 같은 조건)
    - 쓴 품목이 모두 맥락에 없을 때. 맥락에 없는 품목(Spring 이 이름으로 찾아 준 품목)은 재고를 받지 못해서 넣지 않는다
    """
    if all(item.get("stock") is None for item in items):
        return None
    by_id = {item["itemId"]: item for item in items}
    rows = [
        {"itemId": i, "itemName": by_id[i]["name"], "stock": _json_number(by_id[i].get("stock")), "unit": by_id[i]["unit"]}
        for i in dict.fromkeys(used_item_ids) if i in by_id     # dict.fromkeys: 같은 품목은 한 번만, 순서는 그대로
    ]
    return rows or None


def new_menu_evidence(state: RecipeState) -> dict[str, Any]:
    """신메뉴 제안의 근거 중 검증 결과에 더하는 칸 (contracts/new-menu/suggestion.request.json 의 evidence).

    전부 상태에 있는 값(맥락 · 초안 · 검증 · 트렌드)을 옮겨 적는다. LLM 이 쓴 글은 여기에 없다.
    """
    context = state["context"]
    item_names = {item["itemId"]: item["name"] for item in context["items"]}
    # 검증 결과 줄은 초안 줄과 같은 순서 · 같은 개수로 온다 (#35 계약). 개수가 다르면 틀린 근거를 저장하지 않고 오류로 멈춘다
    lines = list(zip(state["draft"]["lines"], state["validation"]["lines"], strict=True))
    used_item_ids = [check["itemId"] for _, check in lines if check["itemId"] is not None]
    return {
        # 이름 없이 적은 재료도 Spring 이 매장 품목으로 찾아 주므로, 품목 번호는 검증 결과에서 읽는다
        "usedItems": [
            {"itemId": check["itemId"], "itemName": item_names.get(check["itemId"], line["itemName"])}
            for line, check in lines if check["itemId"] is not None
        ],
        "newItems": [
            {"itemName": line["itemName"], "quantity": line["quantity"], "unit": line["unit"]}
            for line, check in lines if check["reason"] == RecipeReason.NEW_ITEM
        ],
        "sales": context.get("sales"),
        "stock": stock_evidence(context["items"], used_item_ids),
        "trends": state.get("trends"),
        "dataGaps": context.get("dataGaps", []),
        "baseDate": state.get("base_date"),
        "focus": state.get("focus") or None,        # 공백뿐이라 ""가 된 값도 null 로
        # 화면에서 고른 조건 (#481). Spring 상세 · 목록이 이 칸을 읽는다. 고른 재료 이름은 맥락에서 (맥락에 없으면 null)
        "direction": state.get("direction"),
        "menuGroup": state.get("menu_group"),
        "selectedItems": [{"itemId": i, "itemName": item_names.get(i)} for i in state.get("item_ids") or []],
        "keyword": state.get("keyword"),
    }


def cut_at_sentence(text: str, limit: int) -> str:
    """limit 자 안의 마지막 문장 끝(. ! ?)에서 자른다. 그 안에 문장 끝이 없으면 limit 자에서 자른다."""
    if len(text) <= limit:
        return text
    head = text[:limit]
    end = max(head.rfind(mark) for mark in ".!?")
    return head[: end + 1] if end > 0 else head


def tidy_candidate(draft: NewMenuDraft, context: MenuSuggestContext) -> NewMenuDraft:
    """신메뉴 후보의 분류 · 추천 이유를 코드가 정리한다 (LLM 이 규칙을 어겨도 저장이 거절되지 않게).

    분류: 매장에 실제 있는 분류(메뉴의 분류 · 메뉴가 없는 분류)가 아니면 비운다 (띄어쓰기 · 영문 대소문자만 다르면 매장의 표기로 바꾼다).
    추천 이유: REASON_MAX_LENGTH 자를 넘으면 그 안의 마지막 문장 끝에서 자른다 (화면에 문장 중간에서 끊긴 글이 보이지 않게).
    """
    categories = {_plain(m.category): m.category for m in context.menus if m.category}
    categories |= {_plain(c.name): c.name for c in context.categories}
    return draft.model_copy(
        update={
            "category": categories.get(_plain(draft.category or "")),
            "reason": cut_at_sentence(draft.reason, REASON_MAX_LENGTH),
        }
    )


def tidy_keywords(keywords: list[str]) -> list[str]:
    """LLM 이 고른 검색어를 트렌드 API 가 받을 수 있게 정리한다 (Spring 은 중복 · 빈 값 · 6개 이상을 400 으로 거절한다).

    앞뒤 공백 · 빈 값 · 너무 긴 값 · 전화번호 · 이메일 같은 값 · 중복(띄어쓰기 · 영문 대소문자만 다른 것 포함)을 빼고 MAX_KEYWORDS 개까지.
    """
    unique: dict[str, str] = {}                 # 비교용 이름 → 처음 나온 검색어
    for k in (k.strip() for k in keywords):
        if 0 < len(k) <= KEYWORD_MAX_LENGTH and sum(c.isdigit() for c in k) < PHONE_DIGITS and "@" not in k:
            unique.setdefault(_plain(k), k)
    return list(unique.values())[:MAX_KEYWORDS]


def focus_outcome(picked: TrendKeywords, focus: str | None, context: MenuSuggestContext) -> RecipeOutcome | None:
    """사장님 조건을 쓸 수 없으면 끝낼 결과를, 진행하면 None 을 돌려준다. LLM 판단을 코드가 한 번 더 본다.

    - 조건이 비어 있으면 판단을 보지 않는다.
    - 알 수 없다는 단어 중 매장 품목 · 기존 메뉴 이름과 같은 것(띄어쓰기 · 영문 대소문자 무시)은 뺀다.
      남는 단어가 없으면(처음부터 없었어도) 진행한다. 사장님이 그 재료를 품목에 등록하면 다음 추천은 통과한다.
    - 사장님 조건에 실제로 적힌 단어만 센다. 판단 프롬프트에 함께 들어간 고른 키워드를 LLM 이 모른다고 해도
      조건 탓(FOCUS_UNKNOWN_ITEM, 화면: "하고 싶은 말에 알 수 없는 재료")으로 막지 않는다.
    """
    if not (focus or "").strip():
        return None
    if picked.focus_check == FocusCheck.OFF_TOPIC:
        return RecipeOutcome.FOCUS_OFF_TOPIC
    if picked.focus_check == FocusCheck.UNKNOWN_ITEM:
        known = {_plain(i.name) for i in context.items} | {_plain(m.name) for m in context.menus}
        written = _plain(focus)
        if any(_plain(t) and _plain(t) not in known and _plain(t) in written for t in picked.unknown_terms):
            return RecipeOutcome.FOCUS_UNKNOWN_ITEM
    return None


# 맥락의 부족한 자료 코드(dataGaps) → LLM 이 지킬 안내 문장. 모르는 코드는 넣지 않는다
GAP_MESSAGES: dict[str, str] = {
    "SALES_NOT_RECEIVED": "판매 자료가 없습니다. 판매량 · 인기를 추천 이유로 쓰지 않습니다",
    "SALES_PARTIAL": "판매 자료가 일부 날짜만 있습니다. 판매가 늘었다 · 줄었다고 단정하지 않습니다",
    "MISSING_UNIT_COST": "단가를 모르는 품목이 있습니다. 원가 · 수익을 추천 이유로 쓰지 않습니다",
    "STOCK_NOT_PROVIDED": "재고를 아는 품목이 없습니다. 재고가 남는다 · 재고를 줄인다를 추천 이유로 쓰지 않습니다",
}


def stock_text(item: SuggestItem) -> str:
    """신메뉴 프롬프트의 품목 재고 칸. 모르는 재고 · 음수 재고는 숫자로 쓰지 않는다 (LLM 이 0 이나 음수를 믿지 않게)."""
    if item.stock is None:
        return "재고 모름"
    if item.stock < 0:
        return "재고 확인 필요"
    # Spring 은 소수 셋째 자리(4800.000)로 보낸다. 끝자리 0 을 지워 4800 으로 쓴다
    return f"{item.stock.normalize():f} {item.unit}"


def _is_off(menu: SuggestMenu) -> bool:
    return menu.deleted or menu.sale_status == "INACTIVE"


def menu_lines(menus: list[SuggestMenu]) -> str:
    """신메뉴 프롬프트의 메뉴 목록. 같은 이름은 한 번만 넣고 (파는 메뉴 우선), 분류와 팔지 않는 메뉴 표시를 붙인다."""
    lines: dict[str, str] = {}
    for menu in sorted(menus, key=_is_off):
        line = f"- {menu.name} | {menu.category or '분류 없음'}" + (" | 지금 팔지 않음" if _is_off(menu) else "")
        lines.setdefault(_plain(menu.name), line)
    return "\n".join(lines.values()) or "(없음)"


def sales_text(sales: SalesSummary | None) -> str:
    """신메뉴 프롬프트의 판매 분석. 숫자는 Spring 이 준 값 그대로 적는다. 모르는 증감률은 0 이 아니라 '증감 모름'."""
    if sales is None:
        return "(판매 자료 없음)"

    def rows(menus) -> str:
        return "\n".join(
            f"- {m.menu_name} | {m.quantity}개 | " + ("증감 모름" if m.change_rate is None else f"{m.change_rate:+.1f}%")
            for m in menus
        ) or "(없음)"

    return (
        f"기간: {sales.from_} ~ {sales.to} (비교 기간: {sales.previous_from} ~ {sales.previous_to})\n"
        f"인기 메뉴 (이름 | 판매 수량 | 비교 기간 대비)\n{rows(sales.popular)}\n"
        f"부진 메뉴 (이름 | 판매 수량 | 비교 기간 대비)\n{rows(sales.poor)}"
    )


def reason_text(code: str | None, unit: str | None = None, option: bool = False) -> str:
    """검증 코드를 문장으로 바꾼다. 모르는 코드는 그대로 둔다 (코드가 늘어도 수정 흐름이 멈추지 않게)."""
    if code is None:
        return "사유 없음"
    if code == RecipeReason.UNIT_MISMATCH and unit:
        return f"단위가 품목 관리 단위와 다릅니다. {unit} 단위로 바꿔 적으세요"
    if option and code in OPTION_REASON_MESSAGES:
        return OPTION_REASON_MESSAGES[code]
    return REASON_MESSAGES.get(code, code)


def describe_problems(previous: RecipeDraft, validation: RecipeValidation, option: bool = False) -> list[str]:
    """검증 결과를 LLM 이 고칠 수 있는 문장 목록으로 바꾼다. option 이면 옵션 문장을 쓴다."""
    problems = [reason_text(code, option=option) for code in validation.reasons]
    # 검증 결과는 초안과 같은 순서 · 같은 개수로 온다는 약속. 개수가 다르면 재료 이름을 붙이지 않는다
    same_shape = len(validation.lines) == len(previous.lines)
    for index, check in enumerate(validation.lines):
        if check.ok:
            continue
        name = previous.lines[index].item_name if same_shape else f"{index + 1}번째 검증 항목"
        problems.append(f"{name}: {reason_text(check.reason, check.unit, option)}")
    return problems or ["(구체적인 사유 없음)"]


def build_prompt(
    menu_name: str | None,
    context: RecipeContext,
    previous: RecipeDraft | None = None,
    validation: RecipeValidation | None = None,
    focus: str | None = None,
    today: date | None = None,
    trends: dict[str, Any] | None = None,
    option: bool = False,
    choice: NewMenuChoice | None = None,
) -> str:
    """LLM 에 보낼 글을 만든다. 단가 · 원가는 넣지 않는다 (필요한 정보만 보낸다).

    choice: 신메뉴에서 화면이 고른 메뉴 종류 · 꼭 쓸 재료 · 키워드 (#481, 없으면 "(정하지 않음)" · "(없음)").

    menu_name 이 없으면 신메뉴 추천. 계절에 맞게 추천하도록 기준 날짜(today, 없으면 오늘 한국 날짜)를 넣는다.
    신메뉴 추천의 context 는 MenuSuggestContext 다 (메뉴 분류 · 판매 분석 · 검색 트렌드 · 부족한 자료 안내를 더 넣는다).
    option 이면 옵션 메뉴의 증감량 초안 (context.base_menu 의 기본 레시피를 함께 넣는다).
    """
    items = "\n".join(f"{i.item_id} | {i.name} | {i.unit}" for i in context.items) or "(없음)"
    menus = "\n".join(f"- {m.name}" for m in context.menus) or "(없음)"

    feedback = ""
    if previous is not None and validation is not None:
        feedback = render(
            "recipe-feedback",
            previous_draft=previous.model_dump_json(exclude_none=True),
            problems="\n".join(f"- {p}" for p in describe_problems(previous, validation, option)),
        )

    if menu_name is None:
        today = today or datetime.now(KST).date()
        # Spring 은 STOCK_NOT_PROVIDED 를 사용 중 품목의 stock 이 모두 None 일 때만 보낸다 (#234).
        # 이 skip 은 그 규칙 전의 Spring 응답 · 이미 저장된 과거 추천을 다시 읽을 때를 위한 방어로 남긴다
        skip = {"STOCK_NOT_PROVIDED"} if any(i.stock is not None for i in context.items) else set()
        gaps = "\n".join(
            f"- {GAP_MESSAGES[code]}" for code in context.data_gaps if code in GAP_MESSAGES and code not in skip
        ) or "(없음)"
        items = "\n".join(f"{i.item_id} | {i.name} | {i.unit} | {stock_text(i)}" for i in context.items) or "(없음)"
        direction, rules = DIRECTION_PROMPTS.get(choice.direction if choice else None, NO_DIRECTION_PROMPT)
        return render(
            "new-menu", focus=owner_text(focus), max_new_items=str(MAX_NEW_ITEMS),
            direction=direction, direction_rules=render(rules).strip(),
            today=f"{today.isoformat()} ({today.month}월)", items=items, menus=menu_lines(context.menus),
            sales=sales_text(context.sales), trends=trends_text(trends), data_gaps=gaps, feedback=feedback,
            menu_group=menu_group_text(choice, context), selected_items=selected_items_text(choice, context),
            keyword=owner_text(choice.keyword if choice else None),
        )
    if option:
        return render(
            "recipe-option", menu_name=menu_name, base_menu_name=context.base_menu.name,
            base_recipe=base_recipe_text(context.base_menu), items=items, feedback=feedback,
        )
    return render("recipe-draft", menu_name=menu_name, items=items, menus=menus, feedback=feedback)


def build_keywords_prompt(
    context: MenuSuggestContext, focus: str | None, today: date, menu_group: str | None = None, keyword: str | None = None
) -> str:
    """신메뉴 추천 전에 트렌드 검색어를 고르게 하는 글. 재고 · 단가는 넣지 않는다 (검색어 고르기에 필요 없다).

    menu_group: 화면에서 고른 메뉴 종류 (#481). 그 종류의 검색어를 고르게 한다.
    keyword: 트렌드 방향에서 고른 키워드. 검색어 맨 앞에 고정되니 한 자리를 비우고, 함께 비교할 비슷한 범위의 말을 고르게 한다.
    """
    return render(
        "new-menu-keywords", max_keywords=str(MAX_KEYWORDS - 1 if keyword else MAX_KEYWORDS),
        today=f"{today.isoformat()} ({today.month}월)", keyword=owner_text(keyword),
        focus=owner_text(focus), items="\n".join(f"- {i.name}" for i in context.items) or "(없음)",
        menus=menu_lines(context.menus), sales=sales_text(context.sales),
        menu_group=menu_group_text(NewMenuChoice(menu_group), context),
    )


class LlmDraftWriter:
    """LLM 구조화 출력으로 RecipeDraft 를 받는다. 테스트에서는 쓰지 않는다 (실제 모델 = 과금).

    모델은 회사에 묶이지 않은 BaseChatModel 이다 (Claude 기본, 워커 설정으로 OpenAI). app/worker.py 가 고른다.
    형식 오류 · 모델 거절만 DraftGenerationError 로 바꾼다. 네트워크 · API 오류는 그대로 올려서 작업 실행기가 재시도한다.
    format_errors: 회사 SDK 가 따로 던지는 형식 실패 오류 (예: OpenAI 출력 잘림). 워커가 회사에 맞게 넘긴다.
    모델 거절(refusal_errors 포함)은 ModelRefusedError 로 바꾼다. 신메뉴는 사장님 조건이 있으면 조건을 고치게 안내한다.
    """

    def __init__(
        self,
        chat_model: BaseChatModel,
        format_errors: tuple[type[Exception], ...] = (),
        refusal_errors: tuple[type[Exception], ...] = (),
    ):
        # 받은 결과는 RecipeDraft 가 다시 검사한다 (json_schema 방식은 app/structured_output.py)
        self._structured = StructuredOutput(chat_model, RecipeDraft, format_errors)
        self._structured_new_menu = StructuredOutput(chat_model, NewMenuDraft, format_errors)
        self._structured_keywords = StructuredOutput(chat_model, TrendKeywords, format_errors)
        self._structured_option = StructuredOutput(chat_model, OptionDraft, format_errors)
        # 모델 거절: 같은 글로 다시 해도 거절된다. refusal_errors 는 회사 SDK 가 따로 던지는 거절 (예: OpenAI 콘텐츠 필터)
        self._refusal_errors = (ModelRefusalError, *refusal_errors)

    def _call(self, structured: StructuredOutput, prompt: str, bad_format: str, empty: str):
        """공용 StructuredOutput 은 거절도 형식 오류로 바꾼다. 원래 오류(__cause__)가 거절이면 ModelRefusedError 로 다시 낸다."""
        try:
            return structured.invoke(prompt, DraftGenerationError, bad_format, empty)
        except DraftGenerationError as exc:
            if isinstance(exc.__cause__, self._refusal_errors):
                raise ModelRefusedError("모델이 답을 거절했습니다") from exc.__cause__
            raise

    def write(
        self, menu_name, context, previous=None, validation=None, focus=None, today=None, trends=None, option=False, choice=None
    ) -> RecipeDraft:
        # 신메뉴는 분류 · 이유까지, 옵션은 음수 증감량을 받는다
        structured = self._structured_new_menu if menu_name is None else self._structured_option if option else self._structured
        # 프롬프트는 try 밖에서 만든다 (프롬프트 파일 오류가 모델 형식 오류로 숨지 않게)
        prompt = build_prompt(menu_name, context, previous, validation, focus, today, trends, option, choice)
        return self._call(structured, prompt, "모델 출력이 초안 형식에 맞지 않습니다", "모델이 초안을 돌려주지 않았습니다")

    def pick_keywords(self, context, focus, today, menu_group=None, keyword=None) -> TrendKeywords:
        prompt = build_keywords_prompt(context, focus, today, menu_group, keyword)
        return self._call(self._structured_keywords, prompt, "모델 출력이 검색어 형식에 맞지 않습니다", "모델이 검색어를 돌려주지 않았습니다")


def build_recipe_graph(spring: SpringClient, writer: DraftWriter, checkpointer=None):
    """그래프를 조립한다. spring · writer 를 밖에서 넣어 주므로 테스트에서 가짜로 바꿀 수 있다."""

    def is_option(state: RecipeState) -> bool:
        return state.get("base_menu_name") is not None

    def write_draft(state: RecipeState, **feedback) -> dict:
        """초안을 받아 상태에 넣는다. 형식 오류면 GENERATION_FAILED, 사장님 조건이 있는 신메뉴의 모델 거절이면 FOCUS_OFF_TOPIC 으로 끝낸다."""
        menu_name = state.get("menu_name")         # None 이면 신메뉴 추천
        context = (MenuSuggestContext if menu_name is None else RecipeContext).model_validate(state["context"])
        base_date = state.get("base_date")
        today = date.fromisoformat(base_date) if base_date else None   # 없으면(이전 체크포인트) 프롬프트가 오늘로 정한다
        try:
            # 수정 단계도 처음 받은 트렌드를 그대로 본다 (다시 조회하지 않는다)
            draft = writer.write(
                menu_name, context, focus=state.get("focus"), today=today, trends=state.get("trends"),
                option=is_option(state), choice=choice_of(state) if menu_name is None else None, **feedback,
            )
        except DraftGenerationError as exc:
            refused_first_draft = isinstance(exc, ModelRefusedError) and not feedback
            if menu_name is None and refused_first_draft and (state.get("focus") or "").strip():
                # 사장님 조건이 있는 신메뉴의 첫 초안 거절은 조건 탓으로 본다 (같은 글로 다시 해도 거절된다).
                # 수정 단계는 이전 초안 · 문제 목록도 들어가 원인을 조건으로 볼 수 없다 (그때는 GENERATION_FAILED)
                logger.info("작업 %s: 모델이 신메뉴 초안을 거절해 추천하지 않음", state["job_id"])
                return {"outcome": RecipeOutcome.FOCUS_OFF_TOPIC.value}
            return {"outcome": RecipeOutcome.GENERATION_FAILED.value}
        if menu_name is None and state.get("item_ids") and not draft.selected_items_fit:
            # 고른 재료는 모두 넣어야 해서(Python · Spring 검사) 다시 써도 억지 조합만 나온다. 재료를 다시 고르게 한다
            logger.info("작업 %s: 고른 재료로 한 메뉴를 만들 수 없어 추천하지 않음", state["job_id"])
            return {"outcome": RecipeOutcome.SELECTED_ITEMS_MISMATCH.value}
        if menu_name is None:
            draft = tidy_candidate(draft, context)
        else:
            # 메뉴 이름은 LLM 이 바꾸지 못하게 사용자가 요청한 이름으로 고정한다
            draft = draft.model_copy(update={"menu_name": menu_name})
        return {"draft": draft.model_dump(mode="json")}

    def load_context(state: RecipeState) -> dict:
        new_menu = state.get("menu_name") is None
        # 신메뉴는 전용 맥락을 읽는다 (판매 중지 · 삭제 메뉴, 판매 분석, 부족한 자료 코드가 더 온다)
        context = spring.get_menu_suggest_context(state["job_id"]) if new_menu else spring.get_recipe_context(state["job_id"])
        update = {"context": context.model_dump(mode="json")}
        if new_menu:
            # 수정 단계가 자정을 넘겨도 같은 날짜(계절)를 보도록 여기서 한 번만 정한다
            update["base_date"] = datetime.now(KST).date().isoformat()
        return update

    def pick_keywords(state: RecipeState) -> dict:
        """신메뉴: 추천 전에 LLM 이 트렌드 검색어를 고르고 사장님 조건을 판단한다.

        쓸 수 없는 조건이면 초안을 만들지 않고 끝낸다 (초안 · 트렌드 호출 비용을 아낀다).
        형식 오류면: 사장님 조건이 있으면 판단하지 못한 조건을 초안에 넣지 않게 GENERATION_FAILED 로 끝낸다 (모델 거절은 FOCUS_OFF_TOPIC).
        조건이 없으면 판단할 것이 없으니 계속한다 (트렌드는 있으면 좋은 자료일 뿐). 이때 사장님이 고른 키워드만 조회한다.
        방향(#481): STOCK 은 트렌드를 조회하지 않는다 (하고 싶은 말이 있으면 판단만 한다).
        TREND 의 고른 키워드는 검색어 맨 앞에 고정한다 (정리 규칙을 지나지 못하면 빠진다).
        """
        context = MenuSuggestContext.model_validate(state["context"])
        if len(context.items) < MIN_ITEMS:
            return {"outcome": RecipeOutcome.INSUFFICIENT_DATA.value}   # LLM 을 부르지 않는다 (비용)
        known = {item.item_id for item in context.items}
        if any(i not in known for i in state.get("item_ids") or []):
            logger.info("작업 %s: 고른 재료가 사용 중 품목에 없어 추천하지 않음", state["job_id"])
            return {"outcome": RecipeOutcome.SELECTED_ITEM_UNAVAILABLE.value}   # LLM 을 부르지 않는다 (비용)
        stock = state.get("direction") == "STOCK"
        if stock and not (state.get("focus") or "").strip():
            return {"keywords": []}     # 남은 재료 방향은 트렌드를 보지 않는다. 판단할 조건도 없으면 LLM 을 부르지 않는다 (비용)
        # 요즘 뜨는 메뉴에서 사장님이 고른 키워드는 LLM 이 고른 검색어 앞에 고정한다 (LLM 이 형식 오류여도 조회한다)
        chosen = [state["keyword"]] if state.get("keyword") else []
        try:
            picked = writer.pick_keywords(
                context, state.get("focus"), date.fromisoformat(state["base_date"]), menu_group=state.get("menu_group"),
                keyword=state.get("keyword") or None,
            )
        except DraftGenerationError as exc:
            if (state.get("focus") or "").strip():
                if isinstance(exc, ModelRefusedError):
                    # 같은 글로 다시 해도 거절되므로 "잠시 후 다시" 대신 조건을 고쳐 적게 안내한다
                    logger.info("작업 %s: 모델이 사장님 조건 판단을 거절해 추천하지 않음", state["job_id"])
                    return {"outcome": RecipeOutcome.FOCUS_OFF_TOPIC.value}
                logger.warning("작업 %s: 검색어 형식 오류로 사장님 조건을 판단하지 못해 추천하지 않음", state["job_id"])
                return {"outcome": RecipeOutcome.GENERATION_FAILED.value}
            logger.warning("작업 %s: 검색어 형식 오류, 고른 키워드만으로 추천한다", state["job_id"])
            return {"keywords": [] if stock else tidy_keywords(chosen)}
        stop = focus_outcome(picked, state.get("focus"), context)
        if stop is not None:
            # 조건 글 · 단어는 로그에 남기지 않는다 (자유 글이라 개인정보가 섞일 수 있다)
            logger.info("작업 %s: 사장님 조건을 쓸 수 없어 추천하지 않음 (%s)", state["job_id"], stop.value)
            return {"outcome": stop.value}
        # 남은 재료 방향은 조건 판단만 쓰고 검색어는 버린다 (트렌드를 조회하지 않는다)
        return {"keywords": [] if stock else tidy_keywords([*chosen, *picked.keywords])}

    def generate_draft(state: RecipeState) -> dict:
        if is_option(state) and state["context"].get("baseMenu") is None:
            # 기본 레시피 없이는 빼는 줄을 만들 수 없다. Spring 이 옵션 맥락(baseMenu)을 주지 않으면 LLM 을 부르지 않는다
            logger.warning("작업 %s: 옵션 초안인데 맥락에 기본 메뉴가 없다", state["job_id"])
            return {"outcome": RecipeOutcome.BASE_MENU_NOT_FOUND.value}
        return {**write_draft(state), "revisions": 0}

    def validate(state: RecipeState) -> dict:
        # 신메뉴의 분류 · 이유는 여기서 빠진다 (검증에는 이름 · 재료 · 설명만 보낸다). 옵션은 음수 수량을 그대로 보낸다
        draft = (OptionDraft if is_option(state) else RecipeDraft).model_validate(state["draft"])
        validation = spring.validate_recipe(state["job_id"], draft)
        if is_option(state):
            validation = mark_option_lines(draft, validation, RecipeContext.model_validate(state["context"]).base_menu)
        if state.get("menu_name") is None:
            problems = new_menu_problems(draft, validation, RecipeContext.model_validate(state["context"]))
            # 추천 이유는 검증 요청에 없는 칸이라 상태의 후보에서 읽는다
            if not usable_trends(state.get("trends")) and any(w in state["draft"]["reason"] for w in TREND_WORDS):
                problems.append(TREND_WITHOUT_DATA)
            # 화면에서 고른 재료 · 메뉴 종류를 지켰는지 (#481). 분류는 검증 요청에 없는 칸이라 상태의 후보에서 읽는다
            problems += choice_problems(
                state["draft"].get("category"), validation, MenuSuggestContext.model_validate(state["context"]), choice_of(state)
            )
            if problems:
                validation = validation.model_copy(update={"valid": False, "reasons": [*validation.reasons, *problems]})
        return {"validation": validation.model_dump(mode="json")}

    def revise(state: RecipeState) -> dict:
        draft_model = NewMenuDraft if state.get("menu_name") is None else OptionDraft if is_option(state) else RecipeDraft
        update = write_draft(
            state,
            previous=draft_model.model_validate(state["draft"]),
            validation=RecipeValidation.model_validate(state["validation"]),
        )
        return {**update, "revisions": state["revisions"] + 1}

    def fetch_trends(state: RecipeState) -> dict:
        """신메뉴: 고른 검색어로 트렌드를 조회한다. 못 받아도 추천은 계속한다 (트렌드는 있으면 좋은 자료일 뿐)."""
        keywords = state.get("keywords") or []      # recipe-draft/8 체크포인트(검증 뒤 트렌드 조회)에서 이어 오면 칸이 없다
        if not keywords:
            return {"trends": None}                 # Spring 은 검색어 0개를 400 으로 거절한다 → 부르지 않는다
        try:
            trends = spring.get_trends(state["job_id"], keywords)
        except Exception as exc:                    # 어떤 오류든 추천을 멈추지 않는다
            # 요청 · 응답 본문은 로그에 넣지 않는다 (오류 종류만)
            logger.warning("작업 %s: 트렌드 조회 실패(%s), 트렌드 없이 추천한다", state["job_id"], type(exc).__name__)
            return {"keywords": [], "trends": None}  # keywords = 실제로 조회한 검색어 (#180)
        return {"trends": trends.model_dump(mode="json")}

    def save(state: RecipeState, config: RunnableConfig) -> dict:
        new_menu = state.get("menu_name") is None
        draft = (OptionDraft if is_option(state) else RecipeDraft).model_validate(state["draft"])
        # 워커가 넣어 준 이번 실행의 LangSmith 루트 실행 ID (추적을 끄면 없음). 제안과 추적을 잇는다
        trace_id = config.get("configurable", {}).get(TRACE_ID_KEY)
        context = RecipeGenerationContext(
            job_id=state["job_id"],
            graph_version=GRAPH_VERSION,
            revisions=state["revisions"],
            generated_at=datetime.now(UTC),
        )
        saved = spring.save_suggestion(
            state["job_id"],
            SuggestionSave(
                workflow_key=state["workflow_key"],
                suggestion_type="MENU",
                title=f"신메뉴 추천: {draft.menu_name}" if new_menu else f"{draft.menu_name} 레시피 초안",
                summary=draft.description,
                # 신메뉴 payload 의 keywords 는 추천 전에 조회한 검색어다 (LLM 초안 칸이 아니다)
                payload={**state["draft"], "keywords": state.get("keywords", [])} if new_menu else state["draft"],
                # 검증 결과 칸은 두 모드가 같은 모양이다 (#78 비교용). 신메뉴는 근거 칸을 더한다
                evidence={**state["validation"], **new_menu_evidence(state)} if new_menu else state["validation"],
                generation_context=context.model_dump(mode="json"),
                langsmith_trace_id=trace_id,
            ),
        )
        return {"suggestion_id": saved.suggestion_id, "outcome": RecipeOutcome.SAVED.value}

    def give_up(state: RecipeState) -> dict:
        return {"outcome": RecipeOutcome.VALIDATION_FAILED.value}

    # ---------- 갈림길 (다음에 갈 노드 이름을 돌려준다) ----------

    def skip_if_done(state: RecipeState) -> str:
        return END if state.get("outcome") else ENTRY_NODE

    def after_load(state: RecipeState) -> str:
        return "pick_keywords" if state.get("menu_name") is None else "generate_draft"

    def after_keywords(state: RecipeState) -> str:
        # 신메뉴 품목 부족(INSUFFICIENT_DATA) · 쓸 수 없는 사장님 조건(FOCUS_*) · 조건 판단 형식 오류(GENERATION_FAILED) 면 여기서 끝낸다
        return END if state.get("outcome") else "fetch_trends"

    def stop_if_finished(state: RecipeState) -> str:
        # 초안 형식 오류(GENERATION_FAILED) · 옵션 기본 메뉴 없음(BASE_MENU_NOT_FOUND) 이면 여기서 끝낸다
        return END if state.get("outcome") else "validate"

    def after_validate(state: RecipeState) -> str:
        if state["validation"]["valid"]:
            return "save"
        if state["revisions"] >= MAX_REVISIONS:
            return "give_up"
        return "revise"

    builder = StateGraph(RecipeState)
    builder.add_node(ENTRY_NODE, load_context)
    builder.add_node("pick_keywords", pick_keywords)
    builder.add_node("fetch_trends", fetch_trends)
    builder.add_node("generate_draft", generate_draft)
    builder.add_node("validate", validate)
    builder.add_node("revise", revise)
    builder.add_node("save", save)
    builder.add_node("give_up", give_up)

    builder.add_conditional_edges(START, skip_if_done, [ENTRY_NODE, END])
    builder.add_conditional_edges(ENTRY_NODE, after_load, ["pick_keywords", "generate_draft"])
    builder.add_conditional_edges("pick_keywords", after_keywords, ["fetch_trends", END])
    builder.add_edge("fetch_trends", "generate_draft")
    builder.add_conditional_edges("generate_draft", stop_if_finished, ["validate", END])
    builder.add_conditional_edges("validate", after_validate, ["save", "revise", "give_up"])
    builder.add_conditional_edges("revise", stop_if_finished, ["validate", END])
    builder.add_edge("save", END)
    builder.add_edge("give_up", END)

    return builder.compile(checkpointer=checkpointer)
