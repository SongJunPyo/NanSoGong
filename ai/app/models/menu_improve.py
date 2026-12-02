"""메뉴 개선 추천 (#137 · Spring #185, 결정 #122) 에서 주고받는 데이터 모양.

예시 JSON: contracts/menu-improve/ (Java MenuImproveContractTest · Python test_menu_improve_contracts.py 가 같은 파일을 읽는다).
- 맥락의 target · lines 는 근거(evidence)로 받은 그대로 다시 보낸다. 숫자가 문자열("1370.00")로 바뀌지 않게
  Decimal 대신 int | float 를 쓴다 (받은 4000 은 4000, 1370.00 은 1370.0 으로 다시 나간다. 신메뉴 sales 와 같은 방식)
- 금액은 모두 Spring 이 계산한 값이다. Python 은 계산하지 않고 LLM 에 보여 주고 옮겨 적기만 한다
"""

from datetime import date
from typing import Annotated

from pydantic import Field, StringConstraints, field_validator

from app.models.base import CamelModel
from app.models.recipe import DraftName, Unit

# Spring 이 계산해서 주는 금액 · 비율 · 수량. 받은 모양(정수 · 소수) 그대로 다시 보낸다
Amount = int | float

# Spring MenuImproveCheckService 와 같은 한도 (넘으면 400). 단 Python 은 글자 수, Spring 은 UTF-16 단위로 세어
# 이모지가 많으면 여기는 통과하고 Spring 이 400 을 줄 수 있다 (프롬프트가 600자 이내를 요청해 실제로는 드물다).
# 새 이름(DraftName, 100자)도 같다
DIRECTION_MAX_LENGTH = 1000


# ---------- Spring → Python: 작업 입력 (POST /jobs 의 input) ----------


class MenuImproveJobInput(CamelModel):
    """메뉴 개선 추천(MENU_IMPROVE_SUGGEST) 작업 입력. 예시: contracts/menu-improve/job.input.json."""

    menu_id: int = Field(gt=0)                  # 대상 기본 메뉴. 매장은 Spring 이 작업 행에서 정한다


# ---------- Spring → Python: GET /internal/ai-jobs/{jobId}/menu-improve-context ----------


class MenuImproveTarget(CamelModel):
    """대상 메뉴의 지금 / 비교 시점(28일 전) 원가 · 이익. 비교할 수 없으면 previous* · profitChangeRate 는 null."""

    menu_id: int
    name: str
    category: str | None = None
    cost_group: str | None = None               # DRINK · MILK_DRINK · DESSERT. 카테고리가 없으면 null
    price: Amount
    cost: Amount
    cost_rate: Amount                           # 지금 원가율 %
    target_cost_rate: Amount                    # 목표 원가율 %
    target_cost_rate_default: bool              # 매장이 정하지 않아 서버 기본값(30)인지
    gross_profit: Amount                        # 지금 1개당 이익
    previous_price: Amount | None = None
    previous_cost: Amount | None = None
    previous_gross_profit: Amount | None = None
    profit_change_rate: Amount | None = None    # 1개당 이익 증감률 %
    # COST_RATE_OVER_TARGET · PROFIT_DROPPED. 작업 시작 뒤 단가가 바뀌면 빈 목록일 수 있다.
    # 모르는 값이 와도 근거로 그대로 옮기도록 Literal 로 막지 않는다
    reasons: list[str] = []


class MenuImproveLine(CamelModel):
    """지금 기본 레시피의 재료 한 줄. 단가를 모르면 null."""

    item_id: int
    item_name: str
    unit: Unit
    quantity: Amount                            # 메뉴 1개에 쓰는 양 (관리 단위)
    unit_cost: Amount | None = None
    previous_unit_cost: Amount | None = None


class MenuImproveContext(CamelModel):
    base_date: date                             # 기준 날짜 (한국)
    compared_date: date                         # 비교 시점 (28일 전)
    target: MenuImproveTarget
    lines: list[MenuImproveLine] = []
    menu_names: list[str] = []                  # 모든 기본 메뉴 이름 (판매 중지 · 삭제 · 대상 메뉴 포함)


# ---------- LLM 출력 · 제안 payload ----------


class MenuImproveDraft(CamelModel):
    """LLM 이 만드는 개선 추천 (구조화 출력 스키마). 판매가 · 레시피 칸은 일부러 없다."""

    # 비었거나 1000자를 넘으면 형식 오류(GENERATION_FAILED). Spring 400 보다 먼저 잡는다
    direction: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=DIRECTION_MAX_LENGTH)] = (
        Field(description="개선 방향 글. 확인된 사실(재료 단가 변화 · 원가율 · 이익 변화)과 제안을 나눠 쓴다")
    )
    suggested_name: DraftName | None = Field(
        default=None, description="새 메뉴 이름 제안. 이름을 바꿀 필요가 없으면 null"
    )

    @field_validator("suggested_name", mode="before")
    @classmethod
    def _blank_name_is_none(cls, value):
        # 빈 이름은 Spring 이 400 으로 막는다. LLM 이 ""·공백을 주면 "바꿀 필요 없음"(null)으로 본다
        if isinstance(value, str) and not value.strip():
            return None
        return value


class MenuImprovePayload(MenuImproveDraft):
    """제안 payload (contracts/menu-improve/suggestion.request.json). menuId 는 작업 입력 그대로 코드가 넣는다."""

    menu_id: int
