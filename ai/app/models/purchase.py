"""발주 제안(PURCHASE_SUGGEST)에서 Spring 과 주고받는 데이터 모양 (#39 계약 초안).

예시 JSON: contracts/purchase-suggest/ (Spring 쪽 #305 와 맞춘 모양이다. 칸이 바뀌면 예시 → 이 파일 순서로 고친다)
- 필요량 · 주문 수량 · 금액 · 가격 기준 · 도착일 · 대체 조건 검사는 Spring 이 한다. Python 은 어떤 상품을 몇 개 살지 계획만 만든다
- 상품 조회 · 검색 응답은 실행기 결과 모양(app/models/executor.py 의 LookupProductResult · SearchProductsResult) 그대로다
- 모르는 값은 0 이 아니라 None 이다. 검증 사유 코드는 모르는 코드가 와도 결과 전체를 버리지 않도록 str 로 받는다
금액 · 수량은 Decimal (부동소수 오차 방지). 상품 조회에서 온 가격 · 배송비만 실행기 계약대로 원 단위 정수다.
"""

from decimal import Decimal
from typing import Literal

from pydantic import AwareDatetime, Field, model_validator

from app.models.base import CamelModel
from app.models.executor import CalendarDate, CommandType, LookupProductPayload, SearchProductsPayload, SellerName, Won

# Spring ItemUnit · PurchaseOrderChannel · InventoryPurchaseConfig.StorageType 과 같은 값
ItemUnit = Literal["G", "ML", "EA"]
OrderChannel = Literal["API", "BROWSER"]        # MANUAL(단골 가게)은 발주 제안 작업을 만들지 않는다 (계약 README)
StorageType = Literal["ROOM", "REFRIGERATED", "FROZEN"]

# 지정 상품을 쓰지 않은 확인된 사유. 로그인 만료 · 조회 오류는 사유가 아니다 (docs/rules/domain.md 발주 · 구매 3)
AlternativeReason = Literal[
    "OUT_OF_STOCK",             # 품절 (조회 성공 · inStock false)
    "PRODUCT_NOT_FOUND",        # 상품 없음 · 거래 중단
    "PRICE_LIMIT_EXCEEDED",     # Spring 검증에서 가격 기준 초과
    "ARRIVAL_TOO_LATE",         # Spring 검증에서 필요일까지 못 옴
    "NO_DESIGNATED_PRODUCT",    # 지정 상품을 정하지 않아 검색으로 고름
]


# ---------- Spring → Python: 작업 입력 · 맥락 ----------


class PurchaseJobInput(CamelModel):
    """발주 제안(PURCHASE_SUGGEST) 작업 입력. 칸이 없다 ({}). 거래처 · 품목은 Spring 이 작업 행에 두고 맥락으로 준다 (계약 README)."""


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


class PurchaseContext(CamelModel):
    base_date: CalendarDate
    supplier: PurchaseSupplier
    items: list[PurchaseContextItem] = Field(min_length=1)
    # 사장님이 대안 탐색에 쓰기로 표시한 쇼핑몰 (#422, 작업 거래처는 빠진다). 🚨 Spring 이 아직 주지 않아
    # 없으면 빈 목록 = 지정 쇼핑몰 없음. 계약 예시는 Spring 구현과 함께 고친다 (계약 README 미정)
    alternative_suppliers: list[PurchaseSupplier] = []


# ---------- Python → Spring: 상품 확인 (응답은 실행기 결과 모양) ----------

# 조회할 거래처 (#422). 없으면 작업의 거래처를 조회한다. None 이면 칸을 보내지 않아 지금 Spring 과 같은 모양이다
LookupSupplierId = int | None


class ProductLookupRequest(CamelModel):
    supplier_id: LookupSupplierId = Field(default=None, gt=0, exclude_if=lambda v: v is None)
    type: Literal[CommandType.LOOKUP_PRODUCT] = CommandType.LOOKUP_PRODUCT
    payload: LookupProductPayload


