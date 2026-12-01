"""임시 이동평균 예측기 계산 규칙 (#37). 외부 의존 없이 계산만 확인한다."""

import json
from datetime import date, timedelta
from decimal import Decimal
from pathlib import Path

import pytest

from app.forecast.moving_average import MODEL_VERSION, MovingAveragePredictor
from app.models.forecast import MAX_TARGET_DAYS, ForecastRequest, ForecastResponse, ForecastStatus

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "forecast"
MONDAY = date(2026, 11, 2)

predictor = MovingAveragePredictor()


def make_request(*menus: list[int | None], target_days: int = 1, target_after: int = 1) -> ForecastRequest:
    """menus: 메뉴마다 MONDAY 부터의 일별 판매량. 예측은 분석 기간 끝 target_after 일 뒤부터 target_days 일."""
    history_days = len(menus[0])
    history_to = MONDAY + timedelta(days=history_days - 1)
    target_from = history_to + timedelta(days=target_after)
    target_to = target_from + timedelta(days=target_days - 1)
    return ForecastRequest.model_validate(
        {
            "storeId": 1,
            "dataAsOf": "2026-11-29T03:00:00+09:00",
            "historyFrom": MONDAY.isoformat(),
            "historyTo": history_to.isoformat(),
            "targetFrom": target_from.isoformat(),
            "targetTo": target_to.isoformat(),
            "menus": [
                {
                    "menuId": 10 + i,
                    "category": None,
                    "dailySales": [
                        {"date": (MONDAY + timedelta(days=d)).isoformat(), "qty": q} for d, q in enumerate(qtys)
                    ],
                }
                for i, qtys in enumerate(menus)
            ],
            # 임시 예측기는 휴무 · 일정을 쓰지 않는다
            "calendar": [
                {"date": (MONDAY + timedelta(days=d)).isoformat(), "closed": False, "schedules": []}
                for d in range((target_to - MONDAY).days + 1)
            ],
        }
    )


def weeks(*mondays: int | None, other: int | None = 1) -> list[int | None]:
    """주마다 월요일 판매량만 정하고 나머지 요일은 other 로 채운다. 마지막 날은 일요일 → 다음 날(예측)은 월요일."""
    return [q for monday in mondays for q in [monday] + [other] * 6]


def test_predictor_declares_version_and_min_history():
    assert predictor.model_version == MODEL_VERSION == "placeholder-ma"
    assert predictor.min_history_days == 14


def test_contract_example_request_gives_contract_example_response():
    request = ForecastRequest.model_validate(json.loads((CONTRACTS / "forecast.request.json").read_text("utf-8")))
    expected = json.loads((CONTRACTS / "forecast.response.json").read_text("utf-8"))

    response = ForecastResponse(
        model_version=predictor.model_version, data_as_of=request.data_as_of, menus=predictor.predict(request)
    )

    assert response.model_dump(mode="json") == expected


def test_mean_of_same_weekday_with_min_and_max():
    [menu] = predictor.predict(make_request(weeks(10, 20, 30, 40)))

    point = menu.forecasts[0]
    assert menu.status == ForecastStatus.OK
    assert point.target_date.weekday() == 0                                # 월요일
    assert point.predicted_qty == Decimal("25.00")
    assert (point.lower_qty, point.upper_qty) == (Decimal("10.00"), Decimal("40.00"))
    assert point.drivers == {"method": "BASELINE", "weekday": "MON", "sampleDays": 4}


@pytest.mark.parametrize("days_after", [2, 9])     # 빈 날 1일(월) · 8일(월 ~ 다음 주 월)
def test_gap_between_history_and_target_is_allowed(days_after):
    # historyTo ≤ completeThrough 라서 분석 기간 끝(일요일)과 예측 시작(화요일) 사이에 빈 날이 생길 수 있다
    # 빈 날이 길어도 분석 기간 안의 가장 최근 화요일부터 같은 요일 4번을 쓴다
    tuesdays = [(week + 1) * 10 if day == 1 else 1 for week in range(4) for day in range(7)]   # 화요일 10 · 20 · 30 · 40
    request = make_request(tuesdays, target_after=days_after)

    [menu] = predictor.predict(request)

    [point] = menu.forecasts
    assert point.target_date == request.history_to + timedelta(days=days_after)
    assert point.predicted_qty == Decimal("25.00")
    assert point.drivers == {"method": "BASELINE", "weekday": "TUE", "sampleDays": 4}


