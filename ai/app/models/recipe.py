"""레시피 초안 흐름에서 주고받는 데이터 모양 (#35 초안 계약).

Spring 담당과 맞춘 것 (예시 JSON: contracts/recipe-draft/, 양쪽 계약 테스트가 같은 파일을 읽는다)
- 사용량 칸 이름은 Java 레시피(recipe_item.quantity · RecipeSaveRequest)와 같은 quantity
- 검증 결과 reason · reasons 는 사람이 읽는 문장이 아니라 코드값(RecipeReason). 프롬프트 문장은 Python 이 만든다
- missingCosts 는 단가가 확인되지 않은 등록 품목의 itemId 목록
- 매장 품목에 없는 새 재료(itemId 없음 + 이름으로도 못 찾음)는 ok=true, reason=NEW_ITEM 으로 통과한다
  (valid 는 막지 않고 totalCost 만 비운다. 실제 저장은 품목을 등록한 뒤에만 된다)
- Java 가 더 주는 칸(items.costSource, menus.category · price · recipe)은 받지 않고 무시한다
금액 · 수량은 Decimal (부동소수 오차 방지).
"""

from datetime import datetime
from decimal import Decimal
from enum import StrEnum
from typing import Annotated, Literal

from pydantic import Field, StringConstraints, field_validator

from app.models.base import CamelModel

# 품목 관리 단위는 이 셋뿐이다 (docs/rules/db.md 품목 · 연동: item.unit)
Unit = Literal["G", "ML", "EA"]

# 메뉴 · 재료 이름. Spring RecipeDraftValidateRequest 의 @NotBlank @Size(max = 100) 에 맞춘다.
# 앞뒤 공백을 지운 뒤 1 ~ 100자. LLM 출력이 공백뿐이면 Spring 400(SPRING_REJECTED) 대신 여기서 형식 오류(GENERATION_FAILED)가 된다.
# 길이는 글자 수로 센다 (Java 는 UTF-16 단위라 이모지를 2로 셈). 이모지 이름으로 400 이 나오면 UTF-16 길이 검사를 더한다
DraftName = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=100)]

# ---------- Spring → Python: 작업 입력 (POST /jobs 의 input = ai_job.request_params) ----------


class RecipeJobInput(CamelModel):
    menu_name: DraftName                                        # 사장님이 요청한 메뉴 이름 (초안의 메뉴 이름으로 고정). 공백뿐이면 접수에서 400
    # 옵션 메뉴 초안이면 옵션이 붙는 기본 메뉴 이름 (#220). 있으면 옵션 모드. 예시: contracts/recipe-draft/option.job.input.json
    # 없으면 내보내지 않는다: 저장된 작업 입력이 예전과 같아야 같은 작업 재전송이 409(JOB_CONFLICT)가 되지 않는다
    base_menu_name: DraftName | None = Field(default=None, exclude_if=lambda value: value is None)


class NewMenuJobInput(CamelModel):
    """신메뉴 추천(NEW_MENU_SUGGEST) 작업 입력. 예시: contracts/new-menu/job.input.json (#133)."""

    # 하고 싶은 말 (예: 달지 않게). 없어도 된다. 앞뒤 공백은 지운다 (공백뿐이면 "" → 프롬프트에 "(없음)")
    focus: Annotated[str, StringConstraints(strip_whitespace=True, max_length=100)] | None = None
    # UF-16 A 화면 조건 (#480). Spring 이 시작할 때 방향별 조건을 이미 확인했다. direction 이 없으면 focus 만 받는 이전 방식이다.
    # 값이 없으면 내보내지 않는다: 저장된 작업 입력이 예전({"focus": ...})과 같아야 같은 작업 재전송이 409(JOB_CONFLICT)가 되지 않는다
    direction: Literal["STOCK", "TREND"] | None = Field(default=None, exclude_if=lambda value: value is None)
    menu_group: Literal["DRINK", "FOOD"] | None = Field(default=None, exclude_if=lambda value: value is None)
    item_ids: list[int] | None = Field(default=None, max_length=3, exclude_if=lambda value: value is None)   # STOCK 에서 고른 재료
    keyword: Annotated[str, StringConstraints(strip_whitespace=True, max_length=20)] | None = Field(
        default=None, exclude_if=lambda value: value is None
    )                                                                                                       # TREND 에서 고른 키워드


# ---------- Spring → Python: 레시피를 만들 때 참고할 매장 정보 ----------


class ContextItem(CamelModel):
    item_id: int
    name: str
    unit: Unit                                  # 관리 단위
    unit_cost: Decimal | None = None            # 확인된 단가. 모르면 비어 있다 (LLM 에는 보내지 않는다)


class ContextMenu(CamelModel):
    menu_id: int
    name: str


class BaseRecipeLine(CamelModel):
    item_id: int
    item_name: str
    unit: Unit
    quantity: Decimal
    applies_to: str                             # ALL · DINE_IN · TAKEOUT_DELIVERY (Spring RecipeAppliesTo)


class BaseMenu(CamelModel):
    """옵션 메뉴 초안에서 옵션이 붙는 기본 메뉴와 지금 레시피 (#220). 판매 중지된 기본 메뉴도 온다."""

    menu_id: int
    name: str
    recipe: list[BaseRecipeLine] = []


