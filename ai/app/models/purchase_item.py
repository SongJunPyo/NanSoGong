"""품목 단위 발주 제안에서 Spring 과 주고받는 데이터 모양 (#452 · #460 · #463).

예시 JSON: contracts/purchase-suggest/ (Spring #463 과 맞춘 모양이다. 칸이 바뀌면 예시 → 이 파일 순서로 고친다)
- 품목 하나 = 작업 하나 = 제안 하나. 제안은 그 품목의 후보 목록이고, 사장님이 하나를 골라 승인한다
- 후보: 지정 상품을 쓸 수 있으면 그것 하나. 확인된 사유가 있으면 같은 쇼핑몰 → 제휴 쇼핑몰에서 찾은 대안 최대 2개
- 계산 · 검사는 지금처럼 Spring 이 한다 (validate). Python 은 후보를 모으고 총비용 순으로 둔다
- 단골 가게 "대안 탐색": 입력 { suggestionId, baseVersion }. 제휴몰 후보만 보내고, Spring 이 단골 가게 줄과 합쳐 새 버전을 만든다
발주 제안 작업은 이 모양으로 돈다 (app/jobs/handlers.py). 옛 거래처 단위 모델(app/models/purchase.py)은 함께 쓰는 것만 남기고 정리한다.
"""

from decimal import Decimal
from typing import Any, Literal

from pydantic import AwareDatetime, Field, model_serializer, model_validator

from app.models.base import CamelModel
from app.models.executor import CalendarDate, CommandType, LookupProductPayload, SearchProductsPayload, SellerName, Won
from app.models.purchase import PurchaseContextItem, PurchaseSupplier

MAX_CANDIDATES = 2                              # 대안은 최대 2개 (#457). 지정 상품을 쓰면 후보는 그것 하나

# 지정 상품을 확인한 결과. OK · 대안 사유 · MANUAL_SUPPLIER 일 때만 후보가 있다 (그 밖이면 계획을 만들지 않는다)
DesignatedOutcome = Literal[
    "OK",
    "OUT_OF_STOCK",
    "PRODUCT_NOT_FOUND",
    "PRICE_LIMIT_EXCEEDED",
    "ARRIVAL_TOO_LATE",
    "NO_DESIGNATED_PRODUCT",
    "MANUAL_SUPPLIER",          # 단골 가게 "대안 탐색": 지정 상품 조회 없이 단골 가게 줄을 그대로 둔다
    "DESIGNATED_URL_ONLY",      # 주소만 있는 지정 상품 (조회 방법 미정)
    "UNIT_UNKNOWN",             # 상품 포장 단위를 품목 관리 단위로 바꿀 수 없음
    "OPTION_UNKNOWN",           # 살 옵션을 정할 수 없음
    "PRODUCT_DATA_INVALID",     # 조회 결과를 계획에 쓸 수 없음
]
PLANNABLE_OUTCOMES = {"OK", "OUT_OF_STOCK", "PRODUCT_NOT_FOUND", "PRICE_LIMIT_EXCEEDED", "ARRIVAL_TOO_LATE",
                      "NO_DESIGNATED_PRODUCT", "MANUAL_SUPPLIER"}
NO_DESIGNATED_REF = {"NO_DESIGNATED_PRODUCT", "MANUAL_SUPPLIER"}    # 지정 상품 코드가 반드시 비는 결과

# 대안 후보의 사유 = 지정 상품을 쓰지 못한 확인된 사유. 단골 가게 "대안 탐색"만 확인된 사유 없이 사장님 요청으로 찾는다
ItemAlternativeReason = Literal[
    "OUT_OF_STOCK",
    "PRODUCT_NOT_FOUND",
    "PRICE_LIMIT_EXCEEDED",
    "ARRIVAL_TOO_LATE",
    "NO_DESIGNATED_PRODUCT",
    "OWNER_REQUESTED",          # 사장님이 "대안 추천 받기"를 누름 (단골 가게 · 쇼핑몰 주 거래처 추천)
]


def _one_mall(supplier_id: int | None, mall_key: str | None) -> bool:
    return supplier_id is None or mall_key is None


# ---------- Spring → Python: 작업 입력 · 맥락 ----------


