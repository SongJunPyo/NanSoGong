"""임시 예측기: 같은 요일 최근 4주 평균 (modelVersion = placeholder-ma).

실제 모델이 오기 전에 API · Spring 저장 연결을 확인하는 용도다. 모델이 온 뒤에도 비교 기준선(baseline)으로 쓸 수 있다.
- 예측값: 예측할 날과 같은 요일의, 분석 기간 안 최근 4번 중 기록이 있는 날의 평균 (소수 2자리 반올림)
- 하한 · 상한: 그 날들의 최솟값 · 최댓값
- 기록을 받지 못한 날(qty null)은 평균에서 뺀다. 0 으로 세지 않는다
- 기록이 있는 날이 14일 미만이거나, 같은 요일 기록이 2개 미만인 날이 하나라도 있으면 그 메뉴는 INSUFFICIENT_DATA
- 휴무(calendar.closed): 분석 기간의 휴무일은 평균에서 빼고, 예측 기간의 휴무일은 0 으로 예측한다. 일정은 쓰지 않는다
- drivers.method 는 BASELINE
"""

from datetime import date, timedelta
from decimal import ROUND_HALF_UP, Decimal

from app.models.forecast import (
    ForecastMethod,
    ForecastPoint,
    ForecastRequest,
    ForecastStatus,
    MenuForecast,
    MenuSalesHistory,
)

MODEL_VERSION = "placeholder-ma"
WINDOW_WEEKS = 4            # 같은 요일을 최근 몇 번까지 보는지
MIN_SAMPLES = 2             # 예측하려면 필요한 같은 요일 기록 수
MIN_RECEIVED_DAYS = 14      # 메뉴별로 기록이 있어야 하는 최소 날 수 (계약: 받은 날 14일 미만이면 INSUFFICIENT_DATA)
WEEKDAYS = ("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")
CENT = Decimal("0.01")


def same_weekday_samples(sales: dict[date, int | None], target: date, history_to: date) -> list[int]:
    """target 과 같은 요일 중 history_to 이전의 최근 WINDOW_WEEKS 번에서, 기록이 있는 판매량만."""
    weeks_back = -(-(target - history_to).days // 7)       # 올림: history_to 이전의 가장 가까운 같은 요일까지
    latest = target - timedelta(weeks=weeks_back)
    days = (latest - timedelta(weeks=i) for i in range(WINDOW_WEEKS))
    # 분석 기간보다 앞선 날은 sales 에 없다 → 기록 없음과 같이 뺀다
    return [qty for day in days if (qty := sales.get(day)) is not None]


def _cents(value: Decimal) -> Decimal:
    return value.quantize(CENT, rounding=ROUND_HALF_UP)


class MovingAveragePredictor:
    model_version = MODEL_VERSION
    min_history_days = 7 * MIN_SAMPLES      # 요일마다 기록이 MIN_SAMPLES 개 나올 수 있는 최소 길이

    def predict(self, request: ForecastRequest) -> list[MenuForecast]:
        targets = request.target_dates()
        closed = {d.date for d in request.calendar if d.closed}
        return [self._predict_menu(menu, targets, request.history_to, closed) for menu in request.menus]

    def _predict_menu(
        self, menu: MenuSalesHistory, targets: list[date], history_to: date, closed: set[date]
    ) -> MenuForecast:
        if sum(d.qty is not None for d in menu.daily_sales) < MIN_RECEIVED_DAYS:
            return MenuForecast(menu_id=menu.menu_id, status=ForecastStatus.INSUFFICIENT_DATA)
        # 휴무일 판매(보통 0)는 기록 없음처럼 평균에서 뺀다
        sales = {d.date: None if d.date in closed else d.qty for d in menu.daily_sales}
        points = []
        for target in targets:
            if target in closed:
                points.append(ForecastPoint(
                    target_date=target, predicted_qty=Decimal("0.00"), lower_qty=Decimal("0.00"),
                    upper_qty=Decimal("0.00"),
                    drivers={"method": ForecastMethod.BASELINE, "weekday": WEEKDAYS[target.weekday()], "closed": True},
                ))
                continue
            samples = same_weekday_samples(sales, target, history_to)
            if len(samples) < MIN_SAMPLES:
                # 하루라도 예측할 수 없으면 메뉴 전체를 비운다 (OK 는 예측 기간의 모든 날을 채워야 한다)
                return MenuForecast(menu_id=menu.menu_id, status=ForecastStatus.INSUFFICIENT_DATA)
            points.append(
                ForecastPoint(
                    target_date=target,
                    predicted_qty=_cents(Decimal(sum(samples)) / len(samples)),
                    lower_qty=_cents(Decimal(min(samples))),
                    upper_qty=_cents(Decimal(max(samples))),
                    drivers={"method": ForecastMethod.BASELINE, "weekday": WEEKDAYS[target.weekday()],
                             "sampleDays": len(samples)},
                )
            )
        return MenuForecast(menu_id=menu.menu_id, status=ForecastStatus.OK, forecasts=points)