def test_missing_days_are_left_out_not_counted_as_zero():
    [menu] = predictor.predict(make_request(weeks(None, 10, None, 20)))

    point = menu.forecasts[0]
    assert point.predicted_qty == Decimal("15.00")                         # 0 으로 셌다면 7.50
    assert point.drivers["sampleDays"] == 2


def test_only_last_four_weeks_are_used():
    [menu] = predictor.predict(make_request(weeks(1000, 10, 10, 10, 10)))  # 5주 전 1000 은 쓰지 않는다

    assert menu.forecasts[0].predicted_qty == Decimal("10.00")


def test_mean_is_rounded_to_cents():
    # 정수 2~4개의 평균에서 소수 2자리를 넘는 것은 1/3 · 2/3 뿐이다
    [down, up] = predictor.predict(make_request(weeks(1, 1, 2), weeks(1, 2, 2)))

    assert down.forecasts[0].predicted_qty == Decimal("1.33")
    assert up.forecasts[0].predicted_qty == Decimal("1.67")


def test_zero_sales_give_zero_prediction():
    [menu] = predictor.predict(make_request(weeks(0, 0, other=0)))

    assert menu.status == ForecastStatus.OK
    assert menu.forecasts[0].predicted_qty == Decimal("0.00")              # 기록 부족(INSUFFICIENT_DATA)과 다르다


def test_one_sample_is_not_enough():
    # 받은 날은 25일이지만 월요일 기록이 1개뿐
    [one, none] = predictor.predict(make_request(weeks(None, None, None, 10), weeks(None, None, None, None, other=None)))

    assert one.status == ForecastStatus.INSUFFICIENT_DATA
    assert one.forecasts == []
    assert none.status == ForecastStatus.INSUFFICIENT_DATA


def test_menu_is_insufficient_if_any_target_day_is():
    # 화요일만 기록이 1개 → 월요일은 예측할 수 있어도 메뉴 전체를 비운다
    qtys = weeks(5, 5, 5, 5)
    qtys[1] = qtys[8] = qtys[15] = None                                    # 1 ~ 3주 화요일
    [menu] = predictor.predict(make_request(qtys, target_days=2))

    assert menu.status == ForecastStatus.INSUFFICIENT_DATA


def test_menu_with_less_than_14_received_days_is_insufficient():
    # 월요일 기록은 4개 있어도, 받은 날이 13일이면 예측하지 않는다 (계약: 받은 날 14일 미만)
    qtys = weeks(5, 5, 5, 5, other=None)
    for day in (1, 2, 3, 4, 5, 6, 8, 9, 10):
        qtys[day] = 1                                                      # 월요일 4일 + 다른 날 9일 = 13일

    [menu] = predictor.predict(make_request(qtys))

    assert menu.status == ForecastStatus.INSUFFICIENT_DATA


def test_closed_days_are_left_out_and_closed_target_is_zero():
    qtys = weeks(10, 0, 20, 30)                                            # 둘째 주 월요일은 휴무라 0
    request = make_request(qtys, target_days=2)
    body = request.model_dump(mode="json")
    closed = {"2026-11-09", "2026-12-01"}                                  # 휴무: 둘째 주 월요일 · 예측하는 화요일
    for day in body["calendar"]:
        day["closed"] = day["date"] in closed

    [menu] = predictor.predict(ForecastRequest.model_validate(body))

    monday, tuesday = menu.forecasts
    assert monday.predicted_qty == Decimal("20.00")                        # 0 을 넣었다면 15.00
    assert monday.drivers["sampleDays"] == 3
    assert (tuesday.predicted_qty, tuesday.lower_qty, tuesday.upper_qty) == (Decimal("0.00"),) * 3
    assert tuesday.drivers == {"method": "BASELINE", "weekday": "TUE", "closed": True}


def test_last_day_of_longest_target_period_uses_past_weeks():
    request = make_request(weeks(5, 5), target_days=MAX_TARGET_DAYS)      # 분석 14일 · 예측 14일

    [menu] = predictor.predict(request)

    assert menu.status == ForecastStatus.OK
    assert [p.target_date for p in menu.forecasts] == request.target_dates()
    assert all(p.drivers["sampleDays"] == 2 for p in menu.forecasts)
    assert menu.forecasts[0].predicted_qty == menu.forecasts[7].predicted_qty == Decimal("5.00")  # 둘 다 월요일


def test_menus_keep_request_order():
    menus = predictor.predict(make_request(weeks(1, 1), weeks(None, None), weeks(2, 2)))

    assert [m.menu_id for m in menus] == [10, 11, 12]
    assert [m.status for m in menus] == [ForecastStatus.OK, ForecastStatus.INSUFFICIENT_DATA, ForecastStatus.OK]
