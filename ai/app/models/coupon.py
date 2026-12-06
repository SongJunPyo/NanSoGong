"""쿠폰 제안 흐름에서 주고받는 데이터 모양 (#41 · #168 계약 초안).

예시 JSON: contracts/coupon-suggest/ (Spring 쪽 리뷰 전 초안이다. 칸이 바뀌면 예시 → 이 파일 순서로 고친다)
- 숫자(적용 가격 · 할인 부담 · 예산 · 마진)는 Spring 이 계산한다. AI 는 CouponCondition 만 만든다
- 모르는 값은 0 이 아니라 None 이다 (원가 · 판매 수량 · 예산)
- 사유 코드는 모르는 코드가 와도 결과 전체를 버리지 않도록 str 로 받는다
금액 · 수량은 Decimal (부동소수 오차 방지).
"""

from datetime import date
from decimal import Decimal
from typing import Annotated, Any, Literal

from pydantic import Field, StringConstraints, model_validator

from app.models.base import CamelModel
from app.models.recipe import DraftName

# Spring CouponGoal 과 같은 값
CouponGoal = Literal["SLOW_HOURS", "SLOW_DAYS", "SLOW_MENUS"]   # 쿠폰 조건 칸 기준 (#258)

# 쿠폰을 쓸 수 있는 요일 (#175 리뷰)
DayOfWeek = Literal["MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"]

# 한국 시간 "HH:mm" (Spring CouponTimeRange 와 같은 모양)
ClockTime = Annotated[str, StringConstraints(pattern=r"^([01]\d|2[0-3]):[0-5]\d$")]


class TimeRange(CamelModel):
    start: ClockTime = Field(description="시작 시각 HH:mm")
    end: ClockTime = Field(description="끝 시각 HH:mm. 시작보다 늦어야 한다")

    @model_validator(mode="after")
    def _start_before_end(self):
        if self.start >= self.end:              # "HH:mm" 은 글자 비교가 곧 시각 비교다
            raise ValueError("시간대는 시작이 끝보다 빨라야 합니다 (자정을 넘으면 두 구간으로 나눈다)")
        return self


# 사장님이 적은 "이렇게 바꿔서 다시 추천해 줘" (Spring 이 1 ~ 300자로 받는다, #195)
RegenerateRequest = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=300)]


class CouponJobInput(CamelModel):
    """쿠폰 제안(COUPON_SUGGEST) 작업 입력 (계약 README).

    처음 추천이면 빈 객체 {}. 재생성(#195)이면 { baseSuggestionId, request } (contracts/coupon-suggest/job.regenerate.input.json).
    기준 제안의 내용은 여기가 아니라 맥락의 baseSuggestion 으로 읽는다.
    """

    base_suggestion_id: int | None = Field(default=None, gt=0)
    request: RegenerateRequest | None = None

    @model_validator(mode="after")
    def _both_or_neither(self):
        if (self.base_suggestion_id is None) != (self.request is None):
            raise ValueError("재생성 입력은 baseSuggestionId 와 request 를 함께 보내야 합니다")
        return self


# ---------- Spring → Python: 쿠폰 조건을 만들 때 참고할 매장 정보 ----------


class CouponSettings(CamelModel):
    """운영 설정. 칸 이름은 설정 API(CouponSettingsResponse, #149)와 같다."""

    configured: bool                            # 사장님이 한 번이라도 저장했는지
    goal: CouponGoal | None = None             # 모르는 목표가 오면 조용히 넘기지 않고 맥락 읽기에서 실패한다
    monthly_budget: Decimal | None = None
    excluded_menu_ids: list[int] = []
    excluded_hours: list[TimeRange] = []
    readjust_limit: int                         # 검증 실패 뒤 고치는 횟수. 그래프가 코드 최대값으로 한 번 더 막는다


class SalesPeriod(CamelModel):
    from_: date = Field(alias="from")           # from 은 Python 예약어라 from_ 로 쓴다
    to: date
    received_days: int                          # 기간 중 판매를 받은 날 수. 기간 일수보다 적으면 판매량이 일부 날짜 것이다


