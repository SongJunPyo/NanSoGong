"""카페 트렌드 키워드 API 흐름: Spring 이 POST /trend-keywords 를 부르면 → 토큰 · 요청 검사 → 키워드 찾기 → 응답까지.

키워드 찾기(TrendFinder)는 가짜로 바꾼다 (실제 Claude 호출 = 과금). 찾기 자체의 검사는 test_trend_finder.py.
"""

import json
from datetime import date
from pathlib import Path

import anthropic
import httpx
import pytest
from fastapi.testclient import TestClient
from pydantic import SecretStr

from app.config import Settings, get_settings
from app.main import app
from app.models.trend import TrendKeywords, TrendKeywordsRequest
from app.security import INTERNAL_TOKEN_HEADER
from app.trends.finder import TrendKeywordsError
from app.trends.routes import CALL_TIMEOUT_SECONDS, get_finder, make_finder

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "trend-keywords"
TOKEN = "s3cret"
AUTH = {INTERNAL_TOKEN_HEADER: TOKEN}


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


class FakeFinder:
    """계약 예시 응답을 돌려주거나, 넣어 둔 오류를 던진다. 받은 기준일을 기록한다."""

    def __init__(self, error: Exception | None = None):
        self.error = error
        self.dates: list[date] = []

    def find(self, base_date: date) -> TrendKeywords:
        self.dates.append(base_date)
        if self.error:
            raise self.error
        return TrendKeywords.model_validate(load("response.json"))


@pytest.fixture
def client():
    app.dependency_overrides[get_settings] = lambda: Settings(ai_service_token=SecretStr(TOKEN), ai_database_url=SecretStr(""))
    yield TestClient(app)                       # lifespan 을 돌리지 않는다: 키워드 찾기는 테스트마다 넣는다
    app.dependency_overrides.clear()


def use(finder) -> None:
    app.dependency_overrides[get_finder] = lambda: finder


def post(client: TestClient, body: dict | None = None, headers: dict | None = None):
    return client.post("/trend-keywords", json=load("request.json") if body is None else body,
                       headers=AUTH if headers is None else headers)


def test_keywords_are_returned_in_contract_shape(client):
    finder = FakeFinder()
    use(finder)

    response = post(client)

    assert response.status_code == 200
    assert response.json() == load("response.json")            # camelCase · null 날짜까지 계약 예시 그대로
    assert finder.dates == [date(2026, 12, 4)]


def test_contract_examples_match_the_models():
    assert TrendKeywordsRequest.model_validate(load("request.json")).base_date == date(2026, 12, 4)
    assert TrendKeywords.model_validate(load("response.json")).model_dump(mode="json") == load("response.json")


@pytest.mark.parametrize("headers", [{}, {INTERNAL_TOKEN_HEADER: "wrong"}])
def test_missing_or_wrong_token_is_rejected(client, headers):
    finder = FakeFinder()
    use(finder)

    response = post(client, headers=headers)

    assert response.status_code == 401 and response.json()["code"] == "INVALID_INTERNAL_TOKEN"
    assert finder.dates == []                                   # 키워드를 찾지 않는다 (요금)


@pytest.mark.parametrize("body", [{}, {"baseDate": "12월 4일"}])
def test_bad_request_is_400(client, body):
    use(FakeFinder())

    response = post(client, body)

    assert response.status_code == 400 and response.json()["code"] == "INVALID_REQUEST"


def test_without_claude_key_it_is_503(client, monkeypatch):
    monkeypatch.setattr(app.state, "trend_finder", None, raising=False)   # 서버가 뜰 때 키가 없었다 (테스트 뒤 원래대로)

    response = post(client)

    assert response.status_code == 503 and response.json()["code"] == "TREND_NOT_READY"


@pytest.mark.parametrize(
    "error",
    [
        TrendKeywordsError("출처가 확인된 키워드가 없습니다"),
        anthropic.APITimeoutError(request=httpx.Request("POST", "https://api.anthropic.com/v1/messages")),
    ],
)
def test_failures_are_502(client, error):
    use(FakeFinder(error))

    response = post(client)

    assert response.status_code == 502
    assert response.json() == {"code": "TREND_KEYWORDS_FAILED", "message": "트렌드 키워드를 만들지 못했습니다"}


def test_finder_is_made_only_with_a_key_and_without_sdk_retries():
    assert make_finder("") is None
    finder = make_finder("sk-test")
    assert finder._client.max_retries == 0 and finder._client.timeout == CALL_TIMEOUT_SECONDS
