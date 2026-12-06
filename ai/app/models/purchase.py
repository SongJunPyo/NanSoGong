"""발주 제안에서 함께 쓰는 데이터 모양: 맥락의 거래처 · 품목 · 구매 설정, 선택기(LLM)에 보여 주는 후보.

품목 단위 계약 모델(맥락 · 계획 · 검증 · 저장)은 app/models/purchase_item.py 에 있다.
- 모르는 값은 0 이 아니라 None 이다
- 금액 · 수량은 Decimal (부동소수 오차 방지)
"""

from decimal import Decimal
from typing import Literal

from app.models.base import CamelModel
from app.models.executor import CalendarDate

# Spring ItemUnit · PurchaseOrderChannel · InventoryPurchaseConfig.StorageType 과 같은 값
ItemUnit = Literal["G", "ML", "EA"]
OrderChannel = Literal["API", "BROWSER"]        # MANUAL(단골 가게)은 "대안 탐색" 작업의 맥락에만 온다 (purchase_item.ItemSupplier)
StorageType = Literal["ROOM", "REFRIGERATED", "FROZEN"]


# ---------- Spring → Python: 맥락의 거래처 · 품목 ----------


class PurchaseSupplier(CamelModel):
    """이 작업의 거래처. PurchaseSupplierResponse 의 id 를 payload 와 같은 supplierId 로 부른다 (맥락 전용 모양, 연락처는 넣지 않는다)."""

    supplier_id: int
    name: str
    order_channel: OrderChannel
    lead_time_days: int | None = None           # 모르면 None (0일로 보지 않는다)


class Substitutes(CamelModel):
    """대체 허용 조건. 목록이 None 이면 그 조건은 정하지 않았다."""

    brands: list[str] | None = None
    specs: list[str] | None = None
    storage_types: list[StorageType] | None = None


class PurchaseConfig(CamelModel):
    """품목 구매 설정 (Spring InventoryPurchaseConfig 와 같은 칸)."""

    product_ref: str | None = None              # 지정 상품 코드. 이것으로 LOOKUP_PRODUCT 한다
    product_url: str | None = None
    option_id: str | None = None
    search_keyword: str | None = None           # 비면 품목명으로 검색한다
    max_unit_price: Decimal | None = None       # 관리 단위 1당 최대 가격
    allowed_price_increase_rate: Decimal | None = None  # 0 ~ 1 (0.1 = 10%)
    substitutes: Substitutes | None = None


class PurchaseContextItem(CamelModel):
    """품목 하나. 필요량 칸은 Spring PurchaseNeedResponse 와 같은 이름 · 같은 계산이다."""

    item_id: int
    name: str
    unit: ItemUnit                              # 관리 단위
    purchase_unit: str | None = None
    pack_size: Decimal | None = None
    estimated_qty: Decimal | None = None        # 추정 재고. 계산하지 못했으면 None
    incoming_qty: Decimal
    target_qty: Decimal | None = None
    need_qty: Decimal | None = None             # 필요량 (관리 단위). None 이거나 0 이면 계획에 넣지 않는다
    order_qty: Decimal | None = None            # 품목 pack_size 기준 구매 수량 (참고용. 실제 수량은 고른 상품 기준)
    reasons: list[str] = []
    needed_by: CalendarDate | None = None       # 이 날까지 도착해야 함. 모르면 None (도착일 검사 안 함)
    purchase_config: PurchaseConfig | None = None


# ---------- 선택기(LLM): 대안 후보 고르기 ----------


class CandidateView(CamelModel):
    """대안 후보를 고르는 쪽(LLM)에 보여 주는 상품.

    가격 · 배송비는 일부러 넣지 않는다 (싼 것 고르기는 코드가 한다).
    판매자도 넣지 않는다: 개인 판매자는 실명일 수 있어 프롬프트 · 추적에 남기지 않는다 (AGENTS.md 4-1).
    """

    product_id: str
    name: str


class CandidatePick(CamelModel):
    """LLM 이 고른 대안 후보 (구조화 출력). 잘 맞는 순서의 상품 번호다. 맞는 상품이 없으면 빈 목록."""

    product_ids: list[str]