class AlternativesJobInput(CamelModel):
    """단골 가게 "대안 탐색" 작업 입력. 대안을 붙일 제안과 사장님이 본 버전 (그사이 바뀌면 저장 때 Spring 이 거절한다)."""

    suggestion_id: int = Field(gt=0, strict=True)
    base_version: int = Field(ge=1, strict=True)


class ItemPurchaseJobInput(CamelModel):
    """발주 제안(PURCHASE_SUGGEST) 작업 입력. 빈 객체({})면 그 품목의 발주 제안, 두 칸이 다 있으면 단골 가게 "대안 탐색"이다.

    한 칸만 오면 거절한다 (어느 작업인지 짐작하지 않는다). 품목 · 거래처는 Spring 이 작업 행에 두고 맥락으로 준다.
    """

    suggestion_id: int | None = Field(default=None, gt=0, strict=True)
    base_version: int | None = Field(default=None, ge=1, strict=True)

    @model_validator(mode="after")
    def _both_or_neither(self):
        if (self.suggestion_id is None) != (self.base_version is None):
            raise ValueError("suggestionId 와 baseVersion 은 함께 오거나 함께 없어야 합니다")
        return self

    @model_serializer(mode="wrap")
    def _without_empty(self, handler) -> dict[str, Any]:
        """발주 제안이면 {} 로, 대안 탐색이면 두 칸으로 내보낸다 (등록부에 저장하는 입력 · 그래프에 넘기는 값)."""
        return {key: value for key, value in handler(self).items() if value is not None}


class ItemSupplier(PurchaseSupplier):
    """그 품목의 주 거래처. 단골 가게("대안 탐색" 작업)만 MANUAL 이다."""

    order_channel: Literal["API", "BROWSER", "MANUAL"]


class PartnerMall(CamelModel):
    """대안을 찾을 제휴 쇼핑몰 (서비스 설정값, #457). 사장님이 거래처로 등록했으면 supplierId 가 있다."""

    mall_key: str = Field(min_length=1)
    name: str
    supplier_id: int | None = Field(default=None, gt=0)


class ItemPurchaseContext(CamelModel):
    base_date: CalendarDate
    supplier: ItemSupplier                      # 그 품목의 주 거래처
    partner_malls: list[PartnerMall] = []       # 주 거래처와 같은 쇼핑몰은 빠진다
    item: PurchaseContextItem


# ---------- Python → Spring: 상품 확인 (응답은 실행기 결과 모양) ----------


class MallTarget(CamelModel):
    """조회할 쇼핑몰. 등록 거래처는 supplierId, 등록 안 된 제휴몰은 mallKey. 둘 다 None 이면 주 거래처다."""

    supplier_id: int | None = Field(default=None, gt=0)
    mall_key: str | None = Field(default=None, min_length=1)

    @model_validator(mode="after")
    def _at_most_one_mall(self):
        if not _one_mall(self.supplier_id, self.mall_key):
            raise ValueError("supplierId 와 mallKey 는 하나만 넣습니다")
        return self


class ItemLookupRequest(MallTarget):
    type: Literal[CommandType.LOOKUP_PRODUCT] = CommandType.LOOKUP_PRODUCT
    payload: LookupProductPayload


class ItemSearchRequest(MallTarget):
    type: Literal[CommandType.SEARCH_PRODUCTS] = CommandType.SEARCH_PRODUCTS
    payload: SearchProductsPayload


# ---------- Python → Spring: 계획 (= 검증 요청 = 제안 payload 의 바탕) ----------


class Designated(CamelModel):
    """지정 상품 확인 결과. 지정 상품이 없거나(NO_DESIGNATED_PRODUCT · MANUAL_SUPPLIER) 주소만 있으면(DESIGNATED_URL_ONLY)
    productRef 가 None."""

    supplier_id: int = Field(gt=0)
    product_ref: str | None = Field(default=..., min_length=1)
    outcome: DesignatedOutcome

    @model_validator(mode="after")
    def _ref_matches_outcome(self):
        if self.outcome in NO_DESIGNATED_REF and self.product_ref is not None:
            raise ValueError(f"{self.outcome} 이면 productRef 는 null 입니다")
        if self.outcome not in NO_DESIGNATED_REF | {"DESIGNATED_URL_ONLY"} and self.product_ref is None:
            raise ValueError(f"{self.outcome} 이면 productRef 가 있어야 합니다")
        return self


