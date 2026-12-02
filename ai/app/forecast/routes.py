"""Spring → Python 수요예측 API (#37). 내부 토큰(X-Internal-Token)이 있어야 부를 수 있다.

    POST /forecast    매장 하나의 메뉴별 일별 판매량을 받아 예측 기간의 메뉴 · 날짜별 수요를 돌려준다

Spring 예측 스케줄러가 매장 단위로 부르고, 결과를 검증해서 demand_forecast 에 저장한다 (docs/rules/ai.md 수요 예측).
작업 API(/jobs)와 달리 바로 계산해서 돌려준다 (모델 호출 · 외부 조회가 없다).
모양 · 예시 · 오류 코드: contracts/forecast/

예측이 실패하면 수요 0 이 아니라 오류 응답을 돌려준다. Spring 은 마지막 예측을 유지한다.
"""

import logging
from typing import Annotated

from fastapi import APIRouter, Depends, Request
from pydantic import ValidationError

from app.errors import AppError
from app.forecast.lightgbm_predictor import LightGbmPredictor
from app.forecast.predictor import Predictor
from app.models.forecast import ForecastRequest, ForecastResponse, ForecastStatus
from app.security import require_internal_token

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/forecast", tags=["수요예측"], dependencies=[Depends(require_internal_token)])


def load_predictor() -> Predictor:
    """지금 쓰는 예측기 (lgbm-v2). 서버가 뜰 때(main.py lifespan) 한 번 부른다. 예측기를 바꿀 때는 여기만 바꾼다.

    임시 예측기(moving_average.MovingAveragePredictor, placeholder-ma)는 비교 · 대체용으로 남겨 둔다.
    """
    return LightGbmPredictor()


def get_predictor(request: Request) -> Predictor:
    predictor = getattr(request.app.state, "predictor", None)
    if predictor is None:
        # 모델을 불러오지 못했어도 /jobs · /health 는 살아 있고, /forecast 만 503 이다
        raise AppError(503, "FORECAST_NOT_READY", "예측기가 준비되지 않았습니다")
    return predictor


def check_result(request: ForecastRequest, response: ForecastResponse) -> None:
    """예측기 결과도 믿지 않는다 (ai.md 기본 원칙). 계약에 맞지 않으면 ValueError."""
    if [m.menu_id for m in response.menus] != [m.menu_id for m in request.menus]:
        raise ValueError("예측 결과의 메뉴가 요청과 같은 순서 · 같은 개수가 아닙니다")
    targets = request.target_dates()
    for menu in response.menus:
        if menu.status == ForecastStatus.OK and [p.target_date for p in menu.forecasts] != targets:
            raise ValueError(f"menuId {menu.menu_id}: 예측 기간의 모든 날이 순서대로 있지 않습니다")


def _log_failure(body: ForecastRequest, predictor: Predictor, exc: Exception) -> None:
    # 판매량 · 예측값 원본은 로그에 넣지 않는다. 매장 · 예측기 · 원인만 남긴다
    where = "수요예측 실패: storeId=%s modelVersion=%s"
    if isinstance(exc, ValidationError):
        # 검증 오류 문장에는 입력 값(input_value)이 들어가므로, 칸 위치와 이유만 남긴다
        reasons = [(e["loc"], e["msg"]) for e in exc.errors(include_input=False, include_url=False)]
        logger.error(where + " 결과 검증 실패: %s", body.store_id, predictor.model_version, reasons)
    else:
        logger.exception(where, body.store_id, predictor.model_version)


@router.post("", response_model=ForecastResponse)
def forecast(body: ForecastRequest, predictor: Annotated[Predictor, Depends(get_predictor)]) -> ForecastResponse:
    history_days = (body.history_to - body.history_from).days + 1
    if history_days < predictor.min_history_days:
        raise AppError(
            400,
            "HISTORY_TOO_SHORT",
            f"분석 기간이 {predictor.min_history_days}일 이상이어야 합니다 (예측기 {predictor.model_version})",
        )

    try:
        menus = predictor.predict(body)
        # 예측기가 만든 객체를 그대로 믿지 않고 JSON 으로 바꿨다가 다시 검증한다
        # (pydantic 은 이미 만든 객체를 다시 검사하지 않는다 → 만든 뒤 바뀐 음수 · 범위 오류를 놓칠 수 있다)
        response = ForecastResponse.model_validate(
            {
                "modelVersion": predictor.model_version,
                "dataAsOf": body.data_as_of,
                "menus": [m.model_dump(mode="json") for m in menus],
            }
        )
        check_result(body, response)
    except Exception as exc:
        # 어떤 실패든 수요 0 이 아니라 FORECAST_FAILED. Spring 은 마지막 예측을 유지한다
        _log_failure(body, predictor, exc)
        raise AppError(500, "FORECAST_FAILED", "수요예측에 실패했습니다") from None

    logger.info(
        "수요예측 완료: storeId=%s modelVersion=%s menus=%d insufficient=%d",
        body.store_id,
        predictor.model_version,
        len(response.menus),
        sum(m.status == ForecastStatus.INSUFFICIENT_DATA for m in response.menus),
    )
    return response