class ProductSearchRequest(CamelModel):
    supplier_id: LookupSupplierId = Field(default=None, gt=0, exclude_if=lambda v: v is None)
    type: Literal[CommandType.SEARCH_PRODUCTS] = CommandType.SEARCH_PRODUCTS
    payload: SearchProductsPayload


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


# ---------- Python → Spring: 계획 (= 검증 요청 = 제안 payload 의 바탕) ----------


class Alternative(CamelModel):
    reason: AlternativeReason
    designated_product_ref: str | None          # 쓰지 못한 지정 상품. 지정 상품이 없었으면(NO_DESIGNATED_PRODUCT) None

    @model_validator(mode="after")
    def _ref_matches_reason(self):
        if (self.reason == "NO_DESIGNATED_PRODUCT") != (self.designated_product_ref is None):
            raise ValueError("designatedProductRef 는 NO_DESIGNATED_PRODUCT 일 때만 비어 있어야 합니다")
        return self


class PlanItem(CamelModel):
    item_id: int = Field(gt=0)
    product_ref: str = Field(min_length=1)      # 조회 결과의 productId
    product_name: str = Field(min_length=1)
    # 상품에 옵션이 없으면 None (연동 거래처 상품은 options: []). 있으면 그중 하나 (Spring PRODUCT_MISMATCH 와 같은 기준)
    # 🚨 실행기 CREATE_CHECKOUT(CheckoutLine)는 아직 옵션을 꼭 받는다. 브라우저 거래처의 옵션 없는 상품 주문은 발주 실행(P5)에서 정한다
    option_id: str | None = Field(default=..., min_length=1)
    seller_name: SellerName
    qty: int = Field(ge=1, strict=True)         # 그 상품 개수. 짐작하지 않도록 정수만 받는다
    units_per_order: Decimal = Field(gt=0)      # 상품 1개에 든 양 (품목 관리 단위). 품목 pack_size 와 다를 수 있다
    unit_price: Won
    shipping_fee: Won                           # 🚨 가정: 품목 줄마다 한 번 센다 (계약 README)
    expected_arrival: CalendarDate
    checked_at: AwareDatetime                   # 상품을 조회한 시각
    alternative: Alternative | None = None      # 지정 상품이면 None


class PurchasePlan(CamelModel):
    supplier_id: int = Field(gt=0)
    items: list[PlanItem] = Field(min_length=1)

    @model_validator(mode="after")
    def _one_line_per_item(self):
        ids = [item.item_id for item in self.items]
        if len(set(ids)) != len(ids):
            raise ValueError("같은 품목을 두 번 넣을 수 없습니다")
        return self


# ---------- Spring → Python: 검증 결과 ----------


class PurchaseIssue(CamelModel):
    code: str
    item_id: int | None = None                  # 품목과 무관한 항목이면 None
    message: str                                # Spring 이 만든 문장 (사장님에게 그대로 보여 줄 수 있다)


class PurchaseLineCalc(CamelModel):
    item_id: int
    line_amount: Decimal                        # qty × unitPrice
    price_per_unit: Decimal                     # 관리 단위 1당 가격 = unitPrice ÷ unitsPerOrder


class PurchaseCalculated(CamelModel):
    items: list[PurchaseLineCalc]
    shipping_fee_total: Decimal
    total_amount: Decimal                       # 줄 금액 합 + 배송비 합


class PurchaseValidation(CamelModel):
    valid: bool
    issues: list[PurchaseIssue] = []
    calculated: PurchaseCalculated | None = None    # 계산할 수 없으면 None


# ---------- Python → Spring: 제안 payload (검증 통과한 계획 + Spring 계산 금액) ----------


class PayloadItem(PlanItem):
    line_amount: Decimal


class PurchasePayload(PurchasePlan):
    items: list[PayloadItem] = Field(min_length=1)
    total_amount: Decimal