class RecipeContext(CamelModel):
    items: list[ContextItem]
    menus: list[ContextMenu] = []
    base_menu: BaseMenu | None = None           # 옵션 메뉴 초안일 때만. 아니면 null


# ---------- LLM 이 만드는 초안 (구조화 출력 스키마) ----------
# Field(description=...) 은 LLM 에게 그대로 전달되는 칸 설명이다


class RecipeLineDraft(CamelModel):
    item_id: int | None = Field(
        default=None, description="매장 품목 목록에서 고른 품목의 itemId. 목록에 없는 재료면 null"
    )
    item_name: DraftName = Field(description="재료 이름")
    quantity: Decimal = Field(gt=0, description="메뉴 1잔(1개) 기준 사용량")
    unit: Unit = Field(
        description="사용량 단위. G(그램) · ML(밀리리터) · EA(개) 중 하나. 매장 품목이면 그 품목의 단위를 그대로 쓴다"
    )


class RecipeDraft(CamelModel):
    """레시피 초안. 단가 · 원가 칸은 일부러 없다 (계산은 Spring 이 한다).

    길이 제한은 저장될 DB 칸에 맞춘다: menu.name VARCHAR(100), suggestion.summary VARCHAR(500).
    """

    menu_name: DraftName = Field(description="메뉴 이름")
    lines: list[RecipeLineDraft] = Field(min_length=1, description="재료 목록")
    description: str | None = Field(
        default=None, max_length=500, description="사장님께 보여줄 한두 문장 설명 (500자 이내)"
    )


class OptionLineDraft(RecipeLineDraft):
    """옵션 초안 줄: 기본 레시피 대비 증감량 (#220). 음수(빼는 양)를 허용하고 0 만 막는다."""

    quantity: Decimal = Field(description="기본 레시피에 더하는 양은 양수, 빼는 양은 음수. 0 은 쓰지 않는다")

    @field_validator("quantity")
    @classmethod
    def not_zero(cls, value: Decimal) -> Decimal:
        if value == 0:
            raise ValueError("옵션 증감량은 0 이 아니어야 합니다")
        return value


class OptionDraft(RecipeDraft):
    """옵션 메뉴 레시피 초안. 모양은 RecipeDraft 와 같고 줄의 수량만 음수를 허용한다 (Spring 옵션 레시피 저장과 같음)."""

    lines: list[OptionLineDraft] = Field(min_length=1, description="기본 레시피에서 바뀌는 재료 목록")


# ---------- Spring → Python: 초안 검증 결과 ----------


class RecipeReason(StrEnum):
    """Spring 검증이 돌려주는 줄 단위 코드. 코드가 늘면 graphs/recipe.py 의 안내 문장도 함께 추가한다."""

    ITEM_NOT_FOUND = "ITEM_NOT_FOUND"           # itemId 가 없거나 다른 매장 품목
    ITEM_INACTIVE = "ITEM_INACTIVE"             # 사용 중지된 품목
    ITEM_AMBIGUOUS = "ITEM_AMBIGUOUS"           # itemId 없이 적은 이름과 같은 품목이 여러 개
    DUPLICATE_ITEM = "DUPLICATE_ITEM"           # 같은 품목이 앞줄에 이미 있음 (두 번째 줄에 붙는다)
    UNKNOWN_UNIT = "UNKNOWN_UNIT"               # 모르는 단위
    UNIT_MISMATCH = "UNIT_MISMATCH"             # 품목 관리 단위로 바꿀 수 없음. 이때 unit 에 품목 단위가 온다
    INVALID_QTY = "INVALID_QTY"                 # 소수 3자리 반올림 후 0 이하 (옵션 초안은 0)
    OVER_DEDUCTED = "OVER_DEDUCTED"             # 옵션 초안: 기본 레시피와 더하면 음수가 되는 줄 (#220)
    NEW_ITEM = "NEW_ITEM"                       # 매장에 없는 새 재료. ok=true 로 온다 (문제가 아니라 표시)


class RecipeLineCheck(CamelModel):
    ok: bool
    # RecipeReason 코드. 모르는 코드가 와도 검증 결과 전체를 버리지 않도록 str 로 받는다
    reason: str | None = None
    item_id: int | None = None
    normalized_qty: Decimal | None = None       # 관리 단위로 바꾼 수량
    unit: str | None = None
    unit_cost: Decimal | None = None


class RecipeValidation(CamelModel):
    """lines 는 초안의 lines 와 같은 순서 · 같은 개수로 온다 (#35 계약)."""

    valid: bool
    lines: list[RecipeLineCheck]
    reasons: list[str] = []                     # 재료 하나가 아니라 초안 전체의 문제 코드 (지금 정한 규칙은 없음)
    total_cost: Decimal | None = None
    # 단가가 확인되지 않은 등록 품목의 itemId (AI 가 채우지 않는다). 새 재료(NEW_ITEM)는 itemId 가 없어 들어가지 않는다
    missing_costs: list[int] = []


# ---------- Python → Spring: 제안을 만든 과정 (suggestion.generation_context) ----------


class RecipeGenerationContext(CamelModel):
    job_id: int                                 # Spring ai_job.ai_job_id
    graph_version: str
    revisions: int                              # 검증 실패로 고쳐 쓴 횟수
    generated_at: datetime                      # 기준 시각 (offset 이 붙은 ISO 8601 로 나간다)