class ItemAlternative(CamelModel):
    """대안 후보의 사유와 그 대안이 대신하는 지정 상품 코드.

    지정 상품이 없었으면(NO_DESIGNATED_PRODUCT) 코드가 None. 사장님 요청(OWNER_REQUESTED)은 단골 가게 대안 탐색이면 None,
    쇼핑몰 주 거래처 대안 탐색이면 그 지정 상품 코드다. 그 밖의 사유는 지정 상품을 쓰지 못한 것이라 코드가 있다.
    """

    reason: ItemAlternativeReason
    designated_product_ref: str | None

    @model_validator(mode="after")
    def _ref_matches_reason(self):
        if self.reason == "OWNER_REQUESTED":
            return self
        if (self.reason == "NO_DESIGNATED_PRODUCT") != (self.designated_product_ref is None):
            raise ValueError("designatedProductRef 는 NO_DESIGNATED_PRODUCT · OWNER_REQUESTED 일 때만 비어 있을 수 있습니다")
        return self


class CandidateLine(CamelModel):
    """후보 한 줄: 쇼핑몰(supplierId 또는 mallKey) + 상품 · 옵션 · 수량 · 가격 · 도착일."""

    supplier_id: int | None = Field(gt=0)
    mall_key: str | None = Field(min_length=1)
    product_ref: str = Field(min_length=1)      # 조회 결과의 productId
    product_name: str = Field(min_length=1)
    option_id: str | None = Field(default=..., min_length=1)    # 상품에 옵션이 없으면 None (칸은 빼지 않는다)
    seller_name: SellerName
    qty: int = Field(ge=1, strict=True)         # 그 상품 개수 = ⌈필요량 ÷ unitsPerOrder⌉
    units_per_order: Decimal = Field(gt=0)      # 상품 1개에 든 양 (품목 관리 단위)
    unit_price: Won
    shipping_fee: Won
    expected_arrival: CalendarDate
    checked_at: AwareDatetime                   # 상품을 조회한 시각
    alternative: ItemAlternative | None         # 지정 상품이면 None

    @model_validator(mode="after")
    def _exactly_one_mall(self):
        if (self.supplier_id is None) == (self.mall_key is None):
            raise ValueError("후보의 쇼핑몰은 supplierId 와 mallKey 중 하나로 정합니다")
        return self

    def mall(self) -> tuple[str, int | str]:
        return ("supplier", self.supplier_id) if self.supplier_id is not None else ("mall", self.mall_key)

    def total_cost(self) -> int:
        """총비용 = 수량 × 가격 + 배송비 (순위 기준, 계약 README)."""
        return self.qty * self.unit_price + self.shipping_fee


class ItemPlan(CamelModel):
    item_id: int = Field(gt=0)
    designated: Designated
    candidates: list[CandidateLine] = Field(min_length=1, max_length=MAX_CANDIDATES)

    @model_validator(mode="after")
    def _candidates_fit_designated(self):
        outcome = self.designated.outcome
        if outcome not in PLANNABLE_OUTCOMES:
            raise ValueError(f"{outcome} 이면 후보를 만들지 않습니다")
        if outcome == "OK" and all(line.alternative is not None for line in self.candidates):
            # 쇼핑몰 주 거래처 "대안 추천 받기": 지정 상품은 쓸 수 있지만 사장님이 대안을 요청했다.
            # 지정 상품 줄은 보내지 않는다 (Spring 이 기준 버전에서 붙인다). 주 거래처의 다른 상품은 대안이 될 수 있다
            for line in self.candidates:
                alt = line.alternative
                if alt.reason != "OWNER_REQUESTED" or alt.designated_product_ref != self.designated.product_ref:
                    raise ValueError("대안 추천 받기의 후보는 사장님 요청 사유 · 기준 지정 상품을 가리킵니다")
                if line.supplier_id == self.designated.supplier_id and line.product_ref == self.designated.product_ref:
                    raise ValueError("지정 상품 자신은 대안이 아닙니다")
        elif outcome == "OK":
            # 지정 상품을 쓸 수 있으면 대안을 찾지 않는다: 후보는 지정 상품 하나
            first = self.candidates[0]
            is_designated = (first.alternative is None and first.product_ref == self.designated.product_ref
                             and first.supplier_id == self.designated.supplier_id)
            if len(self.candidates) != 1 or not is_designated:
                raise ValueError("지정 상품을 쓸 수 있으면 후보는 지정 상품 하나입니다")
        else:
            # 단골 가게 "대안 탐색"은 사장님 요청이 사유다. 그 밖에는 지정 상품을 쓰지 못한 확인된 사유 그대로다
            reason = "OWNER_REQUESTED" if outcome == "MANUAL_SUPPLIER" else outcome
            for line in self.candidates:
                alt = line.alternative
                if alt is None or alt.reason != reason or alt.designated_product_ref != self.designated.product_ref:
                    raise ValueError("대안 후보의 사유 · 지정 상품은 designated 와 맞아야 합니다")
                if outcome == "MANUAL_SUPPLIER" and line.supplier_id == self.designated.supplier_id:
                    raise ValueError("단골 가게 대안 탐색의 후보는 제휴몰 상품입니다 (단골 가게 줄은 Spring 이 붙인다)")
        keys = [(line.mall(), line.product_ref, line.option_id) for line in self.candidates]
        if len(set(keys)) != len(keys):
            raise ValueError("같은 쇼핑몰의 같은 상품 · 옵션이 두 번 있습니다")
        return self