class CouponMenu(CamelModel):
    menu_id: int
    name: str
    category: str | None = None
    price: Decimal
    unit_cost: Decimal | None = None            # 메뉴 1개 원가. 모르면 None
    max_unit_discount: Decimal | None = None    # 1개당 최대 할인 = (판매가 − 원가) × 50% (Spring 계산). 원가를 모르면 None
    recent_sales_qty: Decimal | None = None     # salesPeriod 동안의 판매 수량. 받지 못했으면 None


class ActiveCoupon(CamelModel):
    coupon_id: int
    name: str
    valid_from: date
    valid_to: date
    menu_ids: list[int] | None = None           # None = 대상 불명 (예전 쿠폰이 글로만 적음, 충돌 판단에서 빠짐). 빈 목록 = 매장 전체
    days_of_week: list[DayOfWeek] = []          # 빈 목록 = 매일
    time_ranges: list[TimeRange] = []           # 빈 목록 = 하루 종일


class HourSales(CamelModel):
    hour: int                                   # 한국 시간 0 ~ 23
    orders: int
    sales_amount: Decimal


class WeekdaySales(CamelModel):
    day_of_week: DayOfWeek
    orders: int
    sales_amount: Decimal
    days: int | None = Field(default=None, gt=0)  # 옛 체크포인트에는 없음. 모르는 값은 0으로 채우지 않는다
    average_orders: Decimal | None = Field(default=None, ge=0)  # Spring 계산. 없으면 요일별 비교 근거로 쓰지 않는다


class CouponBudget(CamelModel):
    month: str                                  # "YYYY-MM"
    used_amount: Decimal | None = None
    remaining_amount: Decimal | None = None


class CouponIssue(CamelModel):
    """사전 점검 · 검증의 실패 항목. message 는 Spring 이 만든 문장이다 (사장님에게 그대로 보여 줄 수 있다)."""

    code: str
    menu_id: int | None = None                  # 메뉴와 무관한 항목이면 None
    message: str


class CouponPrecheck(CamelModel):
    ok: bool
    issues: list[CouponIssue] = []


class BaseSuggestion(CamelModel):
    """재생성의 기준 제안 (맥락 baseSuggestion, #195). payload = 그때의 쿠폰 조건, evidence = 그때의 검증 · 보류 사유.

    사전 점검 보류(NEEDS_FIX · PRECHECK)였으면 payload 가 비어 있다. 모양을 일부러 느슨하게(dict) 둔다:
    예전 버전의 조건이 지금 CouponCondition 규칙에 맞지 않아도 재생성은 해야 하기 때문이다.
    """

    suggestion_id: int
    version: int
    status: str
    payload: dict[str, Any] | None = None       # 비었거나 None 이면 이전 조건이 없다
    evidence: dict[str, Any] | None = None


class CouponContext(CamelModel):
    coupon_settings: CouponSettings
    sales_period: SalesPeriod | None = None
    menus: list[CouponMenu]
    sales_by_hour: list[HourSales] | None = None        # 0 ~ 23시 24줄. 판매를 받지 못했으면 None
    sales_by_weekday: list[WeekdaySales] | None = None  # 요일별 (월 → 일, 받은 날이 없는 요일은 빠짐). 판매를 받지 못했으면 None
    active_coupons: list[ActiveCoupon] = []
    budget: CouponBudget
    precheck: CouponPrecheck
    base_suggestion: BaseSuggestion | None = None   # 재생성 작업일 때 기준 제안 (#195). 아니면 None


# ---------- LLM 이 만드는 조건 후보 (구조화 출력 스키마 = 검증 요청 = 제안 payload) ----------
# Field(description=...) 은 LLM 에게 그대로 전달되는 칸 설명이다


