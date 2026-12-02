"""수요예측 API 흐름 (#37): Spring 이 POST /forecast 를 부르면 → 검증 → 예측 → 결과 검증 → 응답까지.

정상 예측 / 입력 누락 / 미수신 데이터 / 예측기 오류 / 내부 토큰 / 예측기 준비 실패를 확인한다.
예측기는 서버가 쓰는 것(load_predictor)을 그대로 쓰고, 오류 경우만 가짜 예측기로 바꾼다. 외부 호출 · DB 는 없다.
"""

import json
import logging
from datetime import date
from decimal import Decimal
from pathlib import Path

import pytest
from fastapi.testclient import TestClient
from pydantic import SecretStr

import app.main as main
from app.config import Settings, get_settings
from app.forecast.predictor import PredictorError
from app.forecast.routes import get_predictor, load_predictor
from app.main import app
from app.models.forecast import MAX_DAILY_QTY, ForecastRequest, ForecastStatus, MenuForecast
from app.security import INTERNAL_TOKEN_HEADER

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "forecast"
TOKEN = "s3cret"
AUTH = {INTERNAL_TOKEN_HEADER: TOKEN}


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


def settings() -> Settings:
    return Settings(ai_service_token=SecretStr(TOKEN), ai_database_url=SecretStr(""))


@pytest.fixture
def client():
    # lifespan 을 돌리지 않으므로, 서버가 뜰 때 넣는 예측기를 직접 넣는다
    app.dependency_overrides[get_settings] = settings
    app.dependency_overrides[get_predictor] = load_predictor
    yield TestClient(app)
    app.dependency_overrides.clear()


def use_predictor(predictor) -> None:
    app.dependency_overrides[get_predictor] = lambda: predictor


def post(client: TestClient, body: dict | None = None):
    return client.post("/forecast", json=body or load("forecast.request.json"), headers=AUTH)


class FakePredictor:
    """정상 예측 결과를 고쳐서 돌려주거나(change), 오류를 던지는(error) 가짜 예측기."""

    model_version = "fake-model"
    min_history_days = 1

    def __init__(self, change=None, error: Exception | None = None):
        self.change = change
        self.error = error

    def predict(self, request: ForecastRequest) -> list[MenuForecast]:
        if self.error:
            raise self.error
        menus = load_predictor().predict(request)
        return self.change(menus) if self.change else menus


def first_ok(menus: list[MenuForecast]) -> MenuForecast:
    return next(m for m in menus if m.status == ForecastStatus.OK)


# ---------- 인증 · 준비 ----------


def test_forecast_needs_internal_token(client):
    response = client.post("/forecast", json=load("forecast.request.json"))

    assert response.status_code == 401
    assert response.json()["code"] == "INVALID_INTERNAL_TOKEN"


def test_server_starts_even_if_predictor_fails_to_load(monkeypatch):
    def broken():
        raise FileNotFoundError("모델 파일 없음")

    monkeypatch.setattr(main, "load_predictor", broken)
    monkeypatch.setattr(main, "get_settings", settings)        # lifespan 이 작업 저장소를 만들지 않게
    app.dependency_overrides[get_settings] = settings
    try:
        with TestClient(app) as client:                         # with: lifespan 을 실제로 돌린다
            assert client.get("/health").status_code == 200
            response = post(client)
    finally:
        app.dependency_overrides.clear()

    assert response.status_code == 503
    assert response.json()["code"] == "FORECAST_NOT_READY"


# ---------- 정상 예측 ----------


def test_contract_request_returns_contract_response(client):
    response = post(client)

    assert response.status_code == 200
    # Spring 이 받는 JSON 이 계약 예시와 글자 그대로 같다 (수량은 "39.50" 같은 문자열)
    assert response.json() == load("forecast.response.json")


# ---------- 입력 누락 ----------


def test_missing_field_is_rejected(client):
    body = load("forecast.request.json")
    del body["dataAsOf"]

    response = post(client, body)

    assert response.status_code == 400
    assert response.json()["code"] == "INVALID_REQUEST"


def test_missing_day_is_rejected_not_guessed(client):
    body = load("forecast.request.json")
    body["menus"][0]["dailySales"].pop(3)           # 하루가 빠짐 → 0 이나 미수신으로 짐작하지 않는다

    response = post(client, body)

    assert response.status_code == 400
    assert response.json()["code"] == "INVALID_REQUEST"


def test_max_daily_qty_is_forecast_and_over_max_is_rejected(client):
    body = load("forecast.request.json")
    body["storeId"] = 999                           # 학습에 없는 매장 → 기준값(같은 요일 평균 · 최솟값 · 최댓값)
    for d in body["menus"][0]["dailySales"]:
        d["qty"] = MAX_DAILY_QTY                    # 기준값은 상한 그대로면 예측 수량도 DECIMAL(10,2) 에 들어간다

    response = post(client, body)

    assert response.status_code == 200
    assert response.json()["menus"][0]["forecasts"][0]["predictedQty"] == f"{MAX_DAILY_QTY}.00"

    body["menus"][0]["dailySales"][0]["qty"] = MAX_DAILY_QTY + 1   # 넘으면 예측 실패(500)가 아니라 요청 오류(400)

    response = post(client, body)

    assert response.status_code == 400
    assert response.json()["code"] == "INVALID_REQUEST"


