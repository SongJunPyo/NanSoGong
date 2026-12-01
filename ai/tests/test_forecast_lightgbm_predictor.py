"""LightGBM 예측기 — /forecast 요청 · 응답 모양으로 바꾸는 부분 (계산 규칙은 test_forecast_lgbm_core.py)."""

from datetime import date, timedelta
from decimal import Decimal

import pytest

from app.forecast import lgbm_core
from app.forecast.lightgbm_predictor import MODEL_VERSION, LightGbmPredictor
from app.forecast.predictor import PredictorError
from app.models.forecast import ForecastRequest, ForecastResponse, ForecastStatus

D = date(2026, 11, 23)


@pytest.fixture(scope="module")
def predictor():
    return LightGbmPredictor()


def make_request(store_id: int, menus: dict[int, int | None], received: int = 28, target_days: int = 14) -> ForecastRequest:
    """menus: 메뉴 → 평일 판매량 (주말은 절반). 분석 기간 28일 중 앞쪽 (28 − received)일은 미수신"""
    history = [D - timedelta(days=27 - i) for i in range(28)]
    return ForecastRequest.model_validate({
        "storeId": store_id,
        "dataAsOf": "2026-11-24T03:00:00+09:00",
        "historyFrom": history[0].isoformat(),
        "historyTo": D.isoformat(),
        "targetFrom": (D + timedelta(days=1)).isoformat(),
        "targetTo": (D + timedelta(days=target_days)).isoformat(),
        "menus": [
            {"menuId": menu_id, "dailySales": [
                {"date": d.isoformat(), "qty": None if i < 28 - received else (qty if d.weekday() < 5 else qty // 2)}
                for i, d in enumerate(history)
            ]}
            for menu_id, qty in menus.items()
        ],
    })


def test_fixed_version_and_history_length(predictor):
    assert predictor.model_version == MODEL_VERSION == "lgbm-v2"
    assert predictor.min_history_days == 28


def test_response_matches_forecast_contract(predictor):
    request = make_request(1, {7: 30, 999: 20})
    menus = predictor.predict(request)

    # 응답 모델 검증(수량 소수 2자리 · 하한 ≤ 예측 ≤ 상한 · OK 면 예측 기간 전부)을 그대로 통과한다
    response = ForecastResponse.model_validate({"modelVersion": MODEL_VERSION, "dataAsOf": request.data_as_of,
                                                "menus": [m.model_dump() for m in menus]})
    assert [m.menu_id for m in response.menus] == [7, 999]
    known, unknown = response.menus
    assert known.status == unknown.status == ForecastStatus.OK
    assert [p.target_date for p in known.forecasts] == request.target_dates()
    assert {p.drivers["method"] for p in known.forecasts} == {"MODEL"}
    assert {p.drivers["method"] for p in unknown.forecasts} == {"BASELINE"}    # 학습에 없는 메뉴
    assert all(p.predicted_qty == p.predicted_qty.quantize(Decimal("0.01")) for p in known.forecasts)


def test_too_few_received_days_is_insufficient_data(predictor):
    [menu] = predictor.predict(make_request(1, {7: 30}, received=13))

    assert menu.status == ForecastStatus.INSUFFICIENT_DATA and menu.forecasts == []


def test_calculation_error_becomes_predictor_error(predictor, monkeypatch):
    def broken(*_):
        raise ValueError("예측 기간 초과")

    monkeypatch.setattr(lgbm_core, "predict", broken)
    with pytest.raises(PredictorError):
        predictor.predict(make_request(1, {7: 30}))