class CouponCondition(CamelModel):
    """쿠폰 조건 후보. 적용 가격 · 마진 같은 계산 칸은 일부러 없다 (Spring 이 계산한다)."""

    name: DraftName = Field(description="쿠폰 이름 (100자 이내)")
    goal: CouponGoal = Field(description="이 쿠폰의 목적. 첫 추천은 운영 설정의 목표를 쓰고, 다시 추천은 이전 목표를 쓰고, 사장님이 쿠폰의 목적을 바꿔 달라고 한 경우에만 바꾼다")
    menu_ids: list[Annotated[int, Field(gt=0)]] = Field(
        min_length=1, max_length=50, description="적용 메뉴의 menuId 목록. 메뉴 목록에 있는 번호만 쓰고 같은 번호를 두 번 쓰지 않는다"
    )
    discount_type: Literal["AMOUNT", "RATE"] = Field(description="AMOUNT 는 정액(원), RATE 는 정률(%)")
    discount_value: Decimal = Field(gt=0, description="AMOUNT 면 메뉴 1개당 할인액(원), RATE 면 할인율(1 ~ 99)")
    valid_from: date = Field(description="운영 시작일 YYYY-MM-DD")
    valid_to: date = Field(description="운영 종료일 YYYY-MM-DD (이 날까지 포함)")
    time_ranges: list[TimeRange] = Field(default=[], max_length=5, description="쓸 수 있는 시간대. 하루 종일이면 빈 목록")
    days_of_week: list[DayOfWeek] = Field(default=[], description="쓸 수 있는 요일 (MON ~ SUN). 매일이면 빈 목록")
    issue_qty: int = Field(ge=1, description="발행 수량")
    usage_limit_qty: int | None = Field(
        default=None, ge=1, description="전체 사용 한도. 발행 수량까지 쓸 수 있으면 null"
    )
    reason: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=500)] = Field(
        description="사장님께 보여줄 추천 근거 (500자 이내). 계산한 숫자를 지어내지 않는다"
    )

    @model_validator(mode="after")
    def _check_condition(self):
        """Spring 이 400 으로 거절할 값을 여기서 형식 오류로 잡는다 (400 에는 고칠 단서가 없어 작업이 그냥 실패한다)."""
        if len(set(self.menu_ids)) != len(self.menu_ids):
            raise ValueError("같은 메뉴를 두 번 넣을 수 없습니다")
        if len(set(self.days_of_week)) != len(self.days_of_week):
            raise ValueError("같은 요일을 두 번 넣을 수 없습니다")
        if self.discount_type == "RATE" and not 1 <= self.discount_value <= 99:
            raise ValueError("할인율은 1 ~ 99 여야 합니다 (100 이면 쿠폰 적용 가격이 0원이 된다)")
        if self.discount_type == "AMOUNT" and self.discount_value != self.discount_value.to_integral_value():
            raise ValueError("할인액은 원 단위 정수여야 합니다")
        if self.valid_to < self.valid_from:
            raise ValueError("종료일이 시작일보다 빠릅니다")
        return self


# ---------- Spring → Python: 조건 검증 결과 ----------


class CouponMenuCalc(CamelModel):
    menu_id: int
    price: Decimal
    discount_amount: Decimal
    coupon_price: Decimal | None = None         # price − discount_amount. 0 이하면 None (DISCOUNT_EXCEEDS_PRICE)
    unit_cost: Decimal | None = None
    margin_rate: Decimal | None = None          # %, 원가를 모르거나 쿠폰 적용 가격이 None 이면 None


class CouponCalculated(CamelModel):
    menus: list[CouponMenuCalc]                 # 요청 menuIds 순서. 맥락에 없는 메뉴(UNKNOWN_MENU)는 빠진다
    max_discount_amount: Decimal
    budget_remaining_after: Decimal | None = None   # 넘으면 음수


class CouponValidation(CamelModel):
    valid: bool
    issues: list[CouponIssue] = []
    calculated: CouponCalculated | None = None  # 계산 전에 막힌 실패에서 비어 와도 issues 는 읽는다
