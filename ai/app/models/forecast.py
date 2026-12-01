"""수요예측에서 주고받는 데이터 모양 (#37, #34 ①).

Spring 예측 스케줄러가 매장 단위로 POST /forecast 를 부른다. 예시 JSON: contracts/forecast/
- 입력은 메뉴별 일별 판매량 + 메뉴 분류 + 날짜별 휴무 · 매장 일정(calendar)이다 (#201). 날씨는 입력이 아니다
- 요일 · 주말 · 월 · 공휴일은 Python 이 날짜로 만든다
- qty 0 은 "실제로 안 팔림", null 은 "판매 기록을 받지 못함(미수신)"이다. 미수신을 0 으로 바꾸지 않는다
- Spring 은 분석 기간 28일을 보낸다. 받는 최소 길이는 예측기(모델)가 정한다
응답은 Spring 이 검증해서 demand_forecast 에 저장한다. 수량 칸은 그 표의 DECIMAL(10,2) 에 맞춘다.
"""

from datetime import date, datetime, timedelta
from decimal import Decimal
from enum import StrEnum
from typing import Any

from pydantic import AwareDatetime, Field, model_validator

from app.models.base import CamelModel

MAX_TARGET_DAYS = 14        # 예측 끝 날짜는 historyTo + 이 일수까지 (모델이 데이터 마지막 날 다음 14일만 예측한다)
MAX_HISTORY_DAYS = 1096     # 한 번에 받는 분석 기간 최대 일수 (3년). 요청 크기 상한이다. 모델이 더 필요하면 늘린다
MODEL_VERSION_MAX = 30      # demand_forecast.model_version VARCHAR(30)
# 하루 판매량 입력 상한. 예측 수량을 담는 DECIMAL(10,2)(정수부 8자리)에 들어갈 수 없는 입력은
# 예측 실패(500)가 되기 전에 요청 오류(400)로 막는다. 출력 보장은 아니다: 임시 예측기(평균 · 최솟값 · 최댓값)는
# 이 값을 넘지 않지만, 상한을 넓게 잡는 모델은 넘을 수 있고 그때는 ForecastPoint 검증에서 FORECAST_FAILED 가 된다
MAX_DAILY_QTY = 99_999_999


def _days(start: date, end: date) -> int:
    return (end - start).days + 1


# ---------- Spring → Python: 예측 요청 ----------


class DailySales(CamelModel):
    date: date                                  # 영업일 (sales_order.business_date, 한국 시간)
    qty: int | None = Field(ge=0, le=MAX_DAILY_QTY)  # 판매 수량 − 취소 수량. null = 그날 판매 기록을 받지 못함


class MenuSalesHistory(CamelModel):
    menu_id: int = Field(gt=0)                  # 기본 메뉴 (옵션 메뉴 아님)
    category: str | None = Field(max_length=50)  # menu.category (분류 피처). 비어 있으면 null
    daily_sales: list[DailySales]               # 분석 기간의 모든 날이 한 번씩 (순서는 상관없다)


class ScheduleType(StrEnum):                    # schedule.schedule_type
    LOCAL_EVENT = "LOCAL_EVENT"
    EXAM = "EXAM"
    VACATION = "VACATION"
    TEMP_CLOSURE = "TEMP_CLOSURE"
    OTHER = "OTHER"


class ExpectedImpact(StrEnum):                  # schedule.expected_impact (OTHER 일정의 사장님 예상)
    INCREASE = "INCREASE"
    DECREASE = "DECREASE"
    UNKNOWN = "UNKNOWN"


class DaySchedule(CamelModel):
    schedule_id: int = Field(gt=0)              # 예측 근거(drivers.scheduleIds)에 남긴다
    type: ScheduleType
    expected_impact: ExpectedImpact | None


class CalendarDay(CamelModel):
    date: date
    closed: bool                                # 정기 휴무(store.closed_days) 또는 임시휴무(TEMP_CLOSURE) 일정이 있는 날
    schedules: list[DaySchedule]                # 그날 걸린 매장 일정 (숨긴 일정 제외). 모델은 예측 기간 날의 일정만 쓴다