# ---------- Spring → Python: 검증 결과 ----------


class PlanIssue(CamelModel):
    code: str                                   # 모르는 코드가 와도 결과 전체를 버리지 않도록 str
    message: str                                # Spring 이 만든 문장 (사장님에게 그대로 보여 줄 수 있다)


class CandidateCalc(CamelModel):
    line_amount: Decimal                        # qty × unitPrice
    price_per_unit: Decimal                     # 관리 단위 1당 가격
    total_amount: Decimal                       # lineAmount + shippingFee (순위 기준)


class CandidateResult(CamelModel):
    valid: bool
    issues: list[PlanIssue] = []
    calculated: CandidateCalc | None = None     # 계산할 수 없으면 None

    @model_validator(mode="after")
    def _issues_match_valid(self):
        if self.valid == bool(self.issues):
            raise ValueError("통과한 후보는 issues 가 없고, 떨어진 후보는 issues 가 있어야 합니다")
        return self


class ItemValidation(CamelModel):
    valid: bool                                 # issues 가 없고 통과한 후보가 하나 이상
    issues: list[PlanIssue] = []                # 계획 전체의 문제. 있으면 저장할 수 없다
    candidates: list[CandidateResult]           # 요청 후보와 같은 순서

    @model_validator(mode="after")
    def _valid_means_savable(self):
        if self.valid != (not self.issues and any(c.valid for c in self.candidates)):
            raise ValueError("valid 는 issues 가 없고 통과한 후보가 하나 이상일 때만 true 입니다")
        return self


# ---------- Python → Spring: 제안 payload (통과한 후보 + Spring 계산 금액, 총비용 순) ----------


class PayloadCandidate(CandidateLine):
    line_amount: Decimal
    total_amount: Decimal


class ItemPurchasePayload(ItemPlan):
    candidates: list[PayloadCandidate] = Field(min_length=1, max_length=MAX_CANDIDATES)

    @model_validator(mode="after")
    def _cheapest_first(self):
        totals = [c.total_amount for c in self.candidates]
        if totals != sorted(totals):
            raise ValueError("후보는 totalAmount 오름차순입니다 (첫 후보가 추천)")
        return self


class NeedEvidence(CamelModel):
    """필요량 근거 (맥락 값 사본)."""

    item_id: int
    estimated_qty: Decimal | None
    incoming_qty: Decimal
    target_qty: Decimal | None
    need_qty: Decimal | None
    reasons: list[str]


class DroppedCandidate(CamelModel):
    """검증에서 떨어져 뺀 후보."""

    supplier_id: int | None
    mall_key: str | None
    product_ref: str
    code: str                                   # 떨어진 검증 코드


class ItemPurchaseEvidence(CamelModel):
    need: NeedEvidence
    dropped: list[DroppedCandidate] = []
    validation: ItemValidation                  # 통과한 마지막 검증 응답