def test_too_short_history_is_rejected(client):
    body = load("forecast.request.json")
    body["historyFrom"] = "2026-11-22"              # 7일 (lgbm-v2 는 28일 필요)
    for menu in body["menus"]:
        menu["dailySales"] = [d for d in menu["dailySales"] if d["date"] >= "2026-11-22"]
    body["calendar"] = [d for d in body["calendar"] if d["date"] >= "2026-11-22"]

    response = post(client, body)

    assert response.status_code == 400
    assert response.json()["code"] == "HISTORY_TOO_SHORT"


# ---------- 미수신 데이터 ----------


def test_unreceived_days_are_not_counted_as_zero(client):
    body = load("forecast.request.json")
    body["storeId"] = 999                           # 기준값(같은 요일 평균)으로 계산을 눈으로 확인한다
    sales = {d["date"]: d for d in body["menus"][0]["dailySales"]}
    for monday in ("2026-11-02", "2026-11-09"):
        sales[monday]["qty"] = None                 # 월요일 4번 중 2번 미수신 → 남은 기록은 11-16 의 52, 11-23 의 50

    response = post(client, body)

    assert response.status_code == 200
    monday = response.json()["menus"][0]["forecasts"][1]
    # 미수신을 0 으로 채우면 (0 + 0 + 52 + 50) / 4 = 25.5 가 된다. 받은 날만 평균한다
    assert (monday["targetDate"], monday["predictedQty"], monday["lowerQty"]) == ("2026-11-30", "51.00", "50.00")


def test_weekday_with_one_record_is_insufficient_for_baseline(client):
    body = load("forecast.request.json")
    body["storeId"] = 999
    sales = {d["date"]: d for d in body["menus"][0]["dailySales"]}
    for monday in ("2026-11-02", "2026-11-09", "2026-11-16"):
        sales[monday]["qty"] = None                 # 월요일 기록 1개 → 기준값은 같은 요일 2번 이상 필요

    response = post(client, body)

    assert response.status_code == 200
    assert response.json()["menus"][0] == {"menuId": 10, "status": "INSUFFICIENT_DATA", "forecasts": []}


def test_menu_with_less_than_14_received_days_is_insufficient(client):
    body = load("forecast.request.json")
    other_days = [d for d in body["menus"][0]["dailySales"]
                  if date.fromisoformat(d["date"]).weekday() not in (0, 6) and d["qty"] is not None]
    for d in other_days[:14]:
        d["qty"] = None                             # 28일 중 13일만 받음 (예측하는 일 · 월요일 기록은 4개씩 그대로)

    response = post(client, body)

    assert response.status_code == 200
    assert response.json()["menus"][0]["status"] == "INSUFFICIENT_DATA"


def test_all_unreceived_menu_is_insufficient_not_zero(client):
    body = load("forecast.request.json")
    for d in body["menus"][0]["dailySales"]:
        d["qty"] = None

    response = post(client, body)

    assert response.status_code == 200
    assert response.json()["menus"][0]["status"] == "INSUFFICIENT_DATA"


# ---------- 예측기 오류: 어떤 실패든 수요 0 이 아니라 FORECAST_FAILED ----------


def drop_menus(menus):
    return []


def drop_last_day(menus):
    first_ok(menus).forecasts.pop()
    return menus


def negative_qty(menus):
    first_ok(menus).forecasts[0].predicted_qty = Decimal("-1")     # 만든 뒤에 바꿔서 처음 검증을 피한 값
    return menus


def lower_above_predicted(menus):
    first_ok(menus).forecasts[0].lower_qty = Decimal("999")
    return menus


def not_json_driver(menus):
    first_ok(menus).forecasts[0].drivers = {"method": "BASELINE", "x": object()}
    return menus


def no_method_driver(menus):
    first_ok(menus).forecasts[0].drivers = {"weekday": "SUN"}
    return menus


@pytest.mark.parametrize(
    "predictor",
    [
        FakePredictor(error=PredictorError("모델 파일을 읽지 못함")),
        FakePredictor(error=ZeroDivisionError()),                  # 예측기 안의 예상 못 한 버그
        FakePredictor(change=lambda menus: None),                  # 결과 없이 끝남
        FakePredictor(change=drop_menus),
        FakePredictor(change=drop_last_day),
        FakePredictor(change=negative_qty),
        FakePredictor(change=lower_above_predicted),
        FakePredictor(change=not_json_driver),
        FakePredictor(change=no_method_driver),
    ],
    ids=["predictor-error", "unexpected-error", "none", "menus-missing", "day-missing",
         "negative-qty", "lower-above-predicted", "driver-not-json", "driver-no-method"],
)
def test_predictor_failure_is_error_not_zero(client, predictor):
    use_predictor(predictor)

    response = post(client)

    assert response.status_code == 500
    assert response.json() == {"code": "FORECAST_FAILED", "message": "수요예측에 실패했습니다"}


def test_too_long_model_version_is_rejected(client):
    predictor = FakePredictor()
    predictor.model_version = "x" * 31              # demand_forecast.model_version 은 30자
    use_predictor(predictor)

    response = post(client)

    assert response.status_code == 500
    assert response.json()["code"] == "FORECAST_FAILED"


def test_failure_log_has_no_sales_values(client, caplog):
    use_predictor(FakePredictor(change=negative_qty))

    with caplog.at_level(logging.ERROR, logger="app.forecast.routes"):
        post(client)

    assert "storeId=1" in caplog.text
    assert "input_value" not in caplog.text and "-1" not in caplog.text