class ForecastRequest(CamelModel):
    store_id: int = Field(gt=0)                 # 모델이 매장을 피처로 쓸 수 있다 (전 매장 모델 하나). 로그 · 추적에도 쓴다
    data_as_of: AwareDatetime                   # 판매 데이터 기준 시각. 응답에 그대로 돌려준다
    history_from: date                          # 분석 기간: 예측에 쓰는 판매 기간 (둘 다 포함)
    history_to: date
    target_from: date                           # 예측할 기간 (둘 다 포함)
    target_to: date
    menus: list[MenuSalesHistory] = Field(min_length=1)
    calendar: list[CalendarDay]                 # historyFrom ~ targetTo 의 모든 날이 한 번씩 (순서는 상관없다)

    @model_validator(mode="after")
    def check_periods(self) -> "ForecastRequest":
        if self.history_from > self.history_to:
            raise ValueError("historyFrom 이 historyTo 보다 늦습니다")
        if _days(self.history_from, self.history_to) > MAX_HISTORY_DAYS:
            raise ValueError(f"분석 기간은 {MAX_HISTORY_DAYS}일 이하여야 합니다")
        if self.target_from > self.target_to:
            raise ValueError("targetFrom 이 targetTo 보다 늦습니다")
        if self.target_from <= self.history_to:
            raise ValueError("예측 기간은 분석 기간이 끝난 뒤여야 합니다")
        if (self.target_to - self.history_to).days > MAX_TARGET_DAYS:
            raise ValueError(f"예측 끝 날짜는 historyTo 뒤 {MAX_TARGET_DAYS}일 이내여야 합니다")
        return self

    @model_validator(mode="after")
    def check_calendar(self) -> "ForecastRequest":
        expected = {self.history_from + timedelta(days=i) for i in range(_days(self.history_from, self.target_to))}
        dates = [d.date for d in self.calendar]
        if len(dates) != len(expected) or set(dates) != expected:
            raise ValueError("calendar 가 historyFrom ~ targetTo 의 모든 날을 한 번씩 담아야 합니다")
        return self

    @model_validator(mode="after")
    def check_menus(self) -> "ForecastRequest":
        menu_ids = [m.menu_id for m in self.menus]
        if len(set(menu_ids)) != len(menu_ids):
            raise ValueError("같은 menuId 가 두 번 있습니다")

        expected = {self.history_from + timedelta(days=i) for i in range(_days(self.history_from, self.history_to))}
        for menu in self.menus:
            dates = [d.date for d in menu.daily_sales]
            # 빠진 날을 0 이나 미수신으로 짐작하지 않는다. Spring 이 모든 날을 명시해서 보낸다
            if len(dates) != len(expected) or set(dates) != expected:
                raise ValueError(f"menuId {menu.menu_id}: dailySales 가 분석 기간의 모든 날을 한 번씩 담아야 합니다")
        return self

    def target_dates(self) -> list[date]:
        return [self.target_from + timedelta(days=i) for i in range(_days(self.target_from, self.target_to))]


# ---------- Python → Spring: 예측 결과 ----------


class ForecastMethod(StrEnum):
    MODEL = "MODEL"                             # 학습한 모델로 예측
    BASELINE = "BASELINE"                       # 기준값(같은 요일 최근 평균)으로 예측. 임시 예측기 · 학습에 없는 매장 · 메뉴


class ForecastStatus(StrEnum):
    OK = "OK"                                   # forecasts 에 예측 기간의 모든 날이 있다
    INSUFFICIENT_DATA = "INSUFFICIENT_DATA"     # 예측에 쓸 판매 기록이 부족하다. forecasts 는 비어 있다 (0 으로 채우지 않음)


class ForecastPoint(CamelModel):
    target_date: date
    # 수량은 demand_forecast 의 DECIMAL(10,2) 에 맞춘다 (정수부 8자리 · 소수 2자리)
    predicted_qty: Decimal = Field(ge=0, max_digits=10, decimal_places=2)
    lower_qty: Decimal | None = Field(default=None, ge=0, max_digits=10, decimal_places=2)
    upper_qty: Decimal | None = Field(default=None, ge=0, max_digits=10, decimal_places=2)
    # 화면 근거 표시용 (demand_forecast.drivers JSONB). method(MODEL · BASELINE)는 꼭 있다. 나머지 키는 예측기마다 다르다
    drivers: dict[str, Any]

    @model_validator(mode="after")
    def check_range(self) -> "ForecastPoint":
        if self.drivers.get("method") not in tuple(ForecastMethod):     # 목록 같은 값도 오류로 (set 은 해시 오류)
            raise ValueError("drivers.method 는 MODEL 또는 BASELINE 이어야 합니다")
        if self.lower_qty is not None and self.lower_qty > self.predicted_qty:
            raise ValueError("lowerQty 가 predictedQty 보다 큽니다")
        if self.upper_qty is not None and self.upper_qty < self.predicted_qty:
            raise ValueError("upperQty 가 predictedQty 보다 작습니다")
        return self


class MenuForecast(CamelModel):
    menu_id: int
    status: ForecastStatus
    forecasts: list[ForecastPoint] = []

    @model_validator(mode="after")
    def check_status(self) -> "MenuForecast":
        if self.status == ForecastStatus.INSUFFICIENT_DATA and self.forecasts:
            raise ValueError("INSUFFICIENT_DATA 인데 예측 값이 있습니다")
        if self.status == ForecastStatus.OK and not self.forecasts:
            raise ValueError("OK 인데 예측 값이 없습니다")
        return self


class ForecastResponse(CamelModel):
    model_version: str = Field(min_length=1, max_length=MODEL_VERSION_MAX)
    data_as_of: datetime                        # 요청의 dataAsOf 그대로
    menus: list[MenuForecast]                   # 요청의 menus 와 같은 순서 · 같은 개수
