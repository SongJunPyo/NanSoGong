"""수요 예측 공통 설정"""
from pathlib import Path

TEST_DAYS = 90      # 마지막 90일: 성능 확인용 (학습에 안 씀)
VAL_DAYS = 30       # 그 앞 30일: 조기 종료(더 나아지지 않으면 학습 멈춤) 판단용
HORIZON_DAYS = 14   # 한 번에 예측하는 최대 날 수 (1~7일 앞 · 8~14일 앞 모델, features.HORIZONS)
MODEL_NAME = "lgbm-v2"  # model_version = "lgbm-v2-<데이터 마지막 날 YYYYMMDD>" (DB 칸 VARCHAR(30)). v2 = 14일 두 모델

DATA_DIR = Path(__file__).resolve().parents[2] / "data"  # ml/data (커밋하지 않는다)
MODEL_DIR = DATA_DIR / "models"
