"""LightGBM 예측기 (modelVersion = lgbm-v2). 계산은 lgbm_core.py, 여기는 /forecast 요청 · 응답 모양만 바꾼다.

- 모델 파일: ai/models/lgbm-v2/ (ml/ 에서 학습한 결과를 그대로 복사, ml/README.md "서비스에 넣기")
- 분석 기간은 28일(D − 27 ~ D)이 필요하다 (#201). 메뉴별 받은 날이 14일 미만이면 그 메뉴는 INSUFFICIENT_DATA
- 학습에 없는 매장 · 메뉴는 기준값(같은 요일 최근 평균)으로 예측하고 drivers.method = BASELINE 으로 구분한다 (#201)
- 요청의 menus[].category · calendar(휴무 · 일정)를 모델 입력으로 넘긴다 (#201). 일정은 그날 하루짜리로 넘긴다
- 서버가 쓰는 예측기다 (routes.load_predictor). 발주 · 재고가 읽는 버전(Spring app.forecast.model-version)은 이 버전 예측이 저장된 뒤 바꾼다
"""

from decimal import ROUND_HALF_UP, Decimal
from pathlib import Path

from app.forecast import lgbm_core as core
from app.forecast.predictor import PredictorError
from app.models.forecast import ForecastPoint, ForecastRequest, ForecastStatus, MenuForecast

MODEL_VERSION = "lgbm-v2"                   # 고정 이름. 학습 기준일은 drivers.trainedUntil (#201)
MODEL_DIR = Path(__file__).resolve().parents[2] / "models" / MODEL_VERSION   # ai/models/lgbm-v2 (이미지: /app/models/lgbm-v2)
HISTORY_DAYS = 28
CENT = Decimal("0.01")


def _qty(value: float | None) -> Decimal | None:
    return None if value is None else Decimal(repr(float(value))).quantize(CENT, rounding=ROUND_HALF_UP)


class LightGbmPredictor:
    model_version = MODEL_VERSION
    min_history_days = HISTORY_DAYS

    def __init__(self, directory: Path = MODEL_DIR):
        self._model = core.Model.load(directory, MODEL_VERSION)   # 못 읽으면 ModelLoadError → 서버는 뜨고 /forecast 만 503

    def predict(self, request: ForecastRequest) -> list[MenuForecast]:
        store = core.StoreInput(
            store_id=request.store_id,
            history_from=request.history_from,
            history_to=request.history_to,
            targets=request.target_dates(),
            closed={d.date for d in request.calendar if d.closed},
            schedules=[
                core.Schedule(schedule_id=s.schedule_id, schedule_type=s.type, start=d.date, end=d.date,
                              expected_impact=s.expected_impact)
                for d in request.calendar for s in d.schedules
            ],
        )
        menus = [
            core.MenuInput(
                menu_id=m.menu_id,
                category=m.category,
                sales={d.date: d.qty for d in m.daily_sales},
            )
            for m in request.menus
        ]
        try:
            results = core.predict(self._model, store, menus)
        except ValueError as exc:       # 예측 기간이 학습한 범위(분석 마지막 날 + 14일)를 넘음 등
            raise PredictorError(str(exc)) from exc
        return [self._to_response(r) for r in results]

    @staticmethod
    def _to_response(result: core.MenuResult) -> MenuForecast:
        if result.points is None:
            return MenuForecast(menu_id=result.menu_id, status=ForecastStatus.INSUFFICIENT_DATA)
        return MenuForecast(
            menu_id=result.menu_id,
            status=ForecastStatus.OK,
            forecasts=[
                ForecastPoint(target_date=p.target_date, predicted_qty=_qty(p.predicted), lower_qty=_qty(p.lower),
                              upper_qty=_qty(p.upper), drivers=p.drivers)
                for p in result.points
            ],
        )
