"""수요예측 요청 · 응답 모양을 확인한다 (#37). 예시 JSON 은 contracts/forecast/ 에 있다."""

import json
from datetime import date, timedelta
from decimal import Decimal
from pathlib import Path

import pytest
from pydantic import ValidationError

from app.models.forecast import (
    MAX_DAILY_QTY,
    MAX_HISTORY_DAYS,
    MAX_TARGET_DAYS,
    ForecastPoint,
    ForecastRequest,
    ForecastResponse,
    ForecastStatus,
    MenuForecast,
)

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "forecast"


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


def make_request(history_days: int = 7, target_days: int = 2, **overrides) -> dict:
    history_from = date(2026, 11, 1)
    history_to = history_from + timedelta(days=history_days - 1)
    calendar_days = history_days + target_days
    body = {
        "storeId": 1,
        "dataAsOf": "2026-11-29T03:00:00+09:00",
        "historyFrom": history_from.isoformat(),
        "historyTo": history_to.isoformat(),
        "targetFrom": (history_to + timedelta(days=1)).isoformat(),
        "targetTo": (history_to + timedelta(days=target_days)).isoformat(),
        "menus": [
            {
                "menuId": 10,
                "category": "커피",
                "dailySales": [
                    {"date": (history_from + timedelta(days=i)).isoformat(), "qty": 5} for i in range(history_days)
                ],
            }
        ],
        "calendar": [
            {"date": (history_from + timedelta(days=i)).isoformat(), "closed": False, "schedules": []}
            for i in range(calendar_days)
        ],
    }
    body.update(overrides)
    return body


# ---------- 계약 예시 ----------


def test_request_example_is_readable():
    request = ForecastRequest.model_validate(load("forecast.request.json"))

    assert [d.isoformat() for d in request.target_dates()] == ["2026-11-29", "2026-11-30"]
    assert (request.history_to - request.history_from).days + 1 == 28      # Spring 은 분석 기간 28일을 보낸다
    assert request.calendar[-1].schedules[0].type == "EXAM"


def test_request_example_has_no_unknown_fields():
    # 모르는 칸은 조용히 버려지므로, 읽은 뒤 다시 내보낸 모양이 예시와 같아야 한다
    example = load("forecast.request.json")

    assert ForecastRequest.model_validate(example).model_dump(mode="json") == example


def test_response_example_matches_what_python_sends():
    example = load("forecast.response.json")

    # 읽은 뒤 다시 내보낸 모양이 예시와 한 글자도 다르지 않아야 한다 (칸 이름 · 수량 문자열 · null)
    assert ForecastResponse.model_validate(example).model_dump(mode="json") == example


# ---------- 요청 검증 ----------


def test_zero_and_missing_sales_stay_different():
    body = make_request(history_days=2)
    body["menus"][0]["dailySales"] = [{"date": "2026-11-01", "qty": 0}, {"date": "2026-11-02", "qty": None}]

    sales = ForecastRequest.model_validate(body).menus[0].daily_sales

    assert [s.qty for s in sales] == [0, None]               # 미수신(null)을 0 으로 바꾸지 않는다


@pytest.mark.parametrize(
    "daily_sales",
    [
        [{"date": "2026-11-01", "qty": 1}],                                          # 하루가 빠짐
        [{"date": "2026-11-01", "qty": 1}, {"date": "2026-11-01", "qty": 1}],        # 같은 날 두 번
        [{"date": "2026-11-01", "qty": 1}, {"date": "2026-11-03", "qty": 1}],        # 기간 밖 날짜
        [{"date": "2026-11-01", "qty": 1}, {"date": "2026-11-02"}],                  # qty 칸이 없음 (null 과 다르다)
        [{"date": "2026-11-01", "qty": 1}, {"date": "2026-11-02", "qty": -1}],       # 음수
        [{"date": "2026-11-01", "qty": 1}, {"date": "2026-11-02", "qty": 1.5}],      # 소수
        [{"date": "2026-11-01", "qty": 1}, {"date": "2026-11-02", "qty": 100_000_000}],  # 입력 상한 초과
    ],
)
def test_daily_sales_must_cover_history_exactly(daily_sales):
    body = make_request(history_days=2)
    body["menus"][0]["dailySales"] = daily_sales

    with pytest.raises(ValidationError):
        ForecastRequest.model_validate(body)


def test_daily_sales_accepts_max_qty():
    body = make_request(history_days=2)
    body["menus"][0]["dailySales"][1]["qty"] = MAX_DAILY_QTY      # 상한 자체는 받는다

    sales = ForecastRequest.model_validate(body).menus[0].daily_sales

    assert sales[1].qty == MAX_DAILY_QTY


def test_daily_sales_order_does_not_matter():
    body = make_request(history_days=2)
    body["menus"][0]["dailySales"].reverse()

    ForecastRequest.model_validate(body)


