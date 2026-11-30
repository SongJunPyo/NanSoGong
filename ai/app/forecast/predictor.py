"""예측기 공통 틀.

POST /forecast 는 예측기가 무엇인지 모른 채 이 틀만 부른다. 지금은 임시 이동평균(moving_average.py)이고,
모델 담당이 학습한 모델(LightGBM)이 오면 같은 틀의 예측기를 하나 더 만들어 바꿔 끼운다.
"""

from typing import Protocol

from app.models.forecast import ForecastRequest, MenuForecast


class PredictorError(Exception):
    """예측 자체가 실패했다 (모델 파일을 못 읽음 · 계산 오류 등).

    수요 0 으로 바꾸지 않는다. API 가 오류 응답으로 돌려주고, Spring 은 마지막 예측을 유지한다.
    판매 기록이 부족한 것은 실패가 아니다 (그 메뉴만 INSUFFICIENT_DATA).
    """


class Predictor(Protocol):
    model_version: str          # 응답 modelVersion · demand_forecast.model_version (30자 이내)
    min_history_days: int       # 예측에 필요한 최소 분석 기간 일수. 이보다 짧은 요청은 API 가 거절한다

    def predict(self, request: ForecastRequest) -> list[MenuForecast]:
        """request.menus 와 같은 순서 · 같은 개수로 돌려준다. 실패하면 PredictorError 를 던진다."""
        ...