def test_period_limits_are_inclusive():
    ForecastRequest.model_validate(make_request(history_days=MAX_HISTORY_DAYS, target_days=MAX_TARGET_DAYS))

    with pytest.raises(ValidationError):
        ForecastRequest.model_validate(make_request(history_days=MAX_HISTORY_DAYS + 1))
    with pytest.raises(ValidationError):
        ForecastRequest.model_validate(make_request(target_days=MAX_TARGET_DAYS + 1))


def test_target_period_must_start_after_history():
    body = make_request(history_days=7)
    body["targetFrom"] = body["historyTo"]

    with pytest.raises(ValidationError):
        ForecastRequest.model_validate(body)


def test_target_end_is_limited_from_history_end_not_target_start():
    # 판매를 늦게 받아 빈 날이 생겨도 모델은 historyTo 다음 14일까지만 예측한다
    ForecastRequest.model_validate(make_request(history_days=7, target_days=MAX_TARGET_DAYS))

    body = make_request(history_days=7, target_days=MAX_TARGET_DAYS + 1)
    body["targetFrom"] = "2026-11-10"                    # 예측 기간은 13일뿐이지만 끝이 historyTo + 15일
    with pytest.raises(ValidationError):
        ForecastRequest.model_validate(body)


@pytest.mark.parametrize("change", ["drop", "duplicate", "outside"])
def test_calendar_must_cover_history_and_target_exactly(change):
    body = make_request(history_days=3, target_days=1)
    calendar = body["calendar"]
    if change == "drop":
        calendar.pop()                                   # 예측하는 날이 빠짐
    elif change == "duplicate":
        calendar.append(dict(calendar[0]))
    else:
        calendar[0]["date"] = "2026-10-31"

    with pytest.raises(ValidationError):
        ForecastRequest.model_validate(body)


def test_menu_category_may_be_null_but_must_be_sent():
    body = make_request()
    body["menus"][0]["category"] = None
    ForecastRequest.model_validate(body)

    del body["menus"][0]["category"]
    with pytest.raises(ValidationError):
        ForecastRequest.model_validate(body)


@pytest.mark.parametrize(
    "overrides",
    [
        {"dataAsOf": "2026-11-29T03:00:00"},                 # 오프셋 없는 시각
        {"menus": []},
        {"historyFrom": "2026-11-08"},                       # historyFrom > historyTo
        {"targetTo": "2026-11-07"},                          # targetFrom > targetTo
    ],
)
def test_invalid_request_is_rejected(overrides):
    with pytest.raises(ValidationError):
        ForecastRequest.model_validate(make_request(**overrides))


def test_same_menu_twice_is_rejected():
    body = make_request()
    body["menus"].append(body["menus"][0])

    with pytest.raises(ValidationError):
        ForecastRequest.model_validate(body)


# ---------- 응답 검증 ----------


def point(predicted: str, lower: str | None = None, upper: str | None = None, method: str | None = "BASELINE") -> dict:
    return {"targetDate": "2026-11-29", "predictedQty": predicted, "lowerQty": lower, "upperQty": upper,
            "drivers": {} if method is None else {"method": method}}


def test_zero_prediction_is_allowed():
    # 0 은 "실제로 안 팔릴 것"이라는 예측이다. 실패를 0 으로 바꾸는 것과 다르다 (실패는 오류 응답)
    assert ForecastPoint.model_validate(point("0")).predicted_qty == Decimal("0")


@pytest.mark.parametrize(
    "values",
    [
        point("1.005"),                                      # 소수 3자리
        point("100000000"),                                  # DECIMAL(10,2) 정수부 8자리 초과
        point("-0.01"),
        point("5", lower="6"),                               # 하한 > 예측
        point("5", upper="4.99"),                            # 상한 < 예측
        point("5", method=None),                             # 예측 방식(drivers.method) 없음
        point("5", method="GUESS"),
    ],
)
def test_invalid_point_is_rejected(values):
    with pytest.raises(ValidationError):
        ForecastPoint.model_validate(values)


def test_point_accepts_bounds_equal_to_prediction():
    ForecastPoint.model_validate(point("5", lower="5", upper="5"))


def test_status_and_forecasts_must_agree():
    with pytest.raises(ValidationError):
        MenuForecast(menu_id=10, status=ForecastStatus.OK, forecasts=[])
    with pytest.raises(ValidationError):
        MenuForecast(
            menu_id=10, status=ForecastStatus.INSUFFICIENT_DATA, forecasts=[ForecastPoint.model_validate(point("1"))]
        )


def test_model_version_fits_db_column():
    base = {"dataAsOf": "2026-11-29T03:00:00+09:00", "menus": []}

    ForecastResponse.model_validate({**base, "modelVersion": "v" * 30})
    with pytest.raises(ValidationError):
        ForecastResponse.model_validate({**base, "modelVersion": "v" * 31})
